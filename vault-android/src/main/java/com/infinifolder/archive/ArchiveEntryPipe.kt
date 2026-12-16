package com.infinifolder.archive

import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Bounded extraction stream. Consumers must read EOF to verify and discard partial output on error. */
internal object ArchiveEntryPipe {
    fun open(extract: (OutputStream) -> Unit): InputStream {
        val pipe = Pipe()
        val worker = Thread({
            var failure: Throwable? = null
            try { extract(pipe.output) }
            catch (error: Throwable) { failure = error }
            finally { pipe.finish(failure) }
        }, "ArchiveEntryExtract").apply { isDaemon = true }
        worker.start()
        return object : InputStream() {
            override fun read(): Int {
                val byte = ByteArray(1)
                return if (read(byte) < 0) -1 else byte[0].toInt() and 255
            }

            override fun read(bytes: ByteArray, offset: Int, length: Int): Int =
                pipe.read(bytes, offset, length)

            override fun close() {
                pipe.close()
                worker.interrupt()
            }
        }
    }

    private class Pipe {
        private val lock = ReentrantLock()
        private val readable = lock.newCondition()
        private val writable = lock.newCondition()
        private val buffer = ByteArray(128 * 1024)
        private var head = 0
        private var size = 0
        private var closed = false
        private var finished = false
        private var failure: Throwable? = null

        val output: OutputStream = object : OutputStream() {
            override fun write(value: Int) = write(byteArrayOf(value.toByte()))

            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                bounds(bytes, offset, length)
                var written = 0
                lock.withLock {
                    while (written < length) {
                        while (size == buffer.size && !closed) await(writable)
                        if (closed) throw IOException("Archive entry stream is closed")
                        val tail = (head + size) % buffer.size
                        val count = minOf(length - written, buffer.size - size, buffer.size - tail)
                        bytes.copyInto(buffer, tail, offset + written, offset + written + count)
                        size += count
                        written += count
                        readable.signal()
                    }
                }
            }
        }

        fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            bounds(bytes, offset, length)
            if (length == 0) return 0
            return lock.withLock {
                while (size == 0 && !finished && !closed) await(readable)
                if (closed) throw IOException("Archive entry stream is closed")
                if (size == 0) {
                    failure?.let { throw IOException("Archive extraction failed: ${it.message}", it) }
                    return@withLock -1
                }
                val count = minOf(length, size, buffer.size - head)
                buffer.copyInto(bytes, offset, head, head + count)
                head = (head + count) % buffer.size
                size -= count
                writable.signal()
                count
            }
        }

        fun finish(error: Throwable?) = lock.withLock {
            failure = error
            finished = true
            readable.signalAll()
        }

        fun close() = lock.withLock {
            closed = true
            readable.signalAll()
            writable.signalAll()
        }

        private fun bounds(bytes: ByteArray, offset: Int, length: Int) {
            if (offset < 0 || length < 0 || offset > bytes.size - length) throw IndexOutOfBoundsException()
        }

        private fun await(condition: java.util.concurrent.locks.Condition) {
            try { condition.await() }
            catch (error: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException("Archive entry stream interrupted").apply { initCause(error) }
            }
        }
    }
}
