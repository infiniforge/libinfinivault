package org.infiniforge.vault.disc;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

public class CloneCdTest {
 public static String descriptor(long[] starts,int[] controls,long end) {
  StringBuilder text=new StringBuilder("[CloneCD]\nVersion=3\n[Disc]\nTocEntries="+(starts.length+3)+"\nSessions=1\nDataTracksScrambled=0\nCDTextLength=0\nCatalog=0000000000000\n");
  text.append("[Entry 0]\nSession=1\nADR=1\nControl=0\nPoint=0xa0\nPMin=1\n");
  text.append("[Entry 1]\nSession=1\nADR=1\nControl=0\nPoint=0xa1\nPMin=").append(starts.length).append('\n');
  text.append("[Entry 2]\nSession=1\nADR=1\nControl=0\nPoint=0xa2\nPLBA=").append(end).append('\n');
  for(int i=0;i<starts.length;i++)text.append("[Entry ").append(i+3).append("]\nSession=1\nADR=1\nControl=").append(controls[i]).append("\nPoint=").append(i+1).append("\nPLBA=").append(starts[i]).append('\n');
  return text.toString();
 }
 private static int bcd(long n){return (int)((n/10)*16+n%10);}
 private static void time(byte[] q,int at,long frames) {
  q[at]=(byte)bcd(frames/4500);q[at+1]=(byte)bcd(frames/75%60);q[at+2]=(byte)bcd(frames%75);
 }
 public static int crc(byte[] q) {
  int result=0;for(int i=0;i<10;i++){result^=(q[i]&255)<<8;for(int b=0;b<8;b++)result=(result<<1)^((result&0x8000)!=0?0x1021:0);}
  return (result^0xffff)&65535;
 }
 public static void writeSub(File file,long[] starts,long[] gaps,int[] controls,long sectors)throws Exception {
  try(var output=new FileOutputStream(file)) {
   for(long lba=0;lba<sectors;lba++) {
    int track=0;while(track+1<starts.length && lba>=starts[track+1]-gaps[track+1])track++;
    boolean gap=lba<starts[track];byte[] q=new byte[12],record=new byte[96];
    q[0]=(byte)((controls[track]<<4)|1);q[1]=(byte)bcd(track+1);q[2]=(byte)(gap?0:1);
    time(q,3,gap?starts[track]-lba-1:lba-starts[track]);time(q,7,lba+150);
    int crc=crc(q);q[10]=(byte)(crc>>8);q[11]=(byte)crc;
    System.arraycopy(q,0,record,12,12);if(gap)Arrays.fill(record,0,12,(byte)255);
    output.write(record);
   }
  }
 }
 private static Path fixture()throws Exception {
  Path root=Files.createTempDirectory("clonecd");
  try(var file=new RandomAccessFile(root.resolve("disc.img").toFile(),"rw")) {
   file.setLength(12*2352);byte[] header=new byte[16];Arrays.fill(header,1,11,(byte)255);header[15]=1;file.write(header);
  }
  writeSub(root.resolve("disc.sub").toFile(),new long[]{0,6,10},new long[]{0,2,1},new int[]{4,0,0},12);
  return root;
 }
 private static CloneCd.Layout layout()throws Exception{return CloneCd.parse("disc.ccd",descriptor(new long[]{0,6,10},new int[]{4,0,0},12));}
 @Test public void absentTrackSectionsUseTocAndSubchannelIndicesWithoutChangingSources()throws Exception {
  Path root=fixture();byte[] image=Files.readAllBytes(root.resolve("disc.img")),sub=Files.readAllBytes(root.resolve("disc.sub"));
  String cue=CloneCd.cueText(layout(),root.resolve("disc.img").toFile(),root.resolve("disc.sub").toFile());
  assertTrue(cue.contains("FILE \"disc.img\" BINARY\n  TRACK 01 MODE1/2352\n    INDEX 01 00:00:00"));
  assertTrue(cue.contains("TRACK 02 AUDIO\n    INDEX 00 00:00:04\n    INDEX 01 00:00:06"));
  assertTrue(cue.contains("TRACK 03 AUDIO\n    INDEX 00 00:00:09\n    INDEX 01 00:00:10"));
  assertArrayEquals(image,Files.readAllBytes(root.resolve("disc.img")));assertArrayEquals(sub,Files.readAllBytes(root.resolve("disc.sub")));
 }
 @Test public void tocOnlyConversionUsesDeclaredIndicesWithoutReadingSub() throws Exception {
  Path root=fixture();
  Files.delete(root.resolve("disc.sub"));
  String text=descriptor(new long[]{0,6,10},new int[]{4,0,0},12)+"[TRACK 2]\nMODE=0\nINDEX 0=4\nINDEX 1=6\n";
  String cue=CloneCd.cueFromToc(CloneCd.parse("disc.ccd",text),root.resolve("disc.img").toFile());
  assertTrue(cue.contains("TRACK 02 AUDIO\n    INDEX 00 00:00:04\n    INDEX 01 00:00:06"));
  assertTrue(cue.contains("TRACK 03 AUDIO\n    INDEX 01 00:00:10"));
 }

 @Test public void reported17TrackGeometryAndImplicitCompanions()throws Exception {
  long[] starts={0,64156,85567,106240,123414,140312,156220,172057,187259,202134,214997,227580,239873,250039,256670,258557,279445};
  int[] controls=new int[17];controls[0]=4;
  var result=CloneCd.parse("folder/Disc [EU].ccd",descriptor(starts,controls,284044));
  assertEquals(17,result.tracks().size());assertEquals(668071488,result.sectors()*2352);
  assertEquals(List.of("Disc [EU].img","Disc [EU].sub"),result.references());
 }
 @Test public void knownQChecksumVectorMatchesCdStandard() {
  byte[] q={0x41,1,1,0,0,0,0,0,2,0,0,0};
  assertEquals(0x2832,crc(q));
 }
 @Test public void badCrcAndRwNeedExplicitOptInAndAreCounted()throws Exception {
  Path root=fixture();File image=root.resolve("disc.img").toFile(),sub=root.resolve("disc.sub").toFile();
  try(var file=new RandomAccessFile(sub,"rw")){file.seek(96+24);file.write(1);file.seek(2*96+22);file.write(0);}
  assertThrows(IOException.class,()->CloneCd.cueText(layout(),image,sub));
  var allowed=CloneCd.prepare(layout(),image,sub,true);
  assertEquals(1,allowed.unmappedRwSectors());assertEquals(1,allowed.skippedQRecords());
  assertTrue(allowed.cueText().contains("TRACK 03 AUDIO"));
 }
 @Test public void unsupportedMalformedAndUnsafeMetadataIsRejected()throws Exception {
  String text=descriptor(new long[]{0,6,10},new int[]{4,0,0},12);
  for(String changed:List.of(text.replace("Sessions=1","Sessions=2"),text.replace("DataTracksScrambled=0","DataTracksScrambled=1"),
      text.replace("CDTextLength=0","CDTextLength=18"),text.replace("TocEntries=6","TocEntries=7"),
      text.replace("Point=2","Point=1"),text.replace("PLBA=6","PLBA=0"),text+"\n[Disc]\nSessions=1")) {
   assertThrows(IOException.class,()->CloneCd.parse("disc.ccd",changed));
  }
  assertThrows(IOException.class,()->CloneCd.parse("../disc.ccd",text));
 }
 @Test public void truncationAndImageModeMismatchFailBeforeOutput()throws Exception {
  Path root=fixture();File image=root.resolve("disc.img").toFile(),sub=root.resolve("disc.sub").toFile();
  try(var file=new RandomAccessFile(sub,"rw")){file.setLength(file.length()-96);}
  assertThrows(IOException.class,()->CloneCd.cueText(layout(),image,sub));
  writeSub(sub,new long[]{0,6,10},new long[]{0,2,1},new int[]{4,0,0},12);
  try(var file=new RandomAccessFile(image,"rw")){file.seek(15);file.write(0);}
  assertThrows(IOException.class,()->CloneCd.cueText(layout(),image,sub));
 }
 @Test public void full99TrackTableUsesDecimalValuesAnd100IsRejected()throws Exception {
  long[] starts=new long[99];int[] controls=new int[99];for(int i=0;i<99;i++)starts[i]=i;
  assertEquals(99,CloneCd.parse("disc.ccd",descriptor(starts,controls,99)).tracks().size());
  assertThrows(IOException.class,()->CloneCd.parse("disc.ccd",descriptor(new long[100],new int[100],101)));
 }
}
