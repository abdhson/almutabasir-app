package com.openminis.app.sandbox

import android.content.Context
import android.util.Log
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Executes shell commands inside the PRoot sandbox via ProcessBuilder.
 * Corresponds to iOS ISHShellExecutor.
 */
object ShellExecutor {

    private const val TAG = "ShellExecutor"
    private const val DEFAULT_TIMEOUT_MS = 600_000L // 10 minutes

    data class ShellResult(
        val output: String,
        val exitCode: Int,
        val durationMs: Long
    )

    /**
     * Compatibility view for legacy callers: non-null only while exactly one
     * command is running. Concurrent commands deliberately have no global owner.
     */
    @Volatile
    var currentProcess: Process? = null
        private set

    private val processLock = Any()
    private val activeProcesses: MutableSet<Process> =
        Collections.newSetFromMap(ConcurrentHashMap<Process, Boolean>())

    private fun registerProcess(process: Process) = synchronized(processLock) {
        activeProcesses.add(process)
        currentProcess = activeProcesses.singleOrNull()
    }

    private fun unregisterProcess(process: Process) = synchronized(processLock) {
        activeProcesses.remove(process)
        currentProcess = activeProcesses.singleOrNull()
    }

    private fun destroyOwnedProcess(process: Process) {
        runCatching {
            process.destroyForcibly()
            process.waitFor()
        }
    }

    /**
     * Execute a command inside the PRoot sandbox.
     *
     * @param context Android context for resolving PROOT_TMP_DIR
     * @param command Shell command string to execute
     * @param timeout Timeout in milliseconds (default 10 minutes)
     * @param environment Additional environment variables
     * @param lineCallback Called for each line of output (on IO dispatcher)
     * @return ShellResult with combined stdout+stderr, exit code, and duration
     */
    suspend fun execute(
        context: Context,
        command: String,
        timeout: Long = DEFAULT_TIMEOUT_MS,
        environment: Map<String, String> = emptyMap(),
        lineCallback: ((String) -> Unit)? = null
    ): ShellResult = withContext(Dispatchers.IO) {
        check(PRootKernel.isBooted) { "PRootKernel must be booted before executing commands" }

        val first = runOnce(context, command, timeout, environment, lineCallback, noSeccomp = false)

        // [T-android-seccomp-selfheal / GH#186] If the child died on an early
        // fatal signal with no output at all, the host kernel's seccomp fast
        // path is the prime suspect — retry once without it. Gated hard so a
        // normal failing command is never re-run; see SeccompFallbackPolicy.
        if (!SeccompFallbackPolicy.shouldRetryWithoutSeccomp(
                exitCode = first.exitCode,
                durationMs = first.durationMs,
                producedOutput = first.output.isNotEmpty(),
                alreadyRetried = false,
            )
        ) {
            return@withContext first
        }

        com.openminis.app.logging.AppLogger.warning(
            TAG,
            SeccompFallbackPolicy.retryLogLine(first.exitCode, first.durationMs, "shell command"),
        )
        // The retry deliberately reuses the caller's lineCallback: the first
        // attempt produced no output (that is a precondition of retrying), so
        // there is nothing to duplicate.
        val retried = runOnce(context, command, timeout, environment, lineCallback, noSeccomp = true)
        if (retried.exitCode == 0) {
            com.openminis.app.logging.AppLogger.warning(
                TAG,
                "[proot-retry] succeeded with ${SeccompFallbackPolicy.NO_SECCOMP_ENV}=1 — " +
                    "this device needs the seccomp workaround (GH#186)",
            )
        }
        // Whatever the retry returned is what the caller sees: if it failed
        // too, the error surfaces normally rather than being swallowed.
        retried
    }

    /**
     * One proot invocation. Split out of [execute] so the GH#186 seccomp
     * fallback can re-run the identical command instead of duplicating the
     * spawn/plumbing logic.
     */
    private suspend fun runOnce(
        context: Context,
        command: String,
        timeout: Long,
        environment: Map<String, String>,
        lineCallback: ((String) -> Unit)?,
        noSeccomp: Boolean,
    ): ShellResult = withContext(Dispatchers.IO) {
        val prootCommand = PRootKernel.buildProotCommand(command)

        // [Wave 3] Never log the command text: it routinely carries API keys,
        // tokens and passwords pasted from a chat or a provider page, and
        // logcat is readable by any bug-report capture. Length + digest +
        // program + a sensitive-flag is enough to diagnose and correlate.
        Log.d(TAG, "Executing: ${CommandRedaction.summary(command)}")

        val startTime = System.currentTimeMillis()

        val processBuilder = ProcessBuilder(prootCommand)
        processBuilder.redirectErrorStream(true)

        // Set required environment for PRoot
        val env = processBuilder.environment()
        env["PROOT_TMP_DIR"] = PRootKernel.getProotTmpDir(context).absolutePath
        if (PRootKernel.nativeLibDir.isNotEmpty()) {
            env["LD_LIBRARY_PATH"] = PRootKernel.nativeLibDir
        }
        if (PRootKernel.prootLoaderPath.isNotEmpty()) {
            env["PROOT_LOADER"] = PRootKernel.prootLoaderPath
        }
        if (PRootKernel.prootLoader32Path.isNotEmpty()) {
            env["PROOT_LOADER_32"] = PRootKernel.prootLoader32Path
        }

        // Apply custom environment from PRootKernel
        for ((key, value) in PRootKernel.customEnvironment) {
            env[key] = value
        }

        // Apply per-call environment overrides
        for ((key, value) in environment) {
            env[key] = value
        }

        // [T-android-seccomp-selfheal / GH#186] Applied last so nothing above
        // can clobber it on the retry attempt.
        if (noSeccomp) {
            env[SeccompFallbackPolicy.NO_SECCOMP_ENV] = SeccompFallbackPolicy.NO_SECCOMP_VALUE
        }

        runProcess(processBuilder, command, timeout, lineCallback, startTime)
    }

    /** Process execution seam shared by production and deterministic host-JVM tests. */
    internal suspend fun runProcess(
        processBuilder: ProcessBuilder,
        command: String,
        timeout: Long,
        lineCallback: ((String) -> Unit)? = null,
        startTime: Long = System.currentTimeMillis(),
        onProcessStarted: ((Process) -> Unit)? = null,
    ): ShellResult = withContext(Dispatchers.IO) {
        val output = StringBuilder()
        var exitCode = -1
        var process: Process? = null
        try {
            val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout.coerceAtLeast(0L))
            val started = processBuilder.start()
            process = started
            registerProcess(started)
            onProcessStarted?.invoke(started)
            val outputReader = async(Dispatchers.IO) {
                // Drain stdout independently so a blocked read cannot prevent timeout handling.
                InputStreamReader(started.inputStream, StandardCharsets.UTF_8).use { reader ->
                    val buf = CharArray(4096)
                    val lastLineForCallback = StringBuilder()
                    var n: Int
                    while (reader.read(buf).also { n = it } != -1) {
                        output.append(buf, 0, n)
                        if (lineCallback != null) {
                            for (i in 0 until n) {
                                val c = buf[i]
                                if (c == '\n') {
                                    lineCallback.invoke(lastLineForCallback.toString())
                                    lastLineForCallback.clear()
                                } else if (c != '\r') {
                                    lastLineForCallback.append(c)
                                }
                            }
                        }
                    }
                    if (lineCallback != null && lastLineForCallback.isNotEmpty()) {
                        lineCallback.invoke(lastLineForCallback.toString())
                    }
                }
            }
            val cancelProcessWatcher = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    runCatching { started.destroyForcibly() }
                    runCatching { started.inputStream.close() }
                }
            }
            try {
                val remainingNanos = (deadlineNanos - System.nanoTime()).coerceAtLeast(0L)
                val processExited = started.waitFor(remainingNanos, TimeUnit.NANOSECONDS)
                currentCoroutineContext().ensureActive()

                val outputDrained = if (processExited) {
                    val remainingMillis = TimeUnit.NANOSECONDS.toMillis(
                        (deadlineNanos - System.nanoTime()).coerceAtLeast(0L),
                    )
                    if (outputReader.isCompleted) {
                        true
                    } else if (remainingMillis > 0L) {
                        withTimeoutOrNull(remainingMillis) {
                            outputReader.await()
                            true
                        } ?: false
                    } else {
                        false
                    }
                } else {
                    false
                }

                if (!processExited || !outputDrained) {
                    destroyOwnedProcess(started)
                    runCatching { started.inputStream.close() }
                    outputReader.cancelAndJoin()
                    Log.w(
                        TAG,
                        "Command timed out after ${timeout}ms: ${CommandRedaction.summary(command)}",
                    )
                    output.appendLine("\n[Command timed out after ${timeout / 1000}s]")
                    exitCode = 124
                } else {
                    outputReader.await()
                    exitCode = started.exitValue()
                }
            } finally {
                cancelProcessWatcher.cancel()
            }
        } catch (e: CancellationException) {
            process?.let(::destroyOwnedProcess)
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Command failed: ${CommandRedaction.summary(command)}", e)
            process?.let(::destroyOwnedProcess)
            output.appendLine("\n[Error: ${e.message}]")
            exitCode = -1
        } finally {
            process?.let(::unregisterProcess)
        }

        val durationMs = System.currentTimeMillis() - startTime
        Log.d(TAG, "Command completed in ${durationMs}ms with exit code $exitCode")
        ShellResult(output.toString().trimEnd(), exitCode, durationMs)
    }

    /**
     * Forcibly destroy the currently running process.
     */
    fun destroyCurrent() {
        // The legacy no-handle API is safe only when ownership is unambiguous.
        // Never let one concurrent command's cleanup kill another command.
        val process = synchronized(processLock) { activeProcesses.singleOrNull() }
        if (process != null) {
            Log.i(TAG, "Destroying the sole active process")
            process.destroyForcibly()
        }
    }
}
