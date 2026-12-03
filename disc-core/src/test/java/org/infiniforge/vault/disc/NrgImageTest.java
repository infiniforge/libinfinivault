package org.infiniforge.vault.disc;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import static org.junit.Assert.*;
public class NrgImageTest {
 @Rule public TemporaryFolder temp=new TemporaryFolder();
 private byte[] bytes(int size,int seed) {byte[] b=new byte[size];new Random(seed).nextBytes(b);return b;}
 private void chunk(DataOutputStream d,String id,byte[] body)throws IOException {d.writeBytes(id);d.writeInt(body.length);d.write(body);}
 private File image(boolean wide,boolean dao,boolean audio)throws Exception {
  byte[] data=bytes(2048*2,1),music=audio?bytes(2352*3,2):new byte[0];
  File f=temp.newFile();
  try(var out=new DataOutputStream(new FileOutputStream(f))) {
   out.write(data);out.write(music);int count=audio?2:1;
   var body=new ByteArrayOutputStream();var table=new DataOutputStream(body);
   if(dao) {table.write(new byte[20]);table.writeByte(1);table.writeByte(count);}
   for(int i=0;i<count;i++) {
    long offset=i==0?0:data.length,length=i==0?data.length:music.length;int mode=i==0?0:7;
    if(dao) {
     table.write(new byte[12]);table.writeShort(i==0?2048:2352);table.writeByte(mode);table.write(new byte[3]);
     if(wide) {table.writeLong(offset);table.writeLong(offset);table.writeLong(offset+length);}
     else {table.writeInt((int)offset);table.writeInt((int)offset);table.writeInt((int)(offset+length));}
    } else {
     if(wide) {table.writeLong(offset);table.writeLong(length);}else{table.writeInt((int)offset);table.writeInt((int)length);}
     table.writeInt(mode);table.writeInt(i==0?0:2);if(wide)table.writeLong(0);else table.writeInt(0);
    }
   }
   chunk(out,dao?(wide?"DAOX":"DAOI"):(wide?"ETN2":"ETNF"),body.toByteArray());
   chunk(out,"SINF",new byte[]{0,0,0,(byte)count});chunk(out,"END!",new byte[0]);
   out.writeBytes(wide?"NER5":"NERO");if(wide)out.writeLong(data.length+music.length);else out.writeInt(data.length+music.length);
  }
  return f;
 }
 @Test public void positionalSourceInspectsMetadataWithoutScanningTrackData()throws Exception {
  File file=image(true,true,true);byte[] content=Files.readAllBytes(file.toPath());
  long metadata=NrgImage.inspect(file).metadataOffset();long[] read={0};
  NrgImage.Source source=new NrgImage.Source() {
   public long size(){return content.length;}
   public int readAt(long position,byte[] out,int offset,int length) {
    int n=Math.min(length,content.length-(int)position);if(n<=0)return -1;
    System.arraycopy(content,(int)position,out,offset,n);read[0]+=n;return n;
   }
  };
  assertEquals(2,NrgImage.inspect(source).tracks().size());
  assertTrue("Metadata inspection must not scan payload",read[0]<metadata);
  File destination=new File(temp.getRoot(),"positional");
  NrgImage.normalize(source,destination,100000);
  assertArrayEquals(bytes(4096,1),Files.readAllBytes(new File(destination,"track01.bin").toPath()));
 }
 @Test public void failedPositionalReadRemovesNewOutput()throws Exception {
  byte[] content=Files.readAllBytes(image(false,false,false).toPath());
  NrgImage.Source source=new NrgImage.Source() {
   public long size(){return content.length;}
   public int readAt(long position,byte[] out,int offset,int length)throws IOException {
    if(position==0)throw new IOException("Disconnected");
    int n=Math.min(length,content.length-(int)position);if(n<=0)return -1;System.arraycopy(content,(int)position,out,offset,n);return n;
   }
  };
  File destination=new File(temp.getRoot(),"failed");
  try {NrgImage.normalize(source,destination,100000);fail();}catch(IOException expected){}
  assertFalse(destination.exists());
 }
 @Test public void rawModeOneAndModeTwoTracksRemainByteExact()throws Exception {
  for(int mode:new int[]{3,5,6}) {
   int sector=mode==3?2336:2352;byte[] payload=bytes(sector*2,mode);File f=temp.newFile();
   try(var out=new DataOutputStream(new FileOutputStream(f))) {
    out.write(payload);out.writeBytes("ETNF");out.writeInt(20);out.writeInt(0);out.writeInt(payload.length);out.writeInt(mode);out.writeInt(0);out.writeInt(0);
    out.writeBytes("END!");out.writeInt(0);out.writeBytes("NERO");out.writeInt(payload.length);
   }
   File cue=NrgImage.normalize(f,new File(temp.getRoot(),"mode-"+mode),100000);
   assertArrayEquals(payload,Files.readAllBytes(new File(cue.getParentFile(),"track01.bin").toPath()));
   assertTrue(Files.readString(cue.toPath()).contains(mode==5?"MODE1/2352":mode==6?"MODE2/2352":"MODE2/2336"));
  }
 }
 @Test public void oldAndNewDaoAndEtnPreserveMixedTrackPayloads()throws Exception {
  for(boolean wide:new boolean[]{false,true})for(boolean dao:new boolean[]{false,true}) {
   File source=image(wide,dao,true),dest=new File(temp.getRoot(),"normalized-"+wide+dao);
   byte[] original=Files.readAllBytes(source.toPath());var layout=NrgImage.inspect(source);
   assertEquals(2,layout.tracks().size());File cue=NrgImage.normalize(source,dest,100000);
   assertArrayEquals(bytes(4096,1),Files.readAllBytes(new File(dest,"track01.bin").toPath()));
   assertArrayEquals(bytes(2352*3,2),Files.readAllBytes(new File(dest,"track02.bin").toPath()));
   String text=Files.readString(cue.toPath());assertTrue(text.contains("TRACK 01 MODE1/2048"));assertTrue(text.contains("TRACK 02 AUDIO"));
   assertEquals(!dao,text.contains("PREGAP 00:02:00"));assertArrayEquals(original,Files.readAllBytes(source.toPath()));
  }
 }
 @Test public void rejectsMissingFooterAndOutOfBoundsChunks()throws Exception {
  File f=image(false,false,false);byte[] original=Files.readAllBytes(f.toPath());
  for(int trim:new int[]{1,6,8}) {Files.write(f.toPath(),Arrays.copyOf(original,original.length-trim));try{NrgImage.inspect(f);fail();}catch(IOException expected){}}
  Files.write(f.toPath(),original);try(var r=new RandomAccessFile(f,"rw")){r.seek(4096+4);r.writeInt(Integer.MAX_VALUE);}
  try{NrgImage.inspect(f);fail();}catch(IOException expected){}
 }
 @Test public void refusesUnknownModesAndOverlappingTracks()throws Exception {
  for(int mode:new int[]{2,15,16,17,255}) {
   File f=image(false,false,false);try(var r=new RandomAccessFile(f,"rw")){r.seek(4096+8+8);r.writeInt(mode);}
   try{NrgImage.inspect(f);fail("mode "+mode);}catch(IOException expected){}
  }
  File f=image(true,true,true);try(var r=new RandomAccessFile(f,"rw")){r.seek(4096+2352*3+8+22+42+18);r.writeLong(0);}
  try{NrgImage.inspect(f);fail();}catch(IOException expected){}
 }
 @Test public void budgetsAndExistingDestinationsNeverDestroyData()throws Exception {
  File source=image(true,true,false),dest=new File(temp.getRoot(),"target");
  for(long budget:new long[]{100,4096}) {try{NrgImage.normalize(source,dest,budget);fail();}catch(IOException expected){}assertFalse(dest.exists());}
  assertTrue(dest.mkdir());File marker=new File(dest,"keep");Files.writeString(marker.toPath(),"keep");
  try{NrgImage.normalize(source,dest,100000);fail();}catch(IOException expected){}assertEquals("keep",Files.readString(marker.toPath()));
 }
 @Test public void supports64BitTrackOffsetsWithoutReadingTrackPayload()throws Exception {
  File f=temp.newFile();long offset=0x100000000L,metadata=offset+2048;
  try(var out=new RandomAccessFile(f,"rw")) {
   out.seek(metadata);out.writeBytes("ETN2");out.writeInt(32);out.writeLong(offset);out.writeLong(2048);out.writeInt(0);out.writeInt(0);out.writeLong(0);
   out.writeBytes("END!");out.writeInt(0);out.writeBytes("NER5");out.writeLong(metadata);
  }
  assertEquals(offset,NrgImage.inspect(f).tracks().get(0).offset());
 }
 @Test public void daoStoredPregapIsRetainedAsIndex00()throws Exception {
  File f=image(true,true,true);long meta=4096+2352*3;
  try(var out=new RandomAccessFile(f,"rw")){out.seek(meta+8+22+42+26);out.writeLong(4096+2352);}
  File cue=NrgImage.normalize(f,new File(temp.getRoot(),"gaps"),100000);
  assertTrue(Files.readString(cue.toPath()).contains("INDEX 00 00:00:00\n    INDEX 01 00:00:01"));
 }
}
