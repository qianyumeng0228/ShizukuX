package af.shizuku.manager.tools

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import timber.log.Timber
import java.io.BufferedReader
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * A small, shared shell runner for the in-app toolbox.
 *
 * Every command runs through [Shizuku.newProcess], so it executes as the uid of the running
 * ShizukuX server (shell UID 2000 in ADB mode, UID 0 in root mode). The toolbox never falls back
 * to [Runtime.exec]: that would silently run as the app uid and produce misleading "permission
 * denied" results.
 *
 * Both output pipes are drained concurrently while the process runs. Waiting is bounded by
 * [ShizukuRemoteProcess.waitForTimeout], not by a coroutine timeout around a blocking wait, so a
 * stuck command cannot pin a toolbox screen forever.
 */
data class ShellResult(
    val command: String,
    val stdout: String,
    val stderr: String,
    val exitCode: Int,
    val timedOut: Boolean = false,
    val inputError: String? = null
) {
    val ok: Boolean get() = !timedOut && exitCode == 0 && inputError == null

    /** Best single-line error text for a failed command. */
    val errorText: String
        get() = when {
            timedOut -> "timed out"
            inputError != null -> inputError
            stderr.isNotBlank() -> stderr.trim()
            stdout.isNotBlank() -> stdout.trim()
            else -> "exit $exitCode"
        }

    /** Output shown in the command result cards. */
    val combinedOutput: String
        get() = buildString {
            if (stdout.isNotBlank()) append(stdout.trimEnd())
            if (stderr.isNotBlank()) {
                if (isNotEmpty()) append('\n')
                append(stderr.trimEnd())
            }
        }
}

object PrivilegedShell {

    const val DEFAULT_TIMEOUT_MS: Long = 20_000L

    suspend fun run(
        argv: List<String>,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        maxOutputChars: Int = Int.MAX_VALUE
    ): ShellResult = withContext(Dispatchers.IO) {
        val label = argv.joinToString(" ")
        if (argv.isEmpty()) {
            return@withContext ShellResult(label, "", "empty command", -1)
        }
        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!binderAlive) {
            return@withContext ShellResult(label, "", "Shizuku service is not running", -1)
        }

        try {
            val process = Shizuku.newProcess(argv.toTypedArray(), null, null)
            coroutineScope {
                val out = async(Dispatchers.IO) {
                    runCatching {
                        process.inputStream.bufferedReader().use {
                            readCapped(it, maxOutputChars)
                        }
                    }.getOrDefault("")
                }
                val err = async(Dispatchers.IO) {
                    runCatching {
                        process.errorStream.bufferedReader().use {
                            readCapped(it, maxOutputChars)
                        }
                    }.getOrDefault("")
                }

                val finished = process.waitForTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                if (!finished) {
                    runCatching { process.destroy() }
                    runCatching { process.inputStream.close() }
                    runCatching { process.errorStream.close() }
                    out.cancel()
                    err.cancel()
                    ShellResult(
                        command = label,
                        stdout = "",
                        stderr = "timed out after ${timeoutMs}ms",
                        exitCode = -1,
                        timedOut = true
                    )
                } else {
                    val code = runCatching { process.exitValue() }.getOrDefault(-1)
                    ShellResult(
                        command = label,
                        stdout = out.await(),
                        stderr = err.await(),
                        exitCode = code
                    )
                }
            }
        } catch (e: Throwable) {
            Timber.tag("PrivilegedShell").w(e, "command failed: %s", label)
            ShellResult(label, "", e.message ?: e.javaClass.simpleName, -1)
        }
    }

    /**
     * Same as [run], but streams [openInput] into the remote process' stdin.
     *
     * This is the only safe way to move a file into a directory the app cannot write itself
     * (for example the shell-owned Axeron plugin directory): the bytes cross the binder pipe and
     * the remote `cat` writes them with the service's uid. The stream is opened only after the
     * process exists, so a missing content provider fails the command instead of leaking a file
     * descriptor.
     */
    suspend fun runWithInput(
        argv: List<String>,
        openInput: () -> InputStream,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): ShellResult = withContext(Dispatchers.IO) {
        val label = argv.joinToString(" ")
        if (argv.isEmpty()) {
            return@withContext ShellResult(label, "", "empty command", -1)
        }
        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!binderAlive) {
            return@withContext ShellResult(label, "", "Shizuku service is not running", -1)
        }

        try {
            val process = Shizuku.newProcess(argv.toTypedArray(), null, null)
            coroutineScope {
                val out = async(Dispatchers.IO) {
                    runCatching {
                        process.inputStream.bufferedReader().use { it.readText() }
                    }.getOrDefault("")
                }
                val err = async(Dispatchers.IO) {
                    runCatching {
                        process.errorStream.bufferedReader().use { it.readText() }
                    }.getOrDefault("")
                }
                val stdinError = async(Dispatchers.IO) {
                    runCatching {
                        openInput().use { source ->
                            process.outputStream.use { sink ->
                                source.copyTo(sink, DEFAULT_BUFFER_SIZE)
                            }
                        }
                    }.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
                }

                val finished = process.waitForTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                if (!finished) {
                    runCatching { process.destroy() }
                    runCatching { process.inputStream.close() }
                    runCatching { process.errorStream.close() }
                    runCatching { process.outputStream.close() }
                    out.cancel()
                    err.cancel()
                    stdinError.cancel()
                    ShellResult(
                        command = label,
                        stdout = "",
                        stderr = "timed out after ${timeoutMs}ms",
                        exitCode = -1,
                        timedOut = true
                    )
                } else {
                    val code = runCatching { process.exitValue() }.getOrDefault(-1)
                    ShellResult(
                        command = label,
                        stdout = out.await(),
                        stderr = err.await(),
                        exitCode = code,
                        inputError = stdinError.await()
                    )
                }
            }
        } catch (e: Throwable) {
            Timber.tag("PrivilegedShell").w(e, "command failed: %s", label)
            ShellResult(label, "", e.message ?: e.javaClass.simpleName, -1)
        }
    }

    /**
     * Drains the whole pipe so the child never blocks on a full buffer, but only keeps the first
     * [limit] characters. A script that prints without end is untrusted input here; reading it
     * with plain readText() would grow the app heap until the process dies.
     */
    private fun readCapped(reader: BufferedReader, limit: Int): String {
        if (limit <= 0) {
            while (reader.read() != -1) {
                // discard
            }
            return ""
        }
        val builder = StringBuilder(minOf(limit, 8192))
        val buffer = CharArray(8192)
        var kept = 0
        var truncated = false
        while (true) {
            val count = reader.read(buffer)
            if (count == -1) break
            if (count == 0) continue
            if (kept < limit) {
                val take = minOf(count, limit - kept)
                builder.append(buffer, 0, take)
                kept += take
                if (take < count) truncated = true
            } else {
                truncated = true
            }
        }
        if (truncated) builder.append("\n[output truncated]")
        return builder.toString()
    }
}

suspend fun shell(vararg argv: String): ShellResult = PrivilegedShell.run(argv.toList())
