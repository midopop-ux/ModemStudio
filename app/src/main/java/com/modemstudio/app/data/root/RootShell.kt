package com.modemstudio.app.data.root

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class CommandResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean = false
) {
    val isSuccess: Boolean get() = exitCode == 0 && !timedOut
}

/**
 * Executes privileged commands via a warm persistent `su` shell session
 * (eliminating process/SELinux fork overhead per call), while supporting
 * isolated one-shot commands and binary streaming for long tasks.
 */
object RootShell {

    private class PersistentSession(
        val process: Process,
        val writer: BufferedWriter,
        val stdoutReader: BufferedReader,
        val stderrReader: BufferedReader
    ) {
        val isAlive: Boolean get() = process.isAlive

        fun destroyQuietly() {
            runCatching {
                writer.write("\nexit\n")
                writer.flush()
            }
            runCatching { writer.close() }
            runCatching { stdoutReader.close() }
            runCatching { stderrReader.close() }
            runCatching { process.destroyForcibly() }
        }
    }

    private val shellMutex = Mutex()
    private val cmdSeq = AtomicLong(0L)
    @Volatile
    private var session: PersistentSession? = null

    suspend fun checkRoot(timeoutMs: Long = 5_000L): Boolean {
        val res = exec("id", timeoutMs)
        return res.isSuccess && res.stdout.contains("uid=0")
    }

    suspend fun exec(
        command: String,
        timeoutMs: Long = 15_000L
    ): CommandResult = withContext(Dispatchers.IO) {
        shellMutex.withLock {
            var attempt = 0
            while (attempt < 2) {
                attempt++
                val active = getOrCreateSession()
                if (active == null) {
                    return@withContext CommandResult(-1, "", "Failed to spawn su")
                }

                try {
                    return@withContext runInSession(active, command, timeoutMs)
                } catch (e: IOException) {
                    resetSession()
                    if (attempt >= 2) {
                        return@withContext CommandResult(-1, "", e.message ?: "Persistent su I/O error")
                    }
                } catch (t: Throwable) {
                    resetSession()
                    return@withContext CommandResult(-1, "", t.message ?: "Root command failed")
                }
            }
            CommandResult(-1, "", "Failed to execute root command")
        }
    }

    /**
     * Runs an independent one-shot `su -c` process outside [shellMutex] so slow
     * commands (e.g. full radio logcat scans) never block fast live polling.
     */
    suspend fun execIsolated(
        command: String,
        timeoutMs: Long = 15_000L
    ): CommandResult = withContext(Dispatchers.IO) {
        val process = try {
            ProcessBuilder("su", "-c", command).start()
        } catch (t: Throwable) {
            return@withContext CommandResult(-1, "", t.message ?: "Failed to spawn su")
        }

        val outBuf = ByteArrayOutputStream()
        val errBuf = ByteArrayOutputStream()

        val outThread = Thread {
            runCatching { process.inputStream.copyTo(outBuf) }
        }.apply { isDaemon = true; start() }

        val errThread = Thread {
            runCatching { process.errorStream.copyTo(errBuf) }
        }.apply { isDaemon = true; start() }

        val finished = try {
            process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }

        if (!finished) {
            process.destroyForcibly()
            outThread.join(500)
            errThread.join(500)
            return@withContext CommandResult(
                exitCode = -1,
                stdout = outBuf.toString(StandardCharsets.UTF_8.name()),
                stderr = errBuf.toString(StandardCharsets.UTF_8.name()) + "\nTimed out after ${timeoutMs}ms",
                timedOut = true
            )
        }

        outThread.join(1_000)
        errThread.join(1_000)
        CommandResult(
            exitCode = process.exitValue(),
            stdout = outBuf.toString(StandardCharsets.UTF_8.name()),
            stderr = errBuf.toString(StandardCharsets.UTF_8.name())
        )
    }

    /**
     * Streams binary stdout from a root command directly to [consumer] without
     * UTF-8 decoding overhead or corruption.
     */
    suspend fun <T> execBinaryStream(
        command: String,
        timeoutMs: Long = 45_000L,
        consumer: suspend (InputStream) -> T
    ): Pair<T, CommandResult> = withContext(Dispatchers.IO) {
        val process = try {
            ProcessBuilder("su", "-c", command).start()
        } catch (t: Throwable) {
            val emptyVal = ByteArrayInputStream(ByteArray(0)).use { consumer(it) }
            return@withContext emptyVal to CommandResult(
                exitCode = -1,
                stdout = "",
                stderr = t.message ?: "Failed to spawn su"
            )
        }

        val errBuf = ByteArrayOutputStream()
        val errThread = Thread {
            runCatching { process.errorStream.copyTo(errBuf) }
        }.apply { isDaemon = true; start() }

        val timedOutFlag = AtomicBoolean(false)
        val value: T = coroutineScope {
            val watchdog = launch {
                delay(timeoutMs)
                timedOutFlag.set(true)
                process.destroyForcibly()
            }
            try {
                process.inputStream.buffered(65536).use { stream ->
                    consumer(stream)
                }
            } finally {
                watchdog.cancel()
            }
        }

        val waitLimitMs = if (timedOutFlag.get()) 250L else 2_000L
        val finished = try {
            process.waitFor(waitLimitMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!finished) {
            process.destroyForcibly()
        }
        errThread.join(1_000)
        val timedOut = timedOutFlag.get() || !finished
        val cmdRes = CommandResult(
            exitCode = if (finished && !timedOut) process.exitValue() else -1,
            stdout = "",
            stderr = errBuf.toString(StandardCharsets.UTF_8.name()),
            timedOut = timedOut
        )
        value to cmdRes
    }

    fun shellQuote(arg: String): String =
        "'" + arg.replace("'", "'\"'\"'") + "'"

    private fun getOrCreateSession(): PersistentSession? {
        val cur = session
        if (cur != null && cur.isAlive) return cur
        resetSession()
        val proc = try {
            ProcessBuilder("su").start()
        } catch (_: Throwable) {
            return null
        }
        val created = PersistentSession(
            process = proc,
            writer = BufferedWriter(OutputStreamWriter(proc.outputStream, StandardCharsets.UTF_8)),
            stdoutReader = BufferedReader(InputStreamReader(proc.inputStream, StandardCharsets.UTF_8), 16384),
            stderrReader = BufferedReader(InputStreamReader(proc.errorStream, StandardCharsets.UTF_8), 4096)
        )
        session = created
        return created
    }

    private fun resetSession() {
        session?.destroyQuietly()
        session = null
    }

    private suspend fun runInSession(
        s: PersistentSession,
        command: String,
        timeoutMs: Long
    ): CommandResult = coroutineScope {
        val seq = cmdSeq.incrementAndGet()
        val token = "__MS_${seq}_${System.nanoTime()}__"
        val outMarkerPrefix = "__MS_OUT_${token}__:"
        val errMarker = "__MS_ERR_${token}__"

        val payload = buildString {
            append("(\n")
            append(command)
            append("\n)\n")
            append("__ms_rc=$?\n")
            append("printf '\\n")
            append(outMarkerPrefix)
            append("%d\\n' \"\$__ms_rc\"\n")
            append("printf '\\n")
            append(errMarker)
            append("\\n' >&2\n")
        }

        s.writer.write(payload)
        s.writer.flush()

        val result = withTimeoutOrNull(timeoutMs) {
            val outDef = async(Dispatchers.IO) {
                val sb = StringBuilder()
                var rc = -1
                var found = false
                while (true) {
                    val line = s.stdoutReader.readLine() ?: break
                    if (line.startsWith(outMarkerPrefix)) {
                        rc = line.substring(outMarkerPrefix.length).trim().toIntOrNull() ?: 0
                        found = true
                        break
                    }
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(line)
                }
                if (!found) {
                    throw IOException("Persistent shell stdout terminated unexpectedly")
                }
                // Strip the trailing blank newline before the marker printf if present
                val cleaned = if (sb.endsWith("\n")) sb.substring(0, sb.length - 1) else sb.toString()
                rc to cleaned
            }

            val errDef = async(Dispatchers.IO) {
                val sb = StringBuilder()
                var found = false
                while (true) {
                    val line = s.stderrReader.readLine() ?: break
                    if (line == errMarker) {
                        found = true
                        break
                    }
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(line)
                }
                if (!found) {
                    throw IOException("Persistent shell stderr terminated unexpectedly")
                }
                val cleaned = if (sb.endsWith("\n")) sb.substring(0, sb.length - 1) else sb.toString()
                cleaned
            }

            val (exitCode, stdout) = outDef.await()
            val stderr = errDef.await()
            CommandResult(exitCode = exitCode, stdout = stdout, stderr = stderr)
        }

        if (result == null) {
            resetSession()
            return@coroutineScope CommandResult(
                exitCode = -1,
                stdout = "",
                stderr = "Timed out after ${timeoutMs}ms",
                timedOut = true
            )
        }

        result
    }
}
