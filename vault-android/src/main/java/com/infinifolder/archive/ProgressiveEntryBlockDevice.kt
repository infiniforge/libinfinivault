package com.infinifolder.archive

import java.io.*
import java.util.concurrent.Semaphore

/** Serves sequentially compressed entries with bounded RAM and a temporary decoded-prefix spool. */
internal class ProgressiveEntryBlockDevice(
    override val size: Long,
    private val spoolDirectory: File? = null,
    private val spoolLimitBytes: Long = MAX_SPOOL_BYTES,
    private val open: () -> InputStream
): BlockDevice {
    override val isReadOnly = true
    private val blockSize=64*1024
    private val blocks=object:LinkedHashMap<Long,ByteArray>(64,0.75f,true) {
        override fun removeEldestEntry(entry:MutableMap.MutableEntry<Long,ByteArray>?)=size>64
    }
    private val passed = LinkedHashMap<Long, ByteArray>()
    private var input:InputStream?=null
    private var position=0L
    private var spooled=0L
    private var spoolFile: File?=null
    private var spool: RandomAccessFile?=null
    private var spoolDisabled=false
    private var spoolWriteDisabled=false
    private var failure:IOException?=null
    private var closed=false
    internal val cachedBytes: Long @Synchronized get() =
        blocks.values.sumOf { it.size.toLong() } + passed.size.toLong() * blockSize

    private fun readBlock(bytes: ByteArray) {
        val start=position
        var at = 0
        while (at < bytes.size) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Archive range read cancelled")
            val read = input!!.read(bytes, at, bytes.size - at)
            if (read <= 0) throw EOFException("Archive entry ended before its declared size")
            at += read
            position += read
        }
        spoolBlock(start,bytes)
    }

    /** Retain the decoded prefix on disk so later positional reads do not restart extraction. */
    private fun spoolBlock(start:Long,bytes:ByteArray) {
        val directory=spoolDirectory ?: return
        if(spoolDisabled || spoolWriteDisabled || start!=spooled || bytes.size.toLong()>spoolLimitBytes-spooled)return
        val count=bytes.size.toLong()
        if(!spoolQuota.reserve(count)) {
            spoolWriteDisabled=true
            return
        }
        try {
            directory.mkdirs()
            if(directory.usableSpace < count+256L*1024*1024) {
                spoolQuota.release(count)
                spoolWriteDisabled=true
                return
            }
            val file=spoolFile ?: File.createTempFile("infinivault-entry-", ".spool", directory).also {
                spoolFile=it
                spool=RandomAccessFile(it,"rw")
            }
            spool!!.seek(start)
            spool!!.write(bytes)
            spooled+=count
        } catch (_:Exception) {
            // Cache exhaustion must not fail a source read that can still be streamed.
            spoolQuota.release(count)
            spoolDisabled=true
            runCatching { spool?.close() }
            spool=null
            spoolFile?.delete()
            spoolFile=null
            spoolQuota.release(spooled)
            spooled=0
        }
    }

    private fun readSpooled(start:Long,bytes:ByteArray):Boolean {
        if(spoolDisabled || start<0 || start+bytes.size>spooled)return false
        val file=spoolFile ?: return false
        return try {
            val source=spool ?: RandomAccessFile(file,"r").also { spool=it }
            source.seek(start)
            source.readFully(bytes)
            true
        } catch (_:Exception) {
            false
        }
    }

    private fun skipUntil(start: Long) {
        val discard = ByteArray(blockSize)
        while (position < start) {
            val index = position / blockSize
            if (index in blocks || index in passed) {
                readBlock(discard)
                continue
            }
            val bytes = if (passed.size < PASSED_PER_ENTRY && passedBudget.tryAcquire()) {
                ByteArray(blockSize)
            } else if (passed.isNotEmpty()) {
                val oldest = passed.entries.iterator()
                oldest.next().value.also { oldest.remove() }
            } else {
                readBlock(discard)
                continue
            }
            // Publish only complete blocks. A failed or canceled read returns its permit.
            try {
                readBlock(bytes)
                passed[index] = bytes
            } catch (error: Throwable) {
                passedBudget.release()
                throw error
            }
        }
    }

    private fun block(index: Long): ByteArray {
        blocks[index]?.let { return it }
        passed.remove(index)?.let {
            passedBudget.release()
            blocks[index] = it
            return it
        }
        val start = index * blockSize
        val bytes=ByteArray(minOf(blockSize.toLong(),size-start).toInt())
        if(readSpooled(start,bytes)) {
            blocks[index]=bytes
            return bytes
        }
        if (input == null || start < position) {
            input?.close()
            input = open()
            position = 0
        }
        if (position < start) skipUntil(start)
        readBlock(bytes)
        if(position==size) {
            if(input!!.read()!=-1)throw IOException("Archive entry exceeds its declared size")
            input!!.close();input=null
        }
        blocks[index]=bytes
        return bytes
    }
    @Synchronized override fun readAt(offset:Long,buffer:ByteArray,dstOffset:Int,length:Int):Int {
        if(closed)throw IOException("Archive entry is closed")
        require(offset>=0 && dstOffset>=0 && length>=0 && dstOffset<=buffer.size-length)
        failure?.let {throw it}
        if(length==0 || offset>=size)return 0
        val count=minOf(length.toLong(),size-offset).toInt()
        try {
            var done=0
            while(done<count) {
                val at=offset+done;val data=block(at/blockSize);val inside=(at%blockSize).toInt()
                val n=minOf(count-done,data.size-inside)
                data.copyInto(buffer,dstOffset+done,inside,inside+n);done+=n
            }
            return count
        } catch(error:IOException) {failure=error;throw error}
    }
    override fun writeAt(offset:Long,buffer:ByteArray,srcOffset:Int,length:Int)=throw IOException("Archive entry is read-only")
    @Synchronized override fun close() {
        if(closed)return
        closed=true
        try { input?.close() } finally {
            input = null
            blocks.clear()
            passedBudget.release(passed.size)
            passed.clear()
            runCatching { spool?.close() }
            spool=null
            spoolFile?.delete()
            spoolFile=null
            spoolQuota.release(spooled)
            spooled=0
        }
    }

    companion object {
        private const val PASSED_PER_ENTRY = 128
        private const val MAX_SPOOL_BYTES = 512L * 1024 * 1024
        private val passedBudget = Semaphore(512) // 32 MiB across open entries
        private val spoolQuota = SpoolQuota(1024L*1024*1024)
    }
}

/** Aggregate cap for temporary decompressed prefixes across open archive entries. */
private class SpoolQuota(private val limit:Long) {
    private var reserved=0L
    @Synchronized fun reserve(bytes:Long):Boolean {
        if(bytes<0 || bytes>limit-reserved)return false
        reserved+=bytes
        return true
    }
    @Synchronized fun release(bytes:Long) { reserved=(reserved-bytes).coerceAtLeast(0) }
}
