package org.infiniforge.vault.disc;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Bounded, read-only Nero CD track metadata and track-payload-preserving BIN/CUE normalization.
 * Format facts checked against libMirage image-nrg and libcdio nrg.h; no vendor code copied.
 */
public final class NrgImage {
 private NrgImage() {}
 public record Track(long offset,long index1,long end,int sectorSize,String cueMode,long pregap) {
  public long bytes() {return end-offset;}
 }
 public record Layout(List<Track> tracks,long metadataOffset) {
  public Layout { tracks=List.copyOf(tracks); }
 }
 private static IOException bad(String message) {return new IOException("NRG: "+message);}
 private static long uint(RandomAccessFile f)throws IOException {return Integer.toUnsignedLong(f.readInt());}
 private static long number(RandomAccessFile f,boolean wide)throws IOException {
  long value=wide?f.readLong():uint(f);if(value<0)throw bad("offset exceeds supported range");return value;
 }
 private static String tag(RandomAccessFile f)throws IOException {
  byte[] bytes=new byte[4];f.readFully(bytes);return new String(bytes,StandardCharsets.US_ASCII);
 }
 private static int size(int mode)throws IOException {
  return switch(mode) {case 0->2048;case 3->2336;case 5,6,7->2352;
   default->throw bad("unsupported track mode "+mode+" (subchannel and cooked Mode 2 layouts cannot be normalized losslessly)");};
 }
 private static String mode(int mode)throws IOException {
  return switch(mode) {case 0->"MODE1/2048";case 3->"MODE2/2336";case 5->"MODE1/2352";case 6->"MODE2/2352";case 7->"AUDIO";default->throw bad("unsupported track mode");};
 }
 public static Layout inspect(File source)throws IOException {
  try(var f=new RandomAccessFile(source,"r")) {
   long length=f.length(),footer,metadata;
   if(length<16)throw bad("truncated footer");
   f.seek(length-12);String signature=tag(f);
   if(signature.equals("NER5")) {footer=length-12;metadata=number(f,true);}
   else {f.seek(length-8);if(!tag(f).equals("NERO"))throw bad("missing Nero footer");footer=length-8;metadata=uint(f);}
   if(metadata<0 || metadata>footer-8 || footer-metadata>1024*1024)throw bad("invalid or oversized metadata");
   List<Track> dao=null,etn=null;int sessions=0;long sessionTracks=-1;boolean ended=false;long pos=metadata;
   while(pos<footer) {
    if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("NRG import cancelled");
    if(footer-pos<8)throw bad("truncated chunk header");
    f.seek(pos);String id=tag(f);long bytes=uint(f),data=f.getFilePointer();
    if(bytes>footer-data)throw bad("chunk outside metadata");
    long next=data+bytes;
    if(id.equals("END!")) {if(bytes!=0 || next!=footer)throw bad("invalid end marker");ended=true;break;}
    if(id.equals("SINF")) {if(bytes!=4 || ++sessions>1)throw bad("multisession discs are unsupported");sessionTracks=uint(f);}
    if(id.equals("DAOI") || id.equals("DAOX")) {
     if(dao!=null)throw bad("multiple DAO tables/sessions");
     boolean wide=id.equals("DAOX");int record=wide?42:30;
     if(bytes<22 || (bytes-22)%record!=0)throw bad("invalid DAO table size");
     int count=(int)((bytes-22)/record);if(count<1 || count>99)throw bad("invalid track count");
     f.seek(data+20);int first=f.readUnsignedByte(),last=f.readUnsignedByte();
     if(first!=1 || last!=count)throw bad("unsupported DAO track range");
     dao=new ArrayList<>();
     for(int i=0;i<count;i++) {
      f.seek(data+22+(long)i*record+12);int sector=f.readUnsignedShort(),type=f.readUnsignedByte();f.skipBytes(3);
      if(sector!=size(type))throw bad("track mode/sector size mismatch");
      long start=number(f,wide),index1=number(f,wide),end=number(f,wide);
      dao.add(new Track(start,index1,end,sector,mode(type),0));
     }
    }
    if(id.equals("ETNF") || id.equals("ETN2")) {
     if(etn!=null)throw bad("multiple ETN tables/sessions");
     boolean wide=id.equals("ETN2");int record=wide?32:20;
     if(bytes==0 || bytes%record!=0 || bytes/record>99)throw bad("invalid ETN table size");
     etn=new ArrayList<>();long previousLsn=0,previousSectors=0;
     for(int i=0;i<bytes/record;i++) {
      f.seek(data+(long)i*record);long start=number(f,wide),n=number(f,wide);long type=uint(f),lsn=uint(f);
      if(type>255)throw bad("invalid track mode");int sector=size((int)type);
      if(n>Long.MAX_VALUE-start)throw bad("track extent overflow");
      long gap=i==0?lsn:lsn-previousLsn-previousSectors;
      if(gap<0 || gap>450000 || (i==0 && gap!=0))throw bad("unsupported ETN track timeline");
      etn.add(new Track(start,start,start+n,sector,mode((int)type),gap));previousLsn=lsn;previousSectors=n/sector;
     }
    }
    pos=next;
   }
   if(!ended)throw bad("missing end marker");
   var tracks=dao!=null?dao:etn;
   if(tracks==null || tracks.isEmpty())throw bad("missing supported DAO/ETN track table");
   if(sessionTracks!=-1 && sessionTracks!=tracks.size())throw bad("session/track count mismatch");
   long previousEnd=0;
   for(var t:tracks) {
    if(t.offset()<previousEnd || t.index1()<t.offset() || t.index1()>=t.end() || t.end()>metadata ||
       t.bytes()<=0 || t.bytes()%t.sectorSize()!=0 || (t.index1()-t.offset())%t.sectorSize()!=0)
      throw bad("invalid, overlapping or misaligned track extent");
    previousEnd=t.end();
   }
   return new Layout(tracks,metadata);
  }
 }
 private static String msf(long sectors)throws IOException {
  if(sectors<0 || sectors>=100L*60*75)throw bad("CUE time exceeds supported range");
  return String.format(Locale.ROOT,"%02d:%02d:%02d",sectors/4500,(sectors/75)%60,sectors%75);
 }
 /** Destination must not exist; failed/cancelled output is removed. Never modifies source. */
 public static File normalize(File source,File destination,long budget)throws IOException {
  Layout layout=inspect(source);long needed=0;
  for(var track:layout.tracks()) {if(track.bytes()>budget-needed)throw bad("normalization exceeds import budget");needed+=track.bytes();}
  File parent=destination.getAbsoluteFile().getParentFile();
  if(parent==null || !parent.isDirectory() || parent.getUsableSpace()-1024*1024<needed)throw bad("insufficient working space");
  Files.createDirectory(destination.toPath());
  try(var input=new RandomAccessFile(source,"r")) {
   StringBuilder cue=new StringBuilder();byte[] buffer=new byte[128*1024];int index=0;
   for(var track:layout.tracks()) {
    String name=String.format(Locale.ROOT,"track%02d.bin",++index);
    input.seek(track.offset());
    try(var out=Files.newOutputStream(new File(destination,name).toPath(),StandardOpenOption.CREATE_NEW)) {
     for(long remaining=track.bytes();remaining>0;) {
      if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("NRG import cancelled");
      int n=(int)Math.min(buffer.length,remaining);input.readFully(buffer,0,n);out.write(buffer,0,n);remaining-=n;
     }
    }
    cue.append("FILE \"").append(name).append("\" BINARY\n  TRACK ").append(String.format(Locale.ROOT,"%02d",index)).append(' ').append(track.cueMode()).append('\n');
    long gap=(track.index1()-track.offset())/track.sectorSize();
    if(track.pregap()>0)cue.append("    PREGAP ").append(msf(track.pregap())).append('\n');
    if(gap>0)cue.append("    INDEX 00 00:00:00\n");
    cue.append("    INDEX 01 ").append(msf(gap)).append('\n');
   }
   File result=new File(destination,"disc.cue");Files.write(result.toPath(),cue.toString().getBytes(StandardCharsets.UTF_8),StandardOpenOption.CREATE_NEW);return result;
  } catch(IOException|RuntimeException failure) {
   try(var files=Files.walk(destination.toPath())) {for(var path:files.sorted(Comparator.reverseOrder()).collect(java.util.stream.Collectors.toList()))Files.deleteIfExists(path);}
   catch(IOException cleanup) {failure.addSuppressed(cleanup);}
   throw failure;
  }
 }
}
