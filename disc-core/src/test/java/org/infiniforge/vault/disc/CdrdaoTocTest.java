package org.infiniforge.vault.disc;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

public class CdrdaoTocTest {
 @Test public void metadataPlanKeepsTrackExtentsAndBigEndianAudioWithoutCopyingPayload()throws Exception {
  var plan=CdrdaoToc.plan(fixture(),Map.of("disc.bin",2352L*10),1024*1024);
  assertEquals(List.of(0L,7056L,11760L,18816L),plan.windows().stream().map(CdrdaoToc.Window::offset).toList());
  assertEquals(List.of(7056L,4704L,7056L,4704L),plan.windows().stream().map(CdrdaoToc.Window::length).toList());
  assertTrue(plan.cue().contains("FILE \"track01.bin\" MOTOROLA"));
  assertTrue(plan.cue().contains("FILE \"track02.bin\" BINARY"));
  assertTrue(plan.cue().contains("PREGAP 00:02:00"));
  assertThrows(IOException.class,()->CdrdaoToc.plan(fixture(),Map.of("disc.bin",2352L),1024*1024));
 }

 private static String fixture() {
  return """
   CD_ROM
   CATALOG "0000000000000"
   TRACK AUDIO
   NO COPY
   NO PRE_EMPHASIS
   TWO_CHANNEL_AUDIO
   FILE "disc.bin" 0 00:00:03
   TRACK MODE1_RAW
   ZERO MODE1_RAW 00:02:00
   DATAFILE "disc.bin" #7056 00:00:02 // source data only
   START 00:02:00
   TRACK AUDIO
   SILENCE 00:02:00
   FILE "disc.bin" #11760 0 00:00:03
   START 00:02:00
   TRACK AUDIO
   FILE "disc.bin" #11760 00:00:03 00:00:02
   """;
 }
 @Test public void sharedBinOffsetsLengthsAndGapsArePreserved()throws Exception {
  var layout=CdrdaoToc.parse(fixture());
  assertEquals(List.of("disc.bin"),layout.references());assertEquals(4,layout.tracks().size());
  assertEquals(7056,layout.tracks().get(1).offset());
  assertEquals(150,layout.tracks().get(1).zeroFrames());
  assertEquals(18816,layout.tracks().get(3).offset());
  Path root=Files.createTempDirectory("toc");File source=root.resolve("disc.bin").toFile();
  byte[] original=new byte[10*2352];for(int i=0;i<original.length;i++)original[i]=(byte)(i%251);
  Files.write(source.toPath(),original);
  File output=root.resolve("normalized").toFile();
  File cue=CdrdaoToc.normalize(fixture(),root.toFile(),output,1024*1024);
  String text=Files.readString(cue.toPath());
  assertTrue(text.contains("TRACK 02 MODE1/2352\n    PREGAP 00:02:00\n    INDEX 01 00:00:00"));
  assertArrayEquals(Arrays.copyOfRange(original,7056,11760),Files.readAllBytes(new File(output,"track02.bin").toPath()));
  byte[] audio=Files.readAllBytes(new File(output,"track04.bin").toPath());
  assertEquals(original[18817],audio[0]);assertEquals(original[18816],audio[1]);
  assertArrayEquals(original,Files.readAllBytes(source.toPath()));
 }
 @Test public void reported43TrackLayoutFitsExactSourceExtent()throws Exception {
  StringBuilder text=new StringBuilder("""
   CD_ROM
   TRACK AUDIO
   FILE "disc.bin" 0 00:45:71
   TRACK MODE1_RAW
   ZERO MODE1_RAW 00:02:00
   DATAFILE "disc.bin" #8104992 01:52:06
   START 00:02:00
   TRACK AUDIO
   SILENCE 00:02:00
   FILE "disc.bin" #27875904 0 02:03:39
   START 00:02:00
   """);
  String[] starts={"02:03:39","04:07:00","06:13:22","08:18:25","10:10:13","12:17:55","14:39:43","16:58:34","19:10:05","21:08:63","23:08:27","26:09:01","29:06:51","31:30:64","33:11:19","35:33:69","37:12:57","42:12:51","44:57:49","46:52:07","48:49:23","49:52:33","52:05:62","54:51:44","58:04:33","59:03:14","59:21:65","60:21:68","61:02:02","61:24:25","61:43:42","62:17:04","62:27:70","63:33:24","64:44:42","65:50:21","66:05:35","66:53:08","68:08:46","68:47:70"};
  String[] lengths={"02:03:36","02:06:22","02:05:03","01:51:63","02:07:42","02:21:63","02:18:66","02:11:46","01:58:58","01:59:39","03:00:49","02:57:50","02:24:13","01:40:30","02:22:50","01:38:63","04:59:69","02:44:73","01:54:33","01:57:16","01:03:10","02:13:29","02:45:57","03:12:64","00:58:56","00:18:51","01:00:03","00:40:09","00:22:23","00:19:17","00:33:37","00:10:66","01:05:29","01:11:18","01:05:54","00:15:14","00:47:48","01:15:38","00:39:24","01:04:19"};
  for(int i=0;i<starts.length;i++)text.append("TRACK AUDIO\nFILE \"disc.bin\" #27875904 ").append(starts[i]).append(' ').append(lengths[i]).append('\n');
  var layout=CdrdaoToc.parse(text.toString());assertEquals(43,layout.tracks().size());
  var last=layout.tracks().get(42);assertEquals(767377632,last.offset()+last.bytes());
  long previous=0;for(var track:layout.tracks()){assertEquals(previous,track.offset());previous+=track.bytes();}
 }
 @Test public void allows99TracksAndRejects100()throws Exception {
  String text="CD_DA\n"+ "TRACK AUDIO\nFILE \"disc.bin\" 0 00:00:01\n".repeat(99);
  assertEquals(99,CdrdaoToc.parse(text).tracks().size());
  assertThrows(IOException.class,()->CdrdaoToc.parse(text+"TRACK AUDIO\nFILE \"disc.bin\" 0 00:00:01"));
 }
 @Test public void storedPregapUsesIndex00AndIndicesStayTrackRelative()throws Exception {
  Path root=Files.createTempDirectory("toc-index");Files.write(root.resolve("disc.bin"),new byte[10*2352]);
  File result=CdrdaoToc.normalize("CD_DA\nTRACK AUDIO\nFILE \"disc.bin\" 0 00:00:10\nSTART 00:00:02\nINDEX 00:00:03",root.toFile(),root.resolve("out").toFile(),1024*1024);
  assertTrue(Files.readString(result.toPath()).contains("INDEX 00 00:00:00\n    INDEX 01 00:00:02\n    INDEX 02 00:00:05"));
 }
 @Test public void malformedUnsafeUnsupportedAndUnalignedLayoutsFail() {
  for(String command:List.of("FILE \"../secret\" 0 00:00:01","FILE \"disc.bin\" #1 0 00:00:01",
      "FILE \"disc.bin\" 0 00:00:75","FILE \"audio.wav\" 0 00:00:01","FIFO \"source\" 00:00:01","ZERO MODE1_RAW 00:02:00\nFILE \"disc.bin\" 0 00:00:01",
      "FILE \"disc.bin\" 0 00:00:01\nFILE \"other.bin\" 0 00:00:01")) {
   assertThrows(command,IOException.class,()->CdrdaoToc.parse("CD_DA\nTRACK AUDIO\n"+command));
  }
 }
 @Test public void interruptedCopyRemovesOutputAndPreservesInput()throws Exception {
  Path root=Files.createTempDirectory("toc-interrupted");byte[] bytes=new byte[2352];Files.write(root.resolve("disc.bin"),bytes);
  File output=root.resolve("out").toFile();Thread.currentThread().interrupt();
  try {
   assertThrows(InterruptedIOException.class,()->CdrdaoToc.normalize("CD_DA\nTRACK AUDIO\nFILE \"disc.bin\" 0 00:00:01",root.toFile(),output,100000));
  } finally {Thread.interrupted();}
  assertFalse(output.exists());assertArrayEquals(bytes,Files.readAllBytes(root.resolve("disc.bin")));
 }
 @Test public void preflightPreservesExistingOutputSourceAndBudget()throws Exception {
  Path root=Files.createTempDirectory("toc-limits");File source=root.resolve("disc.bin").toFile();byte[] bytes=new byte[2352];
  Files.write(source.toPath(),bytes);String text="CD_DA\nTRACK AUDIO\nFILE \"disc.bin\" 0 00:00:01";
  File existing=root.resolve("exists").toFile();existing.mkdir();Files.writeString(existing.toPath().resolve("keep"),"keep");
  assertThrows(IOException.class,()->CdrdaoToc.normalize(text,root.toFile(),existing,100000));
  assertEquals("keep",Files.readString(existing.toPath().resolve("keep")));
  File output=root.resolve("out").toFile();
  assertThrows(IOException.class,()->CdrdaoToc.normalize(text,root.toFile(),output,1));assertFalse(output.exists());
  assertThrows(IOException.class,()->CdrdaoToc.normalize(text.replace("00:00:01","00:00:02"),root.toFile(),output,100000));assertFalse(output.exists());
  assertArrayEquals(bytes,Files.readAllBytes(source.toPath()));
 }
}
