package com.infinifolder.archive

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.apache.commons.compress.archivers.tar.*
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import org.apache.commons.compress.compressors.lzma.LZMACompressorOutputStream
import java.io.ByteArrayOutputStream
import com.infinifolder.storage.FileMagicDetector

class ArchiveFormatMatrixTest {
 @get:Rule val temp=TemporaryFolder()
 private val payload="archive matrix payload".toByteArray()
 private fun tar():ByteArray=ByteArrayOutputStream().also { out ->
  TarArchiveOutputStream(out).use { tar ->
   tar.putArchiveEntry(TarArchiveEntry("folder/inside.txt").apply {size=payload.size.toLong()})
   tar.write(payload);tar.closeArchiveEntry()
  }
 }.toByteArray()
 @Test fun zipSevenZipCpioAndArListAndRead() {
  for(ext in listOf("zip","cbz","7z","cb7","cpio","ar","deb")) {
   val file=temp.newFile("bundle.$ext")
   val path="inside.txt"
   when(ext) {
    "7z","cb7" -> org.apache.commons.compress.archivers.sevenz.SevenZOutputFile(file).use { out ->
     out.putArchiveEntry(org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry().apply {name=path;size=payload.size.toLong()})
     out.write(payload);out.closeArchiveEntry()
    }
    "zip","cbz" -> java.util.zip.ZipOutputStream(file.outputStream()).use { out ->
     out.putNextEntry(java.util.zip.ZipEntry(path));out.write(payload);out.closeEntry()
    }
    "cpio" -> org.apache.commons.compress.archivers.cpio.CpioArchiveOutputStream(file.outputStream()).use { out ->
     out.putArchiveEntry(org.apache.commons.compress.archivers.cpio.CpioArchiveEntry(path,payload.size.toLong()))
     out.write(payload);out.closeArchiveEntry()
    }
    else -> org.apache.commons.compress.archivers.ar.ArArchiveOutputStream(file.outputStream()).use { out ->
     out.putArchiveEntry(org.apache.commons.compress.archivers.ar.ArArchiveEntry(path,payload.size.toLong()))
     out.write(payload);out.closeArchiveEntry()
    }
   }
   for(local in listOf(false,true)) {
    val reader=ArchiveReader(temp.newFolder())
    assertEquals("$ext local=$local",listOf(path),reader.buildTree(null,file.name,{file.inputStream()},file.takeIf {local}).list("").map {it.name})
    assertArrayEquals(payload,reader.openEntryStream(file.name,path,{file.inputStream()},file.takeIf {local}).use {it.readBytes()})
   }
  }
 }
 @Test fun sevenZipListingDoesNotDecodePayloads() {
  val file=temp.newFile("metadata.7z")
  org.apache.commons.compress.archivers.sevenz.SevenZOutputFile(file).use { out ->
   for(name in listOf("one.bin","two.bin")) {
    out.putArchiveEntry(org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry().apply {this.name=name;size=payload.size.toLong()})
    out.write(payload);out.closeArchiveEntry()
   }
  }
  // The generated 7z start header is 32 bytes; its next header is uncompressed.
  // Invalidate only the first LZMA2 payload control byte, retaining valid metadata.
  val bytes=file.readBytes();bytes[32]=0x7f.toByte();file.writeBytes(bytes)
  for(local in listOf(false,true)) {
   val reader=ArchiveReader(temp.newFolder())
   assertEquals(listOf("one.bin","two.bin"),reader.buildTree(null,file.name,{file.inputStream()},file.takeIf {local}).list("").map {it.name})
   assertThrows(java.io.IOException::class.java) {
    reader.openEntryStream(file.name,"one.bin",{file.inputStream()},file.takeIf {local}).use {it.readBytes()}
   }
  }
 }
 @Test fun compressedTarAliasesListAndReadFromLocalAndSequentialSources() {
  val bytes=tar()
  val cases= mutableListOf("tar" to bytes,"cbt" to bytes)
  for((extensions,compress) in listOf<Pair<List<String>,(java.io.OutputStream)->java.io.OutputStream>>(
   listOf("tar.gz","tgz") to {GzipCompressorOutputStream(it)},
   listOf("tar.bz2","tar.bz","tbz","tbz2") to {BZip2CompressorOutputStream(it)},
   listOf("tar.xz","txz") to {XZCompressorOutputStream(it)},
   listOf("tar.lzma","tlz") to {LZMACompressorOutputStream(it)})) {
   val compressed=ByteArrayOutputStream().also { out -> compress(out).use {it.write(bytes)} }.toByteArray()
   cases.addAll(extensions.map {it to compressed})
  }
  for((ext,data) in cases) for(local in listOf(false,true)) {
   val file=temp.newFile("archive-${local}.${ext}").apply {writeBytes(data)}
   val reader=ArchiveReader(temp.newFolder())
   val tree=reader.buildTree(null,file.name,{file.inputStream()},file.takeIf {local})
   assertEquals("$ext local=$local",listOf("folder"),tree.list("").map {it.name})
   assertArrayEquals("$ext local=$local",payload,reader.openEntryStream(file.name,"folder/inside.txt",{file.inputStream()},file.takeIf {local}).use {it.readBytes()})
   println("PASS $ext local=$local magic=${FileMagicDetector.detectFromStream {file.inputStream()}}")
  }
 }
}
