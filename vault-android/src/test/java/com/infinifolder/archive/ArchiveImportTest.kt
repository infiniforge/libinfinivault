package com.infinifolder.archive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.*
import java.util.zip.*
import org.apache.commons.compress.archivers.tar.*
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream

class ArchiveImportTest {
 @get:Rule val temp=TemporaryFolder()
 private val rom=ByteArray(1024*1024) {(it*17).toByte()}
 private fun zip(stored:Boolean):File=temp.newFile().also { file ->
  ZipOutputStream(file.outputStream()).use {out ->
   val entry=ZipEntry("games/a.nes")
   if(stored) {entry.method=ZipEntry.STORED;entry.size=rom.size.toLong();entry.crc=CRC32().apply {update(rom)}.value}
   out.putNextEntry(entry);out.write(rom);out.closeEntry()
  }
 }
 @Test fun storedZipUsesDirectWindowAndCatalogDoesNotReadWholePayload() {
  val file=zip(true);val bytes=file.readBytes();var read=0L;var closed=false
  val dev=object:BlockDevice by MemoryBlockDevice(bytes,true) {
   override fun readAt(offset:Long,buffer:ByteArray,dstOffset:Int,length:Int):Int {
    val n=minOf(length,(file.length()-offset).toInt()).coerceAtLeast(0)
    System.arraycopy(bytes,offset.toInt(),buffer,dstOffset,n);read+=n;return n
   }
   override fun close() {closed=true}
  }
  val reader=ArchiveReader(temp.newFolder())
  assertNotNull(reader.catalogForImport("bundle.zip",{BlockDeviceInputStream(dev)},device=dev).getEntry("games/a.nes"))
  assertTrue("Catalog should read headers rather than all stored payload",read<rom.size)
  val borrowed=object:BlockDevice by dev {override fun close() {}}
  val window=reader.getEntryBlockDevice("bundle.zip","games/a.nes",borrowed)!!
  assertArrayEquals(rom.copyOfRange(4096,4104),window.readBytes(4096,8))
  assertFalse(closed)
 }
 @Test fun cpioWindowsUsePhysicalOffsetsIncludingFilenameTerminators() {
  for(format in listOf<Short>(1,2,4,8)) {
   val bytes=ByteArrayOutputStream().also {buffer ->
    org.apache.commons.compress.archivers.cpio.CpioArchiveOutputStream(buffer,format).use {out ->
     for(name in listOf("first-padding.txt","game.nes")) {
      val entry=org.apache.commons.compress.archivers.cpio.CpioArchiveEntry(format,name,rom.size.toLong())
      if(format==2.toShort())entry.chksum=rom.sumOf {it.toLong() and 255}
      out.putArchiveEntry(entry);out.write(rom);out.closeArchiveEntry()
     }
    }
   }.toByteArray()
   val reader=ArchiveReader(temp.newFolder())
   val window=reader.getEntryBlockDevice("bundle.cpio","game.nes",MemoryBlockDevice(bytes,true))!!
   assertArrayEquals("CPIO format=$format",rom,window.readBytes(0,rom.size))
  }
 }
 @Test fun encryptedStoredZipCannotExposeRawWindow() {
  val file=zip(true);val bytes=file.readBytes()
  // Set the encryption flags in local and central headers without supplying a password.
  for(i in 0 until bytes.size-10) {
   if(bytes[i]==0x50.toByte() && bytes[i+1]==0x4b.toByte()) {
    if(bytes[i+2]==3.toByte() && bytes[i+3]==4.toByte())bytes[i+6]=(bytes[i+6].toInt() or 1).toByte()
    if(bytes[i+2]==1.toByte() && bytes[i+3]==2.toByte())bytes[i+8]=(bytes[i+8].toInt() or 1).toByte()
   }
  }
  val reader=ArchiveReader(temp.newFolder())
  assertNull(reader.getEntryBlockDevice("bundle.zip","games/a.nes",MemoryBlockDevice(bytes,true)))
 }
 @Test fun compressedZipAndTarGzipCopyOutAreBoundedAndByteExact() {
  val zip=zip(false)
  val tar=temp.newFile()
  GzipCompressorOutputStream(tar.outputStream()).use {gz -> TarArchiveOutputStream(gz).use {out ->
   out.putArchiveEntry(TarArchiveEntry("games/a.nes").apply {size=rom.size.toLong()});out.write(rom);out.closeArchiveEntry()
  } }
  for((name,file) in listOf("bundle.zip" to zip,"bundle.tar.gz" to tar)) {
   val reader=ArchiveReader(temp.newFolder())
   assertNotNull(reader.catalogForImport(name,{file.inputStream()},file).getEntry("games/a.nes"))
   assertArrayEquals(rom,reader.openImportEntry(name,"games/a.nes",{file.inputStream()},rom.size.toLong(),file).use {it.readBytes()})
   try {reader.openImportEntry(name,"games/a.nes",{file.inputStream()},10,file).use {it.readBytes()};fail()}catch(expected:IOException){}
  }
 }
}
