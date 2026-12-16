package org.infiniforge.vault.disc;
import org.junit.Test;
import static org.junit.Assert.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

public class DiscFavoriteExportTest {
 private static byte[] image() {
  byte[] b=new byte[(32+75)*2352];
  for(int s=0;s<32;s++){int off=s*2352;Arrays.fill(b,off+1,off+11,(byte)255);b[off+15]=1;Arrays.fill(b,off+16,off+16+2048,(byte)s);}
  for(int i=32*2352;i<b.length;i++)b[i]=(byte)(i*73);
  return b;
 }
 private static void cleanup(File root){File[] files=root.listFiles();if(files!=null)for(File f:files)cleanup(f);root.delete();}
 @Test public void splitsPrivateBinPreservesPregapIndicesAndEveryDataByte()throws Exception {
  File root=Files.createTempDirectory("disc-export").toFile();
  try {
   byte[] original=image();File bin=new File(root,"disc.bin");Files.write(bin.toPath(),original);
   File cue=new File(root,"disc.cue");Files.write(cue.toPath(),("FILE \"disc.bin\" BINARY\n TRACK 01 MODE1/2352\n INDEX 01 00:00:00\n TRACK 02 AUDIO\n INDEX 00 00:00:32\n INDEX 01 00:00:34\n").getBytes());
   assertTrue(DiscFavoriteExport.canConvert(cue));
   File zip=DiscFavoriteExport.convert(cue,new File(root,"out"),"flac",(input,frames,out,progress)->{
    assertEquals(75*588,frames);assertArrayEquals(Arrays.copyOfRange(original,32*2352,original.length),input.readAllBytes());Files.write(out.toPath(),new byte[]{'f','L','a','C'});
   },(label,done,total)->{});
   try(ZipFile archive=new ZipFile(zip)) {
    byte[] data=archive.getInputStream(archive.getEntry("track01.bin")).readAllBytes();assertArrayEquals(Arrays.copyOfRange(original,0,32*2352),data);
    assertEquals(ZipEntry.STORED,archive.getEntry("track01.bin").getMethod());
    assertEquals(ZipEntry.STORED,archive.getEntry("track02.flac").getMethod());
    String sheet=new String(archive.getInputStream(archive.getEntry("disc.cue")).readAllBytes());
    assertTrue(sheet.contains("track02.flac"));assertTrue(sheet.contains("INDEX 00 00:00:00"));assertTrue(sheet.contains("INDEX 01 00:00:02"));
   }
   assertArrayEquals(original,Files.readAllBytes(bin.toPath()));
  }finally {cleanup(root);}
 }
 @Test public void modeTwoRawSectorsRemainByteIdentical()throws Exception {
  File root=Files.createTempDirectory("disc-mode2").toFile();
  try {
   byte[] bytes=image();bytes[15]=2;
   File bin=new File(root,"disc.bin");Files.write(bin.toPath(),bytes);
   File cue=new File(root,"disc.cue");
   Files.writeString(cue.toPath(),"FILE \"disc.bin\" BINARY\n TRACK 01 MODE2/2352\n INDEX 01 00:00:00\n TRACK 02 AUDIO\n INDEX 01 00:00:32\n");
   assertTrue(DiscFavoriteExport.canConvert(cue));
   File zip=DiscFavoriteExport.convert(cue,new File(root,"out"),"flac",
    (i,f,o,p)->Files.write(o.toPath(),new byte[]{1}),(s,d,t)->{});
   try(ZipFile archive=new ZipFile(zip)) {
    assertArrayEquals(Arrays.copyOfRange(bytes,0,32*2352),archive.getInputStream(archive.getEntry("track01.bin")).readAllBytes());
    assertTrue(new String(archive.getInputStream(archive.getEntry("disc.cue")).readAllBytes()).contains("MODE2/2352"));
   }
  }finally {cleanup(root);}
 }
 @Test public void positionalReaderUsesTrackWindowsAndReportsReadingBeforeEncoding()throws Exception {
  File root=Files.createTempDirectory("disc-range-export").toFile();
  try {
   byte[] original=image();File bin=new File(root,"disc.bin");
   // Only metadata exists locally. Payload must come from the supplied positional reader.
   try(RandomAccessFile file=new RandomAccessFile(bin,"rw")){file.setLength(original.length);}
   File cue=new File(root,"disc.cue");Files.writeString(cue.toPath(),"FILE \"disc.bin\" BINARY\nTRACK 01 MODE1/2352\nINDEX 01 00:00:00\nTRACK 02 AUDIO\nINDEX 01 00:00:32\n");
   List<String> steps=new ArrayList<>();List<Long> offsets=new ArrayList<>();
   DiscFavoriteExport.convert(cue,new File(root,"out"),"mp3",(input,frames,out,progress)->{
    assertEquals("Reading track 2 of 2",steps.get(steps.size()-2));
    assertArrayEquals(Arrays.copyOfRange(original,32*2352,original.length),input.readAllBytes());
    Files.write(out.toPath(),new byte[]{1,2,3});progress.update("Encoding",frames,frames);
   },(step,done,total)->{if(steps.isEmpty()||!steps.get(steps.size()-1).equals(step))steps.add(step);},
   (source,offset,length)->{offsets.add(offset);assertTrue(length<original.length);return new ByteArrayInputStream(original,(int)offset,(int)length);});
   assertEquals(List.of(0L,32L*2352),offsets);
   assertTrue(steps.indexOf("Reading track 2 of 2")<steps.indexOf("Encoding track 2 of 2"));
   assertFalse(new File(root,"out/reading-track.raw").exists());
  }finally {cleanup(root);}
 }

 @Test public void tocConversionReadsOriginalWindowsAndSwapsCddaSamples()throws Exception {
  File root=Files.createTempDirectory("toc-range-export").toFile();
  try {
   byte[] original=image();File bin=new File(root,"disc.bin");try(RandomAccessFile f=new RandomAccessFile(bin,"rw")){f.setLength(original.length);}
   File toc=new File(root,"disc.toc");Files.writeString(toc.toPath(),"CD_ROM\nTRACK MODE1_RAW\nDATAFILE \"disc.bin\" #0 00:00:32\nTRACK AUDIO\nFILE \"disc.bin\" #75264 00:00:00 00:01:00\n");
   assertTrue(DiscFavoriteExport.canConvert(toc));List<Long> offsets=new ArrayList<>();
   DiscFavoriteExport.convert(toc,new File(root,"out"),"flac",(input,frames,out,progress)->{
    byte[] expected=Arrays.copyOfRange(original,32*2352,original.length);
    for(int i=0;i<expected.length;i+=2){byte b=expected[i];expected[i]=expected[i+1];expected[i+1]=b;}
    assertArrayEquals(expected,input.readAllBytes());Files.write(out.toPath(),new byte[]{1});
   },(s,d,t)->{},(file,offset,length)->{assertEquals(bin,file);offsets.add(offset);return new ByteArrayInputStream(original,(int)offset,(int)length);});
   assertEquals(List.of(0L,75264L),offsets);
  }finally {cleanup(root);}
 }

 @Test public void rawMixedTrackIsoUsesLayoutRatherThanFilenameForEligibility()throws Exception {
  File root=Files.createTempDirectory("disc-iso-named-raw").toFile();
  try {
   File image=new File(root,"game.ISO");Files.write(image.toPath(),image());
   File cue=new File(root,"disc.cue");Files.writeString(cue.toPath(),"FILE \"game.ISO\" BINARY\nTRACK 01 MODE1/2352\nINDEX 01 00:00:00\nTRACK 02 AUDIO\nINDEX 01 00:00:32\n");
   assertTrue(DiscFavoriteExport.canConvert(cue));
   File zip=DiscFavoriteExport.convert(cue,new File(root,"out"),"flac",(input,frames,out,progress)->{assertEquals(75L*2352,input.readAllBytes().length);Files.write(out.toPath(),new byte[]{1});},(s,d,t)->{});
   assertTrue(zip.isFile());
   Files.writeString(cue.toPath(),"FILE \"game.ISO\" BINARY\nTRACK 01 MODE1/2048\nINDEX 01 00:00:00\n");
   assertFalse(DiscFavoriteExport.canConvert(cue));
  }finally {cleanup(root);}
 }

 @Test public void dataBecomesReadyBeforeLeadingAudioAndKeepsCompleteCueTimeline()throws Exception {
  File root=Files.createTempDirectory("disc-data-first").toFile();
  try {
   byte[] dataFirst=image(),audioFirst=new byte[dataFirst.length];
   System.arraycopy(dataFirst,32*2352,audioFirst,0,75*2352);System.arraycopy(dataFirst,0,audioFirst,75*2352,32*2352);
   File bin=new File(root,"disc.iso");Files.write(bin.toPath(),audioFirst);
   File cue=new File(root,"disc.cue");Files.writeString(cue.toPath(),"FILE \"disc.iso\" BINARY\nTRACK 01 AUDIO\nINDEX 01 00:00:00\nTRACK 02 MODE1/2352\nINDEX 01 00:01:00\n");
   boolean[] ready={false};List<Long> offsets=new ArrayList<>();
   DiscFavoriteExport.convert(cue,new File(root,"out"),"flac",(input,frames,out,progress)->{
    assertTrue(ready[0]);assertEquals(75L*588,frames);Files.write(out.toPath(),new byte[]{1});
   },(s,d,t)->{},(file,offset,length)->{offsets.add(offset);return new ByteArrayInputStream(audioFirst,(int)offset,(int)length);},
   (sheet,audio)->{
    assertTrue(sheet.isFile());assertEquals(32*2352,new File(sheet.getParentFile(),"track02.bin").length());
    assertFalse(new File(sheet.getParentFile(),"track01.flac").exists());
    assertEquals(1,audio.size());assertEquals(1,audio.get(0).number());assertEquals(75L*588,audio.get(0).frames());
    String text=Files.readString(sheet.toPath());assertTrue(text.indexOf("TRACK 01 AUDIO")<text.indexOf("TRACK 02 MODE1/2352"));ready[0]=true;
   });
   assertTrue(ready[0]);assertEquals(List.of(75L*2352,0L),offsets);assertFalse(new File(root,"out/track01.flac.part").exists());
  }finally {cleanup(root);}
 }

 @Test public void multipleSourceFilesKeepNumberingModesAndAllIndexes()throws Exception {
  File root=Files.createTempDirectory("multi-source-cd").toFile();
  try {
   Files.write(new File(root,"data.bin").toPath(),Arrays.copyOfRange(image(),0,32*2352));
   byte[] audio=new byte[150*2352];Arrays.fill(audio,(byte)53);
   Files.write(new File(root,"audio.bin").toPath(),audio);
   File cue=new File(root,"disc.cue");
   Files.writeString(cue.toPath(),"CATALOG 1234567890123\nTITLE \"Test disc\"\n"+
    "FILE \"data.bin\" BINARY\nTRACK 03 MODE1/2352\nINDEX 01 00:00:00\n"+
    "FILE \"audio.bin\" BINARY\nTRACK 04 AUDIO\nPREGAP 00:02:00\nINDEX 00 00:00:00\nINDEX 01 00:00:02\nINDEX 02 00:00:15\n"+
    "TRACK 05 AUDIO\nINDEX 00 00:01:00\nINDEX 01 00:01:02\nPOSTGAP 00:01:00\n");
   assertTrue(DiscFavoriteExport.canConvert(cue));
   File zip=DiscFavoriteExport.convert(cue,new File(root,"out"),"flac",(input,frames,out,progress)->{
    assertEquals(75L*588,frames);assertEquals(75*2352,input.readAllBytes().length);Files.write(out.toPath(),new byte[]{1});
   },(s,d,t)->{});
   try(ZipFile archive=new ZipFile(zip)) {
    String text=new String(archive.getInputStream(archive.getEntry("disc.cue")).readAllBytes());
    for(String expected:List.of("CATALOG 1234567890123","TITLE \"Test disc\"","TRACK 03 MODE1/2352",
      "TRACK 04 AUDIO","TRACK 05 AUDIO","PREGAP 00:02:00","INDEX 02 00:00:15","POSTGAP 00:01:00"))
     assertTrue(expected,text.contains(expected));
    assertArrayEquals(Arrays.copyOfRange(image(),0,32*2352),
     archive.getInputStream(archive.getEntry("track03.bin")).readAllBytes());
    for(ZipEntry entry:Collections.list(archive.entries()))assertEquals(ZipEntry.STORED,entry.getMethod());
   }
  }finally {cleanup(root);}
 }

 @Test public void actualLinkedOutputDirectoryStillRejectsConversion()throws Exception {
  File root=Files.createTempDirectory("disc-output-guard").toFile();
  try {
   File bin=new File(root,"disc.bin");Files.write(bin.toPath(),image());
   File cue=new File(root,"disc.cue");Files.writeString(cue.toPath(),"FILE \"disc.bin\" BINARY\nTRACK 01 MODE1/2352\nINDEX 01 00:00:00\nTRACK 02 AUDIO\nINDEX 01 00:00:32\n");
   File outside=new File(root,"outside");assertTrue(outside.mkdir());File linked=new File(root,"linked");Files.createSymbolicLink(linked.toPath(),outside.toPath());
   try {DiscFavoriteExport.convert(cue,linked,"mp3",(i,f,o,p)->fail("Encoder reached linked output"),(s,d,t)->{});fail("Linked destination accepted");}
   catch(IOException expected){assertTrue(expected.getMessage().contains("linked output"));}
   assertEquals(0,outside.list().length);Files.delete(linked.toPath());
  }finally {cleanup(root);}
 }

}
