package org.infiniforge.vault.disc;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

/** Cdrdao raw track descriptors, including TOC text distributed with a .cue suffix.
 * Format semantics: cdrdao/dao/cdrdao.man. No upstream implementation is copied.
 */
public final class CdrdaoToc {
 private CdrdaoToc() {}
 public record Track(String source,long offset,Long bytes,int sectorSize,String cueMode,
                     long zeroFrames,long startFrames,List<Long> indices,List<String> flags) {
  public Track {indices=List.copyOf(indices);flags=List.copyOf(flags);}
 }
 public record Layout(List<Track> tracks,String catalog) {
  public Layout {tracks=List.copyOf(tracks);}
  public List<String> references() {return tracks.stream().map(Track::source).distinct().toList();}
 }
 private static final Pattern FILE=Pattern.compile("^(?:FILE|AUDIOFILE|DATAFILE)\\s+\"([^\"]+)\"\\s*(.*)$",Pattern.CASE_INSENSITIVE);
 private static IOException bad(String message) {return new IOException("cdrdao TOC: "+message);}
 private static String line(String input) {
  boolean quoted=false;
  for(int i=0;i+1<input.length();i++) {
   if(input.charAt(i)=='"')quoted=!quoted;
   if(!quoted && input.charAt(i)=='/' && input.charAt(i+1)=='/')return input.substring(0,i).trim();
  }
  return input.replace("\ufeff","").trim();
 }
 public static boolean recognizes(String text) {
  for(String raw:text.split("\\R")) {
   String value=line(raw);
   if(!value.isEmpty())return Set.of("CD_ROM","CD_DA","CD_ROM_XA").contains(value.toUpperCase(Locale.ROOT));
  }
  return false;
 }
 private static String path(String value)throws IOException {
  String normalized=value.replace('\\','/');
  if(normalized.isBlank() || normalized.length()>512 || normalized.startsWith("/") || normalized.contains(":") ||
      normalized.contains("\0") || normalized.contains("\n") || normalized.contains("\r") ||
      Arrays.asList(normalized.split("/")).contains(".."))throw bad("unsafe relative filename");
  return normalized;
 }
 private static long number(String value)throws IOException {
  try {long result=Long.parseLong(value);if(result<0)throw bad("negative extent");return result;}
  catch(NumberFormatException error){throw bad("invalid number: "+value);}
 }
 private static long frames(String value)throws IOException {
  String[] parts=value.split(":");
  if(parts.length!=3)throw bad("expected MM:SS:FF");
  long minutes=number(parts[0]),seconds=number(parts[1]),fraction=number(parts[2]);
  if(seconds>=60 || fraction>=75 || minutes>999)throw bad("invalid MM:SS:FF");
  return Math.addExact(Math.multiplyExact(minutes*60+seconds,75),fraction);
 }
 private static long bytes(String value,boolean audio,int sector)throws IOException {
  return value.contains(":")?Math.multiplyExact(frames(value),sector):
      Math.multiplyExact(number(value),audio?4:1);
 }
 private static final class Builder {
  String source,mode;int sector;long offset,zeros,start;Long length;boolean startSet;
  List<Long> indices=new ArrayList<>();List<String> flags=new ArrayList<>();
  Builder(String type)throws IOException {
   switch(type) {
    case "AUDIO" -> {mode="AUDIO";sector=2352;}
    case "MODE1" -> {mode="MODE1/2048";sector=2048;}
    case "MODE1_RAW" -> {mode="MODE1/2352";sector=2352;}
    case "MODE2" -> {mode="MODE2/2336";sector=2336;}
    case "MODE2_RAW" -> {mode="MODE2/2352";sector=2352;}
    default -> throw bad("unsupported track mode: "+type);
   }
  }
  Track finish()throws IOException {
   if(source==null)throw bad("track has no source file");
   // A synthetic leading gap can be represented exactly by CUE PREGAP. Stored
   // pregaps use INDEX 00/01. Do not silently combine layouts we cannot preserve.
   if(zeros>0 && start!=zeros)throw bad("synthetic gap must match START");
   if(offset%sector!=0 || (length!=null && length%sector!=0))throw bad("extent is not sector aligned");
   return new Track(source,offset,length,sector,mode,zeros,start,indices,flags);
  }
 }
 public static Layout parse(String text)throws IOException {
  if(text.length()>1024*1024 || !recognizes(text))throw bad("missing disc header or descriptor exceeds 1 MiB");
  List<Track> tracks=new ArrayList<>();Builder current=null;String catalog=null;int row=0;boolean headerSeen=false;
  try {
   for(String raw:text.split("\\R")) {
    row++;String value=line(raw);if(value.isEmpty())continue;
    String[] words=value.split("\\s+");String command=words[0].toUpperCase(Locale.ROOT);
    if(Set.of("CD_ROM","CD_DA","CD_ROM_XA").contains(command)) {
     if(headerSeen || current!=null || words.length!=1)throw bad("duplicate or invalid disc header");headerSeen=true;continue;
    }
    if(command.equals("CATALOG")) {
     String code=value.substring(command.length()).trim().replace("\"","");
     if(!code.matches("[0-9]{13}"))throw bad("invalid catalog");
     catalog=code;continue;
    }
    if(command.equals("TRACK")) {
     if(current!=null)tracks.add(current.finish());
     if(tracks.size()>=99 || words.length!=2)throw bad("invalid track declaration (maximum 99)");
     current=new Builder(words[1].toUpperCase(Locale.ROOT));continue;
    }
    if(current==null)throw bad("unsupported disc command: "+command);
    boolean audio=current.mode.equals("AUDIO");
    if(Set.of("FILE","AUDIOFILE","DATAFILE").contains(command)) {
     if(current.source!=null)throw bad("concatenated file segments in one track are unsupported");
     if(command.equals("DATAFILE")==audio)throw bad("file command does not match track mode");
     Matcher file=FILE.matcher(value);if(!file.matches())throw bad("invalid file declaration");
     current.source=path(file.group(1));
     if(current.source.toLowerCase(Locale.ROOT).endsWith(".wav"))throw bad("WAVE TOC segments require a decoded-audio adapter");
     String tail=file.group(2).trim();List<String> tokens=tail.isEmpty()?new ArrayList<>():new ArrayList<>(Arrays.asList(tail.split("\\s+")));
     if(!tokens.isEmpty() && tokens.get(0).startsWith("#"))current.offset=number(tokens.remove(0).substring(1));
     if(!command.equals("DATAFILE")) {
      if(tokens.isEmpty())throw bad("audio FILE needs a start offset");
      current.offset=Math.addExact(current.offset,bytes(tokens.remove(0),audio,current.sector));
     }
     if(!tokens.isEmpty()) {long length=bytes(tokens.remove(0),audio,current.sector);if(length>0)current.length=length;}
     if(!tokens.isEmpty())throw bad("extra file arguments");
    } else if(command.equals("SILENCE") || command.equals("ZERO") || command.equals("PREGAP")) {
     if(current.source!=null || (words.length!=2 && !(command.equals("ZERO") && words.length==3)))throw bad("only leading synthetic gaps are supported");
     if(command.equals("SILENCE") && !audio)throw bad("SILENCE needs an audio track");
     if(words.length==3) {
      Builder zeroMode=new Builder(words[1].toUpperCase(Locale.ROOT));
      if(!zeroMode.mode.equals(current.mode))throw bad("ZERO mode differs from track mode");
     }
     long zeroBytes=bytes(words[words.length-1],audio,current.sector);
     if(zeroBytes%current.sector!=0)throw bad("synthetic gap is not sector aligned");
     current.zeros=Math.addExact(current.zeros,zeroBytes/current.sector);
     if(command.equals("PREGAP")){current.start=current.zeros;current.startSet=true;}
    } else if(command.equals("START")) {
     if(current.startSet || words.length>2)throw bad("duplicate or invalid START");
     if(words.length==1 && current.source!=null)throw bad("START after a file needs an explicit frame position");
     current.start=words.length==1?current.zeros:frames(words[1]);current.startSet=true;
    } else if(command.equals("INDEX")) {
     if(words.length!=2 || current.indices.size()>=98)throw bad("invalid extra index");
     current.indices.add(frames(words[1]));
    } else if(command.equals("COPY") || command.equals("PRE_EMPHASIS")) {
     if(words.length!=1)throw bad("invalid track flag");
     current.flags.add(command.equals("COPY")?"DCP":"PRE");
    } else if((words.length==2 && command.equals("NO") && Set.of("COPY","PRE_EMPHASIS").contains(words[1].toUpperCase(Locale.ROOT))) ||
              (words.length==1 && command.equals("TWO_CHANNEL_AUDIO"))) {
     // These are the CUE defaults.
    } else throw bad("unsupported track command: "+command);
   }
   if(current!=null)tracks.add(current.finish());
   if(tracks.isEmpty())throw bad("empty disc");
   return new Layout(tracks,catalog);
  } catch(ArithmeticException error){throw bad("numeric overflow at line "+row);}
    catch(IOException error){throw bad("line "+row+": "+error.getMessage());}
 }
 private record Prepared(Track track,File source,long length,long storedStart) {}
 private static String msf(long frames) {
  return String.format(Locale.ROOT,"%02d:%02d:%02d",frames/4500,(frames/75)%60,frames%75);
 }
 /** Metadata-only track windows. AUDIO bytes remain cdrdao big endian (CUE MOTOROLA). */
 public record Window(String name,String source,long offset,long length) {}
 public record Plan(String cue,List<Window> windows) {public Plan {windows=List.copyOf(windows);}}
 public static Plan plan(String text,Map<String,Long> sourceLengths,long budget)throws IOException {
  Layout layout=parse(text);List<Window> windows=new ArrayList<>();StringBuilder cue=new StringBuilder();
  if(layout.catalog()!=null)cue.append("CATALOG ").append(layout.catalog()).append('\n');
  long needed=0;int index=0;
  try {
   for(Track track:layout.tracks()) {
    Long total=sourceLengths.get(track.source());if(total==null || total<0)throw bad("missing source length: "+track.source());
    long length=track.bytes()==null?total-track.offset():track.bytes();
    if(length<=0 || length%track.sectorSize()!=0 || Math.addExact(track.offset(),length)>total)throw bad("track outside source");
    long storedStart=track.zeroFrames()>0?0:track.startFrames();
    if(storedStart>=length/track.sectorSize())throw bad("START lies outside track");
    long previous=storedStart;
    for(long extra:track.indices()) {long position=Math.addExact(storedStart,extra);if(position<=previous || position>=length/track.sectorSize())throw bad("invalid extra index");previous=position;}
    needed=Math.addExact(needed,length);if(needed>budget)throw bad("normalization exceeds import budget");
    String name=String.format(Locale.ROOT,"track%02d.bin",++index);
    windows.add(new Window(name,track.source(),track.offset(),length));
    cue.append("FILE \"").append(name).append("\" ").append(track.cueMode().equals("AUDIO")?"MOTOROLA":"BINARY").append("\n  TRACK ").append(String.format(Locale.ROOT,"%02d",index)).append(' ').append(track.cueMode()).append('\n');
    if(!track.flags().isEmpty())cue.append("    FLAGS ").append(String.join(" ",track.flags())).append('\n');
    if(track.zeroFrames()>0)cue.append("    PREGAP ").append(msf(track.zeroFrames())).append('\n');
    if(storedStart>0)cue.append("    INDEX 00 00:00:00\n");
    cue.append("    INDEX 01 ").append(msf(storedStart)).append('\n');
    int extraIndex=2;for(long extra:track.indices())cue.append(String.format(Locale.ROOT,"    INDEX %02d %s\n",extraIndex++,msf(storedStart+extra)));
   }
   if(Math.addExact(needed,cue.toString().getBytes(StandardCharsets.UTF_8).length)>budget)throw bad("normalization exceeds import budget");
   return new Plan(cue.toString(),windows);
  } catch(ArithmeticException error){throw bad("numeric overflow");}
 }
 /** Normalize already-private source copies. No public storage selection, decoding or source writes. */
 public static File normalize(String text,File sourceDirectory,File destination,long budget)throws IOException {
  Layout layout=parse(text);List<Prepared> prepared=new ArrayList<>();Path root=sourceDirectory.getCanonicalFile().toPath();
  if(Files.exists(destination.toPath(),LinkOption.NOFOLLOW_LINKS))throw bad("destination already exists");
  StringBuilder cue=new StringBuilder();if(layout.catalog()!=null)cue.append("CATALOG ").append(layout.catalog()).append('\n');
  long needed=0;int index=0;
  try {
   for(Track track:layout.tracks()) {
    File source=new File(sourceDirectory,track.source()).getCanonicalFile();
    if(!source.toPath().startsWith(root) || !source.isFile())throw bad("missing or escaping source: "+track.source());
    long length=track.bytes()==null?source.length()-track.offset():track.bytes();
    if(length<=0 || length%track.sectorSize()!=0 || Math.addExact(track.offset(),length)>source.length())throw bad("track outside source");
    long storedStart=track.zeroFrames()>0?0:track.startFrames();
    if(storedStart>=length/track.sectorSize())throw bad("START lies outside track");
    long previous=storedStart;
    for(long extra:track.indices()) {
     long position=Math.addExact(storedStart,extra);
     if(position<=previous || position>=length/track.sectorSize())throw bad("invalid extra index");
     previous=position;
    }
    needed=Math.addExact(needed,length);if(needed>budget)throw bad("normalization exceeds import budget");
    prepared.add(new Prepared(track,source,length,storedStart));
    index++;cue.append(String.format(Locale.ROOT,"FILE \"track%02d.bin\" BINARY\n  TRACK %02d %s\n",index,index,track.cueMode()));
    if(!track.flags().isEmpty())cue.append("    FLAGS ").append(String.join(" ",track.flags())).append('\n');
    if(track.zeroFrames()>0)cue.append("    PREGAP ").append(msf(track.zeroFrames())).append('\n');
    if(storedStart>0)cue.append("    INDEX 00 00:00:00\n");
    cue.append("    INDEX 01 ").append(msf(storedStart)).append('\n');
    int extraIndex=2;for(long extra:track.indices())cue.append(String.format(Locale.ROOT,"    INDEX %02d %s\n",extraIndex++,msf(storedStart+extra)));
   }
   byte[] metadata=cue.toString().getBytes(StandardCharsets.UTF_8);
   needed=Math.addExact(needed,metadata.length);if(needed>budget)throw bad("normalization exceeds import budget");
   if(destination.getParentFile().getUsableSpace()<needed+16L*1024*1024)throw bad("not enough free space");
   Files.createDirectory(destination.toPath());
   try {
    byte[] buffer=new byte[128*1024];index=0;
    for(Prepared item:prepared) {
     File target=new File(destination,String.format(Locale.ROOT,"track%02d.bin",++index));
     try(var input=new RandomAccessFile(item.source(),"r");var output=new FileOutputStream(target)) {
      input.seek(item.track().offset());long remaining=item.length();
      while(remaining>0) {
       if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("TOC normalization cancelled");
       int count=(int)Math.min(buffer.length,remaining);input.readFully(buffer,0,count);
       // cdrdao raw audio is big endian; CUE BINARY CDDA is little endian.
       if(item.track().cueMode().equals("AUDIO"))for(int i=0;i<count;i+=2){byte b=buffer[i];buffer[i]=buffer[i+1];buffer[i+1]=b;}
       output.write(buffer,0,count);remaining-=count;
      }
     }
    }
    File result=new File(destination,"disc.cue");Files.write(result.toPath(),metadata);return result;
   } catch(IOException | RuntimeException error) {
    try(var paths=Files.walk(destination.toPath())) {
     for(Path path:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);
    } catch(IOException cleanup){error.addSuppressed(cleanup);}
    throw error;
   }
  } catch(ArithmeticException error){throw bad("numeric overflow");}
 }
}
