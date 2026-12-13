package com.infinifolder.archive

import org.junit.Assert.*
import org.junit.Test
import java.io.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ArchiveEntryStreamingTest {
    @Test fun extractionIsBoundedAndLateVerificationFailureSurfacesAtEof() {
        val stream=ArchiveEntryPipe.open {out -> out.write(byteArrayOf(1,2,3));throw IOException("CRC mismatch")}
        stream.use {
            val prefix=ByteArray(3);var at=0
            while(at<3) {val n=it.read(prefix,at,3-at);assertTrue(n>0);at+=n}
            assertArrayEquals(byteArrayOf(1,2,3),prefix)
            try {it.read();fail("Verification failure became successful EOF")}catch(expected:IOException){assertTrue(expected.message!!.contains("CRC mismatch"))}
        }
    }
    @Test fun closeCancelsAnExtractionBlockedByBackpressure() {
        val stopped=CountDownLatch(1)
        val stream=ArchiveEntryPipe.open {out ->try {val block=ByteArray(65536);while(true)out.write(block)}finally {stopped.countDown()}}
        assertEquals(0,stream.read());stream.close()
        assertTrue("Extractor did not stop",stopped.await(3,TimeUnit.SECONDS))
    }
    @Test fun positionalCompressedEntryCachesRequestedBlocksWithinABoundAndReplaysEvictedRanges() {
        var transferred=0;var opened=0
        val device=ProgressiveEntryBlockDevice(16L*1024*1024) {
            opened++
            object:InputStream() {
                var position=0
                override fun read():Int=if(position>=16*1024*1024)-1 else {transferred++;position++ and 255}
                override fun read(bytes:ByteArray,offset:Int,length:Int):Int {
                    if(position>=16*1024*1024)return -1
                    val n=minOf(length,16*1024*1024-position)
                    for(i in 0 until n)bytes[offset+i]=(position++ and 255).toByte()
                    transferred+=n;return n
                }
            }
        }
        assertEquals(0,opened)
        device.use {
            val bytes=ByteArray(32)
            assertEquals(32,it.readAt(4096,bytes));assertEquals(65536,transferred)
            assertArrayEquals(ByteArray(32){n->n.toByte()},bytes)
            it.readAt(0,bytes);assertEquals(65536,transferred)
            for(index in 1..80)it.readAt(index*65536L,bytes)
            assertTrue(it.cachedBytes<=4*1024*1024)
            it.readAt(0,bytes)
            assertEquals(2,opened)
            assertArrayEquals(ByteArray(32){n->n.toByte()},bytes)
        }
        assertEquals(0L,device.cachedBytes)
    }
}
