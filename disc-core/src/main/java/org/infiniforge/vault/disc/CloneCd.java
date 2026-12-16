package org.infiniforge.vault.disc;

import java.io.*;
import java.util.*;

/** Original single-session CCD/IMG/SUB metadata adapter. No image payload is changed. */
public final class CloneCd {
 private CloneCd() {}
 public record Track(int number,int control,long start,Integer mode,Map<Integer,Long> indices) {
  public Track {indices=Collections.unmodifiableMap(new TreeMap<>(indices));}
 }
 public record Layout(String imageName,String subName,long sectors,String catalog,List<Track> tracks) {
  public Layout {tracks=List.copyOf(tracks);}
  public List<String> references(){return List.of(imageName,subName);}
 }
 private static IOException bad(String reason){return new IOException("CloneCD: "+reason);}
 private static long value(Map<String,String> section,String key)throws IOException {
  if(section==null || !section.containsKey(key))throw bad("missing "+key);
  String text=section.get(key);
  try {return text.startsWith("0x") || text.startsWith("0X")?Long.parseLong(text.substring(2),16):Long.parseLong(text);}
  catch(NumberFormatException error){throw bad("invalid "+key);}
 }
 private static String stem(String descriptor)throws IOException {
  String path=descriptor.replace('\\','/');
  if(path.startsWith("/") || path.contains(":") || path.contains("\"") || path.contains("\0") || path.contains("\r") || path.contains("\n") ||
     path.length()>512 || Arrays.asList(path.split("/")).contains(".."))throw bad("unsafe descriptor name");
  String name=path.substring(path.lastIndexOf('/')+1);
  if(!name.toLowerCase(Locale.ROOT).endsWith(".ccd") || name.length()<=4)throw bad("expected a CCD descriptor");
  return name.substring(0,name.length()-4);
 }
 public static Layout parse(String descriptorName,String text)throws IOException {
  if(text.length()>1024*1024)throw bad("descriptor exceeds 1 MiB");
  Map<String,Map<String,String>> sections=new LinkedHashMap<>();Map<String,String> section=null;
  for(String raw:text.replace("\ufeff","").split("\\R")) {
   String line=raw.trim();if(line.isEmpty() || line.startsWith(";"))continue;
   if(line.startsWith("[") && line.endsWith("]")) {
    String name=line.substring(1,line.length()-1).trim().toUpperCase(Locale.ROOT);
    if(sections.size()>=256 || sections.containsKey(name))throw bad("duplicate or excessive sections");
    section=new LinkedHashMap<>();sections.put(name,section);
   } else {
    int equals=line.indexOf('=');
    if(section==null || equals<=0 || section.size()>=128)throw bad("invalid or excessive fields");
    String key=line.substring(0,equals).trim().toUpperCase(Locale.ROOT);
    if(section.putIfAbsent(key,line.substring(equals+1).trim())!=null)throw bad("duplicate field "+key);
   }
  }
  long version=value(sections.get("CLONECD"),"VERSION");
  if(version!=2 && version!=3)throw bad("unsupported version");
  Map<String,String> disc=sections.get("DISC");
  if(value(disc,"SESSIONS")!=1)throw bad("multiple sessions are unsupported");
  if(value(disc,"DATATRACKSSCRAMBLED")!=0)throw bad("scrambled data tracks are unsupported");
  if(disc.containsKey("CDTEXTLENGTH") && value(disc,"CDTEXTLENGTH")!=0)throw bad("CD-TEXT needs a native subchannel reader");
  long count=value(disc,"TOCENTRIES");if(count<4 || count>102)throw bad("invalid TOC entry count");
  TreeMap<Integer,Track> tracks=new TreeMap<>();int first=-1,last=-1;long leadout=-1;
  for(int i=0;i<count;i++) {
   var entry=sections.get("ENTRY "+i);
   if(value(entry,"SESSION")!=1 || value(entry,"ADR")!=1)throw bad("unsupported session or TOC address");
   long point=value(entry,"POINT"),control=value(entry,"CONTROL");
   if(control<0 || control>15 || (control&8)!=0)throw bad("unsupported track control flags");
   if(point>=1 && point<=99) {
    long start=value(entry,"PLBA");if(start<0)throw bad("negative track start");
    int number=(int)point;Map<Integer,Long> indices=new TreeMap<>();indices.put(1,start);Integer mode=null;
    var extra=sections.get("TRACK "+number);
    if(extra!=null) {
     if(extra.containsKey("MODE")) {
      long m=value(extra,"MODE");if(m<0 || m>2 || ((m>0)!=((control&4)!=0)))throw bad("track mode conflicts with TOC");
      mode=(int)m;
     }
     for(String key:extra.keySet())if(key.startsWith("INDEX ")) {
      int index;try {index=Integer.parseInt(key.substring(6).trim());}catch(NumberFormatException error){throw bad("invalid index number");}
      long position=value(extra,key);if(index<0 || index>99 || position<0 || (index==1 && position!=start))throw bad("invalid track index");
      indices.put(index,position);
     }
    }
    if(tracks.putIfAbsent(number,new Track(number,(int)control,start,mode,indices))!=null)throw bad("duplicate track");
   } else if(point==0xa0) {
    if(first!=-1)throw bad("duplicate first-track entry");first=(int)value(entry,"PMIN");
   } else if(point==0xa1) {
    if(last!=-1)throw bad("duplicate last-track entry");last=(int)value(entry,"PMIN");
   } else if(point==0xa2) {
    if(leadout!=-1)throw bad("duplicate lead-out entry");leadout=value(entry,"PLBA");
   } else throw bad("unsupported TOC point");
  }
  if(first<1 || last>99 || last<first || tracks.size()!=last-first+1 || tracks.firstKey()!=first || tracks.lastKey()!=last || leadout<=0)
   throw bad("incomplete disc table");
  long previous=-1;
  for(Track track:tracks.values()) {if(track.start()<=previous || track.start()>=leadout)throw bad("track starts are not ordered");previous=track.start();}
  String catalog=disc.get("CATALOG");
  if(catalog!=null && !catalog.matches("[0-9]{13}"))throw bad("invalid catalog");
  String base=stem(descriptorName);
  return new Layout(base+".img",base+".sub",leadout,catalog,new ArrayList<>(tracks.values()));
 }
 private static int bcd(int v)throws IOException {
  if((v&15)>9 || ((v>>4)&15)>9)throw bad("non-BCD subchannel position");
  return ((v>>4)&15)*10+(v&15);
 }
 private static long position(byte[] q,int offset)throws IOException {
  int minutes=bcd(q[offset]&255),seconds=bcd(q[offset+1]&255),frames=bcd(q[offset+2]&255);
  if(seconds>=60 || frames>=75)throw bad("invalid subchannel MSF");
  return (minutes*60L+seconds)*75+frames;
 }
 private static boolean checksum(byte[] sector) {
  int crc=0;
  for(int i=12;i<22;i++) {
   crc^=(sector[i]&255)<<8;
   for(int bit=0;bit<8;bit++)crc=((crc<<1)^((crc&0x8000)!=0?0x1021:0))&0xffff;
  }
  return (crc^0xffff)==((sector[22]&255)<<8 | sector[23]&255);
 }
 private static String msf(long frame){return String.format(Locale.ROOT,"%02d:%02d:%02d",frame/4500,frame/75%60,frame%75);}
 /** Validate private IMG/SUB copies and return a CUE that references the unchanged image.
  * Ordinary Q timing/indices are preserved; nonstandard/raw subchannel features fail explicitly.
  */
 public record Prepared(String cueText,long unmappedRwSectors,long skippedQRecords) {}
 public static String cueText(Layout layout,File image,File sub)throws IOException {
  return prepare(layout,image,sub,false).cueText();
 }
 /** permitUnrepresentedSubchannels is for cores with no raw subchannel input; source SUB stays unchanged and omissions are surfaced. */
 public static Prepared prepare(Layout layout,File image,File sub,boolean permitUnrepresentedSubchannels)throws IOException {
  validateImage(layout,image);
  if(!sub.isFile() || sub.length()%96!=0 || sub.length()/96!=layout.sectors())throw bad("SUB size does not match IMG");
  Map<Integer,Track> byNumber=new HashMap<>();Map<Integer,TreeMap<Integer,Long>> indices=new HashMap<>();Set<Integer> observed=new HashSet<>();Set<String> explicitSeen=new HashSet<>();
  for(Track track:layout.tracks()) {byNumber.put(track.number(),track);indices.put(track.number(),new TreeMap<>(track.indices()));}
  long rwSectors=0,skippedQ=0;
  try(var input=new DataInputStream(new BufferedInputStream(new FileInputStream(sub),128*1024))) {
   byte[] sector=new byte[96],q=new byte[12];
   for(long lba=0;lba<layout.sectors();lba++) {
    if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("CloneCD preparation cancelled");
    input.readFully(sector);
    boolean rw=false;for(int i=24;i<96;i++)if(sector[i]!=0){rw=true;break;}
    if(rw) {if(!permitUnrepresentedSubchannels)throw bad("R-W subchannels need a native subchannel reader");rwSectors++;}
    if(!checksum(sector)) {
     if(!permitUnrepresentedSubchannels)throw bad("nonstandard or damaged Q CRC at sector "+lba);
     skippedQ++;continue;
    }
    System.arraycopy(sector,12,q,0,12);
    if((q[0]&15)!=1)continue; // Catalog/ISRC packets have no position/index information.
    try {
    int number=bcd(q[1]&255),index=bcd(q[2]&255);Track track=byNumber.get(number);
    if(track==null || ((q[0]&255)>>4)!=track.control() || position(q,7)-150!=lba)throw bad("Q position conflicts with disc table");
    if(index==0) {
     if(lba>=track.start() || position(q,3)!=track.start()-lba-1)throw bad("invalid stored pregap");
    } else {
     if(lba<track.start() || position(q,3)!=lba-track.start())throw bad("invalid track-relative position");
     observed.add(number);
    }
    Long explicit=track.indices().get(index);
    if(explicit!=null && explicit==lba)explicitSeen.add(number+":"+index);
    if(explicit!=null && index!=1 && lba<explicit)throw bad("explicit index conflicts with SUB");
    TreeMap<Integer,Long> map=indices.get(number);
    if(index==0 || index>=2)map.merge(index,lba,Math::min);
    } catch(IOException invalidPosition) {
     if(!permitUnrepresentedSubchannels)throw invalidPosition;
     skippedQ++;
    }
   }
  }
  for(Track track:layout.tracks()) {
   if(!observed.contains(track.number()))throw bad("missing valid Q track positions");
   for(int index:track.indices().keySet())
    if(index!=1 && !explicitSeen.contains(track.number()+":"+index))throw bad("explicit index not found in SUB");
  }
  return new Prepared(renderCue(layout,image,indices),rwSectors,skippedQ);
 }

 /** Convert declared TOC timing only. Indices visible exclusively in SUB are not represented. */
 public static String cueFromToc(Layout layout,File image)throws IOException {
  validateImage(layout,image);
  Map<Integer,TreeMap<Integer,Long>> indices=new HashMap<>();
  for(Track track:layout.tracks())indices.put(track.number(),new TreeMap<>(track.indices()));
  return renderCue(layout,image,indices);
 }

 private static void validateImage(Layout layout,File image)throws IOException {
  if(!image.isFile() || image.length()%2352!=0 || image.length()/2352!=layout.sectors())
   throw bad("IMG size does not match lead-out");
 }

 private static String renderCue(Layout layout,File image,Map<Integer,TreeMap<Integer,Long>> indices)throws IOException {
  StringBuilder cue=new StringBuilder();
  if(layout.catalog()!=null)cue.append("CATALOG ").append(layout.catalog()).append('\n');
  cue.append("FILE \"").append(layout.imageName()).append("\" BINARY\n");
  try(var data=new RandomAccessFile(image,"r")) {
   long previous=-1;
   for(int t=0;t<layout.tracks().size();t++) {
    Track track=layout.tracks().get(t);
    int mode=0;
    if((track.control()&4)!=0) {
     data.seek(Math.multiplyExact(track.start(),2352));byte[] header=new byte[16];data.readFully(header);
     if(header[0]!=0 || header[11]!=0)throw bad("invalid raw data sync");
     for(int i=1;i<11;i++)if((header[i]&255)!=255)throw bad("invalid raw data sync");
     mode=header[15]&255;if(mode!=1 && mode!=2)throw bad("unsupported raw data mode");
    }
    if(track.mode()!=null && track.mode()!=mode)throw bad("explicit mode conflicts with IMG");
    cue.append(String.format(Locale.ROOT,"  TRACK %02d %s\n",track.number(),mode==0?"AUDIO":"MODE"+mode+"/2352"));
    List<String> flags=new ArrayList<>();if((track.control()&2)!=0)flags.add("DCP");if((track.control()&1)!=0)flags.add("PRE");
    if(!flags.isEmpty())cue.append("    FLAGS ").append(String.join(" ",flags)).append('\n');
    long end=t+1<layout.tracks().size()?indices.get(layout.tracks().get(t+1).number()).firstEntry().getValue():layout.sectors();
    int next=0;
    for(var entry:indices.get(track.number()).entrySet()) {
     if(entry.getKey()!=0 && entry.getKey()!=1 && entry.getKey()!=next)throw bad("nonsequential extra indices");
     if(entry.getValue()<=previous || entry.getValue()>=end)throw bad("overlapping or out-of-range indices");
     cue.append(String.format(Locale.ROOT,"    INDEX %02d %s\n",entry.getKey(),msf(entry.getValue())));
     previous=entry.getValue();next=entry.getKey()+1;
    }
   }
  } catch(ArithmeticException error){throw bad("numeric overflow");}
  return cue.toString();
 }
}
