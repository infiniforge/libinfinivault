package com.infinifolder.archive

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ArchiveMetadataRangeTest {
    @Test fun indexedMetadataDoesNotSilentlyDownloadAStreamOnlyArchive() {
        val dir=java.nio.file.Files.createTempDirectory("metadata-no-full-download").toFile()
        try {
            val reader=ArchiveReader(dir)
            var opened=false
            try {
                reader.buildTree(null,"remote.zip",{opened=true;error("Entire source was opened")},metadataOnly=true)
                fail("Stream-only indexed archive was silently accepted")
            } catch(expected:java.io.IOException) {assertTrue(expected.message!!.contains("range"))}
            assertFalse(opened);assertTrue(dir.listFiles().orEmpty().isEmpty())
        } finally {dir.deleteRecursively()}
    }

    @Test fun readOnlySourceRequestsNativeAccessWithoutInvokingTheStagingHook() {
        var nativeCalls = 0
        val provider = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader,
            arrayOf(com.infinifolder.storage.StorageProvider::class.java, com.infinifolder.storage.NativeRandomAccessProvider::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "openNativeSeekable" -> { nativeCalls++; com.infinifolder.model.ProviderResult.Unsupported(com.infinifolder.model.ResourceCapability.SEEK) }
                "openSeekable" -> error("Read-only catalog invoked the potentially staged access hook")
                else -> error("Unexpected provider call: ${method.name}")
            }
        } as com.infinifolder.storage.StorageProvider
        assertNull(SeekableSourceResolver.open(provider, com.infinifolder.model.ResourceRef("remote", "opaque"), false))
        assertEquals(1, nativeCalls)
    }

    @Test fun catalogAndCueUseRangesWithoutDownloadingTheBinOrStagingTheArchive() {
        val dir = java.nio.file.Files.createTempDirectory("archive-metadata-ranges").toFile()
        try {
            val payload = ByteArray(8 * 1024 * 1024) { (it * 17).toByte() }
            val cue = "FILE \"disc.bin\" BINARY\n TRACK 01 MODE1/2352\n INDEX 01 00:00:00\n".toByteArray()
            val output = ByteArrayOutputStream()
            ZipOutputStream(output).use { zip ->
                val bin = ZipEntry("disc.bin").apply {
                    method = ZipEntry.STORED; size = payload.size.toLong(); compressedSize = size
                    crc = CRC32().apply { update(payload) }.value
                }
                zip.putNextEntry(bin); zip.write(payload); zip.closeEntry()
                zip.putNextEntry(ZipEntry("disc.cue")); zip.write(cue); zip.closeEntry()
            }
            val archive = output.toByteArray()
            var transferred = 0L
            val device = object : BlockDevice {
                override val size = archive.size.toLong()
                override val isReadOnly = true
                override fun readAt(offset: Long, buffer: ByteArray, dstOffset: Int, length: Int): Int {
                    if (offset >= size || length == 0) return 0
                    val count = minOf(length.toLong(), size-offset).toInt()
                    archive.copyInto(buffer, dstOffset, offset.toInt(), offset.toInt()+count)
                    transferred += count
                    return count
                }
                override fun writeAt(offset: Long, buffer: ByteArray, srcOffset: Int, length: Int) = error("Read-only")
                override fun close() {}
            }
            val reader = ArchiveReader(dir)
            val open = { BlockDeviceInputStream(device) as java.io.InputStream }
            val tree = reader.buildTree(null, "disc.zip", open, device = device)
            assertEquals(setOf("disc.bin", "disc.cue"), tree.list("").map { it.name }.toSet())
            reader.openEntryStream("disc.zip", "disc.cue", open, device = device).use {
                assertArrayEquals(cue, it.readBytes())
            }
            assertTrue("Metadata/descriptor read transferred $transferred bytes of ${archive.size}", transferred < 512 * 1024)
            assertTrue("Inspection staged archive contents", dir.listFiles().orEmpty().isEmpty())
        } finally { dir.deleteRecursively() }
    }
}
