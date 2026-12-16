package org.infiniforge.vault.disc

import android.content.Context
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/** Host supplies private prepared input files. User storage is resolved outside this codec. */
object ChdEncoder {
    fun create(context: Context, cue: File, output: File,
        progress: (String) -> Unit = {}, cancelled: () -> Boolean = { false }) {
        val executable = File(context.applicationInfo.nativeLibraryDir, "libinfinichd.so")
        createWithExecutable(executable, cue, output, progress, cancelled)
    }

    internal fun createWithExecutable(executable: File, cue: File, output: File,
        progress: (String) -> Unit = {}, cancelled: () -> Boolean = { false }) {
        require(cue.isFile && !output.exists())
        try {
            run(executable, listOf("createcd", "-i", cue.absolutePath, "-o", output.absolutePath,
                "-c", "cdfl", "-np", "1"), progress, cancelled)
            run(executable, listOf("verify", "-i", output.absolutePath), progress, cancelled)
        } catch (error: Throwable) {
            output.delete()
            throw error
        }
    }

    private fun run(executable: File, arguments: List<String>,
        progress: (String) -> Unit, cancelled: () -> Boolean) {
        val builder = ProcessBuilder(listOf(executable.absolutePath) + arguments).redirectErrorStream(true)
        builder.environment()["LD_LIBRARY_PATH"] = executable.parentFile!!.absolutePath
        val process = builder.start()
        val messages = ArrayBlockingQueue<String>(64)
        val reader = Thread({
            try {
                process.inputStream.bufferedReader().use { input ->
                    while (true) {
                        val line = input.readLine() ?: break
                        messages.offer(line.take(1000))
                    }
                }
            } catch (_: IOException) { }
        }, "CHD encoder progress").apply { isDaemon = true; start() }
        var last = ""
        try {
            while (process.isAlive || reader.isAlive || messages.isNotEmpty()) {
                if (cancelled() || Thread.currentThread().isInterrupted)
                    throw InterruptedIOException("CHD conversion cancelled")
                messages.poll(100, TimeUnit.MILLISECONDS)?.let {
                    last = it
                    progress(it)
                }
            }
            if (process.waitFor() != 0) throw IOException("CHD conversion failed. $last")
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("CHD conversion cancelled").apply { initCause(error) }
        } finally {
            if (process.isAlive) process.destroyForcibly()
            process.inputStream.close()
            reader.interrupt()
        }
    }
}
