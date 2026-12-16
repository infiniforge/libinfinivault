package org.infiniforge.vault.disc;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.zip.*;

/** Disc export with caller-owned bounded positional source reads. No storage backend ownership.
 * Preserves data sector bytes and converts CDDA in representable CUE layouts. */
public final class DiscFavoriteExport {
 public interface Progress {void update(String step,long bytes,long total)throws IOException;}
 public record PendingAudio(String path,int number,long frames) {}
 public interface DataReady {void ready(File cue,List<PendingAudio> audio)throws IOException;}
 public interface SourceReader {InputStream open(File source,long offset,long length)throws IOException;}
 public interface AudioEncoder {void encode(InputStream pcm,long frames,File output,Progress progress)throws IOException;}
 private record Index(int number,long frame) {}
 private static final class Track {
  int number,sector;boolean motorola;String mode;File source;long start,end;List<Index> indices=new ArrayList<>();List<String> metadata=new ArrayList<>();
 }
 private static final Pattern FILE=Pattern.compile("(?i)FILE\\s+\"([^\"]+)\"\\s+(BINARY|MOTOROLA)");
 private DiscFavoriteExport() {}
 private static IOException bad(String text){return new IOException("Disc conversion: "+text);}
 private static File child(File base,String path)throws IOException {
  path=path.replace('\\','/');
  if(path.isBlank() || path.startsWith("/") || path.contains(":") || Arrays.asList(path.split("/")).contains(".."))throw bad("unsafe track path");
  File result=new File(base.getCanonicalFile(),path).toPath().normalize().toFile();if(!result.getCanonicalPath().equals(result.getAbsolutePath()) || !result.isFile())throw bad("missing or linked track");return result;
 }
 private static long frames(String value)throws IOException {
  String[] v=value.split(":");try {if(v.length!=3)throw bad("invalid index");long m=Long.parseLong(v[0]),s=Long.parseLong(v[1]),f=Long.parseLong(v[2]);if(m<0||s<0||s>=60||f<0||f>=75)throw bad("invalid index");return Math.addExact(Math.multiplyExact(m*60+s,75),f);}catch(NumberFormatException e){throw bad("invalid index");}
 }
 private static List<Track> parse(File descriptor)throws IOException {
  if(descriptor.length()>1024*1024)throw bad("descriptor too large");
  List<Track> tracks=new ArrayList<>();File source=null;boolean motorola=false;Track current=null;
  for(String raw:Files.readAllLines(descriptor.toPath())) {
   String line=raw.replace("\ufeff","").trim();if(line.isEmpty())continue;
   Matcher file=FILE.matcher(line);
   if(file.matches()){source=child(descriptor.getParentFile(),file.group(1));motorola=file.group(2).equalsIgnoreCase("MOTOROLA");continue;}
   String[] words=line.split("\\s+");String command=words[0].toUpperCase(Locale.ROOT);
   if(command.equals("TRACK")) {
    if(source==null||words.length!=3||tracks.size()>=99)throw bad("invalid track");
    current=new Track();try{current.number=Integer.parseInt(words[1]);}catch(NumberFormatException e){throw bad("invalid track number");}
    if(current.number<1 || current.number>99 || (!tracks.isEmpty() && current.number<=tracks.get(tracks.size()-1).number))
     throw bad("unordered track numbers");
    current.mode=words[2].toUpperCase(Locale.ROOT);current.sector=current.mode.equals("MODE1/2048")?2048:2352;
    if(!Set.of("MODE1/2352","MODE1/2048","MODE2/2352","AUDIO").contains(current.mode))throw bad("unsupported data sector mode");
    current.source=source;current.motorola=motorola;tracks.add(current);continue;
   }
   if(command.equals("INDEX")) {
    if(current==null||words.length!=3)throw bad("invalid index");
    int number;try{number=Integer.parseInt(words[1]);}catch(NumberFormatException e){throw bad("invalid index");}
    if(number<0||number>99||(!current.indices.isEmpty()&&number<=current.indices.get(current.indices.size()-1).number))throw bad("unordered indices");
    current.indices.add(new Index(number,frames(words[2])));continue;
   }
   if(command.equals("CATALOG") && current==null)continue;
   if(Set.of("PREGAP","POSTGAP","FLAGS","TITLE","PERFORMER","REM","ISRC").contains(command)) {
    if(current!=null)current.metadata.add(line);continue;
   }
   throw bad("unsupported descriptor command: "+command);
  }
  if(tracks.isEmpty() || tracks.stream().noneMatch(t->t.mode.equals("AUDIO")) || tracks.stream().noneMatch(t->!t.mode.equals("AUDIO")))throw bad("requires data and audio tracks");
  for(int i=0;i<tracks.size();i++) {
   Track t=tracks.get(i);if(t.source.length()%t.sector!=0 || t.indices.stream().noneMatch(x->x.number==1))throw bad("invalid track extent");
   t.start=t.indices.stream().filter(x->x.number==0).findFirst().orElseGet(()->t.indices.stream().filter(x->x.number==1).findFirst().get()).frame;
   Track next=i+1<tracks.size()?tracks.get(i+1):null;
   if(next!=null&&next.source.equals(t.source)) {
    if(next.sector!=t.sector)throw bad("mixed sector sizes in one file");
    t.end=next.indices.stream().filter(x->x.number==0).findFirst().orElseGet(()->next.indices.stream().filter(x->x.number==1).findFirst().orElse(new Index(1,-1))).frame;
   } else t.end=t.source.length()/t.sector;
   if(t.start<0||t.end<=t.start||t.end>t.source.length()/t.sector||t.indices.stream().anyMatch(x->x.frame<t.start||x.frame>=t.end))throw bad("invalid track extent");
  }
  return tracks;
 }
 public static boolean canConvert(File descriptor) {
  try {
   if(descriptor.length()>1024*1024)return false;String text=new String(Files.readAllBytes(descriptor.toPath()),java.nio.charset.StandardCharsets.UTF_8);
   if(CdrdaoToc.recognizes(text)) {
    var layout=CdrdaoToc.parse(text);
    Map<String,Long> lengths=new HashMap<>();for(String ref:layout.references())lengths.put(ref,child(descriptor.getParentFile(),ref).length());
    CdrdaoToc.plan(text,lengths,8L*1024*1024*1024);
    return layout.references().size()==1 &&
     layout.tracks().stream().anyMatch(t->t.cueMode().equals("AUDIO")) && layout.tracks().stream().anyMatch(t->t.cueMode().equals("MODE1/2352")) &&
     layout.tracks().stream().allMatch(t->Set.of("AUDIO","MODE1/2352").contains(t.cueMode()));
   }
   var tracks=parse(descriptor);
   // A leading unindexed file prefix would be lost by splitting the first track.
   for (int i=0;i<tracks.size();i++)
    if ((i==0 || !tracks.get(i-1).source.equals(tracks.get(i).source)) && tracks.get(i).start!=0) return false;
   return true;
  }catch(IOException|RuntimeException error){return false;}
 }
 private static String time(long f){return String.format(Locale.ROOT,"%02d:%02d:%02d",f/4500,(f/75)%60,f%75);}
 public static File convert(File descriptor,File destination,String extension,AudioEncoder encoder,Progress progress)throws IOException {
  return convert(descriptor,destination,extension,encoder,progress,DiscFavoriteExport::slice);
 }
 public static File convert(File descriptor,File destination,String extension,AudioEncoder encoder,Progress progress,SourceReader reader)throws IOException {
  return convert(descriptor,destination,extension,encoder,progress,reader,(cue,audio)->{});
 }
 public static File convert(File descriptor,File destination,String extension,AudioEncoder encoder,Progress progress,SourceReader reader,DataReady onDataReady)throws IOException {
  if(!Set.of("mp3","flac").contains(extension)||!canConvert(descriptor))throw bad("unsupported conversion");
  if(!destination.getCanonicalPath().equals(destination.getAbsolutePath()))throw bad("linked output directory");
  if(destination.exists()&&(!destination.isDirectory()||destination.list().length>0))throw bad("output directory is not empty");
  if(!destination.isDirectory()&&!destination.mkdirs())throw bad("cannot create output");
  String text=new String(Files.readAllBytes(descriptor.toPath()),java.nio.charset.StandardCharsets.UTF_8);
  Map<File,CdrdaoToc.Window> windows=new HashMap<>();File sourceDirectory=descriptor.getParentFile();
  if(CdrdaoToc.recognizes(text)) {
   Map<String,Long> sizes=new HashMap<>();for(String ref:CdrdaoToc.parse(text).references())sizes.put(ref,child(sourceDirectory,ref).length());
   var plan=CdrdaoToc.plan(text,sizes,8L*1024*1024*1024);File base=new File(destination,"toc-source");if(!base.mkdir())throw bad("cannot create TOC plan");
   for(var window:plan.windows()) {File file=new File(base,window.name());try(RandomAccessFile sparse=new RandomAccessFile(file,"rw")){sparse.setLength(window.length());}windows.put(file,window);}
   descriptor=new File(base,"disc.cue");Files.writeString(descriptor.toPath(),plan.cue());
  }
  var tracks=parse(descriptor);List<File> files=new ArrayList<>();StringBuilder cue=new StringBuilder();List<PendingAudio> pending=new ArrayList<>();
  for(String raw:Files.readAllLines(descriptor.toPath())) {
   String line=raw.trim();
   if(line.matches("(?i)^TRACK\\s+.*"))break;
   if(line.matches("(?i)^(CATALOG|TITLE|PERFORMER|REM)\\s+.*"))cue.append(line).append('\n');
  }
  for(Track t:tracks) {
   boolean audio=t.mode.equals("AUDIO");String name=String.format(Locale.ROOT,"track%02d.%s",t.number,audio?extension:(t.sector==2048?"iso":"bin"));
   files.add(new File(destination,name));
   if(audio)pending.add(new PendingAudio(name,t.number,(t.end-t.start)*588));
   cue.append("FILE \"").append(name).append("\" ").append(audio?(extension.equals("mp3")?"MP3":"WAVE"):"BINARY").append('\n');
   cue.append(String.format(Locale.ROOT," TRACK %02d %s\n",t.number,t.mode));
   for(String meta:t.metadata)cue.append("  ").append(meta).append('\n');
   for(Index index:t.indices)cue.append(String.format(Locale.ROOT,"  INDEX %02d %s\n",index.number,time(index.frame-t.start)));
  }
  File sheet=new File(destination,"disc.cue");Files.writeString(sheet.toPath(),cue.toString());
  int remainingData=(int)tracks.stream().filter(t->!t.mode.equals("AUDIO")).count();
  List<Track> order=new ArrayList<>(tracks);order.sort(Comparator.comparingInt(t->t.mode.equals("AUDIO")?1:0));
  for(Track t:order) {
   boolean audio=t.mode.equals("AUDIO");File output=files.get(tracks.indexOf(t));File partial=new File(destination,output.getName()+".part");
   long bytes=Math.multiplyExact(t.end-t.start,t.sector);
   String track=t.number+" of "+tracks.size();
   String step=(audio?"Encoding track ":"Copying data track ")+track;
   File raw=new File(destination,"reading-track.raw");
   var window=windows.get(t.source);File source=window==null?t.source:child(sourceDirectory,window.source());
   long offset=Math.addExact(t.start*t.sector,window==null?0:window.offset());
   progress.update("Reading track "+track,0,bytes);
   try(InputStream input=reader.open(source,offset,bytes);OutputStream staged=new BufferedOutputStream(new FileOutputStream(raw))) {
    byte[] buffer=new byte[128*1024];long done=0;
    while(done<bytes) {
     if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Disc export cancelled");
     int count=(int)Math.min(buffer.length,bytes-done);int at=0;
     while(at<count){int n=input.read(buffer,at,count-at);if(n<=0)throw new EOFException("Truncated source track");at+=n;}
     if(t.motorola && audio)for(int i=0;i<count;i+=2){byte v=buffer[i];buffer[i]=buffer[i+1];buffer[i+1]=v;}
     staged.write(buffer,0,count);done+=count;progress.update("Reading track "+track,done,bytes);
    }
   }
   progress.update(step,0,bytes);
   try(InputStream input=new BufferedInputStream(new FileInputStream(raw))) {
    if(audio)encoder.encode(input,(t.end-t.start)*588,partial,(label,done,total)->progress.update(step,done,total));
    else try(OutputStream out=new BufferedOutputStream(new FileOutputStream(partial))) {
     byte[] sector=new byte[t.sector];long done=0;while(done<bytes) {
      if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Disc export cancelled");
      int at=0;while(at<sector.length){int n=input.read(sector,at,sector.length-at);if(n<=0)throw new EOFException("Truncated data track");at+=n;}
      out.write(sector);
      done+=sector.length;progress.update(step,done,bytes);
     }
    }
   }
   Files.move(partial.toPath(),output.toPath(),StandardCopyOption.ATOMIC_MOVE);
   raw.delete();
   if(!audio && --remainingData==0)onDataReady.ready(sheet,List.copyOf(pending));
  }
  files.add(sheet);
  File zip=new File(destination,"disc.zip");try(ZipOutputStream out=new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(zip)))) {
   byte[] buffer=new byte[128*1024];for(File file:files){
    CRC32 crc=new CRC32();
    try(InputStream input=new BufferedInputStream(new FileInputStream(file))) {
     int count;while((count=input.read(buffer))!=-1) {
      if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("ZIP export cancelled");
      crc.update(buffer,0,count);
     }
    }
    ZipEntry entry=new ZipEntry(file.getName());
    entry.setMethod(ZipEntry.STORED);entry.setSize(file.length());entry.setCompressedSize(file.length());
    entry.setCrc(crc.getValue());entry.setTime(0);
    out.putNextEntry(entry);long done=0;try(InputStream in=new FileInputStream(file)){int n;while((n=in.read(buffer))>=0){if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("ZIP export cancelled");if(n==0)throw bad("ZIP read made no progress");out.write(buffer,0,n);done+=n;progress.update("Packaging "+file.getName(),done,file.length());}}out.closeEntry();}
  }
  return zip;
 }
 private static InputStream slice(File source,long offset,long bytes)throws IOException {
  FileInputStream file=new FileInputStream(source);file.getChannel().position(offset);
  return new FilterInputStream(file) {long remaining=bytes;
   public int read()throws IOException {if(remaining==0)return -1;int v=super.read();if(v>=0)remaining--;return v;}
   public int read(byte[] b,int off,int len)throws IOException {if(remaining==0)return -1;int n=in.read(b,off,(int)Math.min(len,remaining));if(n>0)remaining-=n;return n;}
  };
 }
}
