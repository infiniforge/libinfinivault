package com.infinifolder.archive

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Runs the actual packaged native binding on ART, not a desktop substitute. */
@RunWith(AndroidJUnit4::class)
class NativeArchiveAndroidTest {
 @Test fun zstandardTarAndStandalonePayloadCanBeBrowsed() {
  val directory=File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,"zstd-probe-${System.nanoTime()}").apply {mkdirs()}
  try {
   val payload="compressed entry payload".toByteArray()
   val tar=java.io.ByteArrayOutputStream().also { bytes ->
    org.apache.commons.compress.archivers.tar.TarArchiveOutputStream(bytes).use { out ->
     out.putArchiveEntry(org.apache.commons.compress.archivers.tar.TarArchiveEntry("inside.txt").apply {size=payload.size.toLong()})
     out.write(payload);out.closeArchiveEntry()
    }
   }.toByteArray()
   for(name in listOf("sample.tar.zst","sample.tzst","sample.zst")) {
    val compressed=java.io.ByteArrayOutputStream().also { bytes ->
     org.apache.commons.compress.compressors.zstandard.ZstdCompressorOutputStream(bytes).use {it.write(if(name=="sample.zst") payload else tar)}
    }.toByteArray()
    val file=File(directory,name).apply {writeBytes(compressed)}
    for(local in listOf(false,true)) {
     val scratch=File(directory,"scratch-$name-$local").apply {mkdirs()}
     val reader=ArchiveReader(scratch)
     val tree=reader.buildTree(null,name,{file.inputStream()},file.takeIf {local})
     val entry=tree.list("").single()
     assertArrayEquals(payload,reader.openEntryStream(name,entry.path,{file.inputStream()},file.takeIf {local}).use {it.readBytes()})
    }
   }
  } finally {directory.deleteRecursively()}
 }
 @Test fun rarCanListAndOpenAfterNativeInitialization() {
  val directory=File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,"rar-probe-${System.nanoTime()}").apply {mkdirs()}
  try {
   // Original generated RAR4 stored-entry fixture, matching header/data CRCs.
   val data=android.util.Base64.decode("UmFyIRoHAM+QcwAADQAAAAAAAABkJ3QAgDEAFgAAABYAAAADYdYz7QAAAAAUMBEApIEAAGZvbGRlci9pbnNpZGUudHh0YXJjaGl2ZSBtYXRyaXggcGF5bG9hZASwewAABwA=",android.util.Base64.DEFAULT)
   for(name in listOf("stored.rar","comic.cbr","extensionless")) for(local in listOf(false,true)) {
    val file=File(directory,name).apply {writeBytes(data)}
    val scratch=File(directory,"scratch-$name-$local").apply {mkdirs()}
    val reader=ArchiveReader(scratch)
    val tree=reader.buildTree(null,name,{file.inputStream()},file.takeIf {local})
    assertEquals(listOf("folder"),tree.list("").map {it.name})
    assertEquals("archive matrix payload",reader.openEntryStream(name,"folder/inside.txt",{file.inputStream()},file.takeIf {local}).use {it.reader().readText()})
   }
   assertTrue(net.sf.sevenzipjbinding.SevenZip.isInitializedSuccessfully())
  } finally {directory.deleteRecursively()}
 }
}
