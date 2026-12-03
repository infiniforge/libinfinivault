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
 /** Caller-owned positional source; no staging or ownership transfer is implied. */
 public interface Source {
  long size()throws IOException;
  int readAt(long position,byte[] bytes,int offset,int length)throws IOException;
 }
 private static Source fileSource(RandomAccessFile file) {
  return new Source() {
   public long size()throws IOException {return file.length();}
   public int readAt(long pos,byte[] bytes,int offset,int length)throws IOException {
    return file.getChannel().read(java.nio.ByteBuffer.wrap(bytes,offset,length),pos);
   }
  };
 }
 private static final class Cursor {
  final Source source;final long length;long position;long cached=-1;int available;
  final byte[] cache=new byte[8192],scalar=new byte[8];
  Cursor(Source source)throws IOException {this.source=source;length=source.size();if(length<0)throw bad("source size unavailable");}
  long length(){return length;}long getFilePointer(){return position;}
  void seek(long pos)throws IOException {if(pos<0 || pos>length)throw bad("seek outside source");position=pos;}
  void skipBytes(int n)throws IOException {seek(position+n);}
  void readFully(byte[] out)throws IOException {readFully(out,0,out.length);}
  void readFully(byte[] out,int offset,int count)throws IOException {
   while(count>0) {
    if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("NRG import cancelled");
    if(count>cache.length) {
     int n=source.readAt(position,out,offset,count);if(n<=0 || n>count)throw new EOFException("NRG source ended early");
     position+=n;offset+=n;count-=n;continue;
    }
    if(cached<0 || position<cached || position>=cached+available) {
     cached=position;available=source.readAt(position,cache,0,(int)Math.min(cache.length,length-position));
     if(available<=0 || available>cache.length)throw new EOFException("NRG source ended early");
    }
    int n=Math.min(count,available-(int)(position-cached));System.arraycopy(cache,(int)(position-cached),out,offset,n);
    position+=n;offset+=n;count-=n;
   }
  }
  int readUnsignedByte()throws IOException {readFully(scalar,0,1);return scalar[0]&255;}
  int readUnsignedShort()throws IOException {readFully(scalar,0,2);return (scalar[0]&255)<<8 | scalar[1]&255;}
  int readInt()throws IOException {readFully(scalar,0,4);return (scalar[0]&255)<<24 | (scalar[1]&255)<<16 | (scalar[2]&255)<<8 | scalar[3]&255;}
  long readLong()throws IOException {long high=Integer.toUnsignedLong(readInt());return high<<32 | Integer.toUnsignedLong(readInt());}
 }
 public record Track(long offset,long index1,long end,int sectorSize,String cueMode,long pregap) {
  public long bytes() {return end-offset;}
 }
 public record Layout(List<Track> tracks,long metadataOffset) {
  public Layout { tracks=List.copyOf(tracks); }
 }
 private static IOException bad(String message) {return new IOException("NRG: "+message);}
 private static long uint(Cursor f)throws IOException {return Integer.toUnsignedLong(f.readInt());}
 private static long number(Cursor f,boolean wide)throws IOException {
  long value=wide?f.readLong():uint(f);if(value<0)throw bad("offset exceeds supported range");return value;
 }
 private static String tag(Cursor f)throws IOException {
  byte[] bytes=new byte[4];f.readFully(bytes);return new String(bytes,StandardCharsets.US_ASCII);
 }
 private static int size(int mode)throws IOException {
  return switch(mode) {case 0->2048;case 3->2336;case 5,6,7->2352;
   default->throw bad("unsupported track mode "+mode+" (cooked Mode 2 and subchannel-bearing layouts are not supported)");};
 }
 private static String mode(int mode)throws IOException {
  return switch(mode) {case 0->"MODE1/2048";case 3->"MODE2/2336";case 5->"MODE1/2352";case 6->"MODE2/2352";case 7->"AUDIO";default->throw bad("unsupported track mode");};
 }
 public static Layout inspect(File source)throws IOException {
  try(var file=new RandomAccessFile(source,"r")) {return inspect(fileSource(file));}
 }
 public static Layout inspect(Source source)throws IOException {
  {var f=new Cursor(source);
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
    if(id.equals("MTYP")) {if(bytes!=4 || (uint(f) & ~0x581L)!=0)throw bad("only CD media types are supported");}
    if(id.equals("SINF")) {if(bytes!=4 || ++sessions>1)throw bad("multisession discs are unsupported");sessionTracks=uint(f);}
    if(id.equals("DAOI") || id.equals("DAOX")) {
     if(dao!=null)throw bad("multiple DAO tables/sessions");
     boolean wide=id.equals("DAOX");int record=wide?42:30;
     if(bytes<22 || (bytes-22)%record!=0)throw bad("invalid DAO table size");
     int count=(int)((bytes-22)/record);if(count<1 || count>99)throw bad("invalid track count");
     f.seek(data+18);int sessionType=f.readUnsignedByte();
     if(sessionType!=0 && sessionType!=0x20)throw bad("unsupported DAO session type");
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
      if(gap!=0)throw bad("unsupported ETN track timeline");
      // TAO LSNs exclude the standard silent 150-frame inter-track pregaps.
      gap=i==0?0:150;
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
 private static String cueText(Layout layout)throws IOException {
  StringBuilder cue=new StringBuilder();int index=0;
  for(var track:layout.tracks()) {
   String name=String.format(Locale.ROOT,"track%02d.bin",++index);
    cue.append("FILE \"").append(name).append("\" BINARY\n  TRACK ").append(String.format(Locale.ROOT,"%02d",index)).append(' ').append(track.cueMode()).append('\n');
    long gap=(track.index1()-track.offset())/track.sectorSize();
    if(track.pregap()>0)cue.append("    PREGAP ").append(msf(track.pregap())).append('\n');
    if(gap>0)cue.append("    INDEX 00 00:00:00\n");
    cue.append("    INDEX 01 ").append(msf(gap)).append('\n');
  }
  return cue.toString();
 }
 /** Destination must not exist; failed/cancelled output is removed. Never modifies source. */
 public static File normalize(File source,File destination,long budget)throws IOException {
  try(var file=new RandomAccessFile(source,"r")) {return normalize(fileSource(file),destination,budget);}
 }
 public static File normalize(Source source,File destination,long budget)throws IOException {
  Layout layout=inspect(source);byte[] cue=cueText(layout).getBytes(StandardCharsets.UTF_8);long needed=cue.length;
  if(needed>budget)throw bad("normalization exceeds import budget");
  for(var track:layout.tracks()) {if(track.bytes()>budget-needed)throw bad("normalization exceeds import budget");needed+=track.bytes();}
  File parent=destination.getAbsoluteFile().getParentFile();
  if(parent==null || !parent.isDirectory() || parent.getUsableSpace()-1024*1024<needed)throw bad("insufficient working space");
  Files.createDirectory(destination.toPath());
  try {var input=new Cursor(source);
   byte[] buffer=new byte[128*1024];int index=0;
   for(var track:layout.tracks()) {
    String name=String.format(Locale.ROOT,"track%02d.bin",++index);
    input.seek(track.offset());
    try(var out=Files.newOutputStream(new File(destination,name).toPath(),StandardOpenOption.CREATE_NEW)) {
     for(long remaining=track.bytes();remaining>0;) {
      if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("NRG import cancelled");
      int n=(int)Math.min(buffer.length,remaining);input.readFully(buffer,0,n);out.write(buffer,0,n);remaining-=n;
     }
    }

   }
   File result=new File(destination,"disc.cue");Files.write(result.toPath(),cue,StandardOpenOption.CREATE_NEW);return result;
  } catch(IOException|RuntimeException failure) {
   try(var files=Files.walk(destination.toPath())) {for(var path:files.sorted(Comparator.reverseOrder()).collect(java.util.stream.Collectors.toList()))Files.deleteIfExists(path);}
   catch(IOException cleanup) {failure.addSuppressed(cleanup);}
   throw failure;
  }
 }
}
