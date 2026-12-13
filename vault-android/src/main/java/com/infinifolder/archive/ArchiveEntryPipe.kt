package com.infinifolder.archive

import java.io.*
import java.util.concurrent.atomic.AtomicReference

/** Bounded extraction stream. Consumers must read EOF to verify and discard partial output on error. */
internal object ArchiveEntryPipe {
    fun open(extract: (OutputStream) -> Unit): InputStream {
        val input = PipedInputStream(128 * 1024)
        val output = PipedOutputStream(input)
        val failure = AtomicReference<Throwable?>()
        val worker = Thread({
            try { extract(output) }
            catch (error: Throwable) { failure.set(error) }
            finally { runCatching { output.close() } }
        }, "ArchiveEntryExtract").apply { isDaemon = true }
        val stream = object : FilterInputStream(input) {
            private var closed = false
            private fun checked(count: Int): Int {
                if (count < 0) failure.get()?.let { throw IOException("Archive extraction failed: ${it.message}", it) }
                return count
            }
            override fun read(): Int = checked(input.read())
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int = checked(input.read(bytes, offset, length))
            override fun close() {
                if (!closed) {
                    closed = true
                    worker.interrupt()
                    try { input.close() } finally { output.close() }
                }
            }
        }
        worker.start()
        return stream
    }
}
