package com.openminis.app.sandbox

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedWriter
import java.io.File
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/** Explicit outcome returned by a persistent-shell command. */
internal data class PersistentShellCommandResult(
    val output: String,
    val exitCode: Int,
    val timedOut: Boolean = false,
)

/** Result of scanning one shell output chunk for a complete command marker. */
internal data class PersistentShellMarkerScan(
    val output: String,
    val carry: String,
    val exitCode: Int? = null,
)

/**
 * Scan [chunk] together with the bounded suffix retained from the preceding
 * chunk. The carry is long enough for the longest valid marker (up to ten exit
 * code digits), so a marker split across reads is neither missed nor emitted
 * as command output.
 */
internal fun scanPersistentShellMarker(
    previousTail: String,
    chunk: String,
    marker: String,
): PersistentShellMarkerScan {
    val markerPrefix = "__MINIS_DONE_${marker}_EXIT_"
    val completeMarker = Regex("${Regex.escape(markerPrefix)}(\\d{1,10})__")
    val combined = previousTail + chunk
    val match = completeMarker.find(combined)
    if (match != null) {
        return PersistentShellMarkerScan(
            output = combined.substring(0, match.range.first),
            carry = "",
            exitCode = match.groupValues[1].toIntOrNull() ?: -1,
        )
    }

    val maxMarkerPrefixLength = markerPrefix.length + 10 + 1
    val carryLength = minOf(combined.length, maxMarkerPrefixLength)
        .downTo(1)
        .firstOrNull { isPotentialPersistentMarkerPrefix(combined.takeLast(it), markerPrefix) }
        ?: 0
    return PersistentShellMarkerScan(
        output = if (carryLength == 0) combined else combined.dropLast(carryLength),
        carry = if (carryLength == 0) "" else combined.takeLast(carryLength),
    )
}

private fun isPotentialPersistentMarkerPrefix(suffix: String, markerPrefix: String): Boolean {
    if (markerPrefix.startsWith(suffix)) return true
    if (!suffix.startsWith(markerPrefix)) return false

    val tail = suffix.removePrefix(markerPrefix)
    val digits = tail.removeSuffix("_")
    return digits.length in 1..10 && digits.all { it in '0'..'9' } &&
        (tail == digits || tail == "${digits}_")
}

/**
 * A long-running PRoot shell process that persists across commands.
 * Agent commands are sent via stdin and output is captured using unique
 * end-of-command markers, similar to iOS ISHKernel.executeCommandAndWait.
 *
 * This ensures that environment variables, working directory, installed
 * packages, and running services all persist between commands within the
 * same session.
 */
class PersistentShell(
    private val context: Context,
    private val sessionId: String,
    private val sessionBindMounts: Map<String, String>,  // linuxPath -> hostPath
) {

    companion object {
        private const val TAG = "PersistentShell"

        /**
         * [T-android-shell-death-diagnosability] Death-capture windows. The
         * head must comfortably hold proot's error line(s) printed BEFORE the
         * multi-KB talloc leak dump; the tail shows how the output ended.
         */
        private const val OUTPUT_HEAD_MAX = 1024
        private const val OUTPUT_TAIL_MAX = 2048
    }

    @Volatile
    private var process: Process? = null

    @Volatile
    private var stdinWriter: BufferedWriter? = null

    private val isStarting = AtomicBoolean(false)

    /** Pending command callback — only one command at a time. */
    private val pendingCallback = AtomicReference<CommandCallback?>(null)

    val isAlive: Boolean
        get() = process?.isAlive == true

    /** [diag] Read back the mount this shell was started with (frozen at boot). */
    fun debugBindMount(linuxPath: String): String? = sessionBindMounts[linuxPath]

    internal class CommandCallback(
        val marker: String,
        val lineCallback: ((String) -> Unit)?,
        var onComplete: ((String, Int) -> Unit)? = null,
    ) {
        private val stateLock = Any()
        private val callbackDeliveryLock = Any()
        private val output = BoundedCommandOutput()
        private val liveLines = if (lineCallback != null) CompleteLineBuffer() else null
        private var markerCarry = ""
        private var active = true
        private var readerFinishing = false
        private var finalResult: PersistentShellCommandResult? = null

        data class Event(
            val lines: List<String>,
            val result: PersistentShellCommandResult?,
            val lineCallback: ((String) -> Unit)?,
            val snapshot: PersistentShellCommandResult?,
            val readerExitCode: Int? = null,
            val terminalOwner: Boolean = false,
        )

        fun scan(chunk: String): Event? = synchronized(stateLock) {
            if (!active || readerFinishing) return@synchronized null
            val result = scanPersistentShellMarker(markerCarry, chunk, marker)
            markerCarry = result.carry
            output.append(result.output)
            val lines = liveLines?.append(result.output).orEmpty().toMutableList()
            if (result.exitCode != null) {
                markerCarry = ""
                readerFinishing = true
                lines.addAll(liveLines?.finish().orEmpty())
                return@synchronized Event(
                    lines = lines,
                    result = null,
                    lineCallback = lineCallback,
                    snapshot = null,
                    readerExitCode = result.exitCode,
                )
            }
            Event(lines, null, lineCallback, null)
        }

        /** Serialize line delivery with terminal claims without invoking callbacks under stateLock. */
        fun deliverLines(lines: List<String>, callback: ((String) -> Unit)?, terminalOwner: Boolean) {
            synchronized(callbackDeliveryLock) {
                for (line in lines) {
                    if (!terminalOwner && !canDeliverLiveLines()) break
                    runCatching { callback?.invoke(line) }
                }
            }
        }

        /** Claim terminal state once; in-flight line callbacks finish before the claim. */
        fun finish(exitCode: Int, timedOut: Boolean = false, notify: Boolean = true): Event? =
            synchronized(callbackDeliveryLock) {
                synchronized(stateLock) {
                    if (!active) {
                        null
                    } else {
                        active = false
                        readerFinishing = false
                        val lines = liveLines?.finish().orEmpty()
                        output.append(markerCarry)
                        markerCarry = ""
                        val result = PersistentShellCommandResult(output.snapshot(), exitCode, timedOut)
                        finalResult = result
                        Event(lines, if (notify) result else null, lineCallback, result, terminalOwner = true)
                    }
                }
            }

        fun completeReader(exitCode: Int): PersistentShellCommandResult? =
            synchronized(callbackDeliveryLock) {
                synchronized(stateLock) {
                    if (!active || !readerFinishing) {
                        null
                    } else {
                        active = false
                        readerFinishing = false
                        PersistentShellCommandResult(output.snapshot(), exitCode).also { finalResult = it }
                    }
                }
            }

        fun canDeliverLiveLines(): Boolean = synchronized(stateLock) { active }

        fun cancel(): Boolean = synchronized(callbackDeliveryLock) {
            synchronized(stateLock) {
                if (!active) {
                    false
                } else {
                    active = false
                    readerFinishing = false
                    output.append(markerCarry)
                    markerCarry = ""
                    finalResult = PersistentShellCommandResult(output.snapshot(), 124, timedOut = true)
                    true
                }
            }
        }

        fun existingFinalResult(): PersistentShellCommandResult? = synchronized(stateLock) { finalResult }
    }

    private fun deliver(
        event: CommandCallback.Event,
        command: CommandCallback,
        callback: ((String, Int) -> Unit)?,
    ) {
        command.deliverLines(event.lines, event.lineCallback, event.terminalOwner)
        val result = event.readerExitCode?.let(command::completeReader) ?: event.result
        result?.let { callback?.invoke(it.output, it.exitCode) }
    }

    /**
     * Ensure the persistent shell process is running.
     * Idempotent — returns immediately if already alive.
     */
    suspend fun ensureStarted() {
        if (isAlive) return
        if (!isStarting.compareAndSet(false, true)) {
            // Another coroutine is already starting — wait for it
            while (isStarting.get() && !isAlive) {
                kotlinx.coroutines.delay(50)
            }
            return
        }

        try {
            withContext(Dispatchers.IO) {
                // [T-android-seccomp-selfheal / GH#186] The guest /bin/sh is
                // itself a dynamically linked binary, so on an affected kernel
                // it can die during dynamic linking before it ever reads a
                // command — the shell simply never comes up, which surfaces to
                // the user as "[Shell not running] (exit code: -1)". Give it
                // one retry with PROOT_NO_SECCOMP=1 under the same narrow
                // conditions used for one-shot commands.
                //
                // Timed around startProcess() (which sleeps 200ms before
                // returning): if the shell is already dead when it returns, it
                // died during that window, i.e. essentially instantly.
                val spawnedAt = System.currentTimeMillis()
                startProcess()
                val aliveMs = System.currentTimeMillis() - spawnedAt

                if (!useNoSeccomp && !isAlive) {
                    val exit = runCatching { process?.exitValue() }.getOrNull() ?: lastExitCode
                    if (SeccompFallbackPolicy.shouldRetryWithoutSeccomp(
                            exitCode = exit,
                            durationMs = aliveMs,
                            producedOutput = false,
                            alreadyRetried = false,
                        )
                    ) {
                        com.openminis.app.logging.AppLogger.warning(
                            TAG,
                            SeccompFallbackPolicy.retryLogLine(exit, aliveMs, "persistent shell startup"),
                        )
                        // Sticky for this shell's lifetime: every later respawn
                        // keeps the workaround instead of rediscovering it.
                        useNoSeccomp = true
                        startProcess()
                        if (isAlive) {
                            com.openminis.app.logging.AppLogger.warning(
                                TAG,
                                "[proot-retry] persistent shell came up with " +
                                    "${SeccompFallbackPolicy.NO_SECCOMP_ENV}=1 — this device " +
                                    "needs the seccomp workaround (GH#186)",
                            )
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            // [T-android-shell-spawn-outcome] Previously swallowed: the only
            // handler here was `finally { isStarting.set(false) }`, so a throw
            // out of startProcess() (ProcessBuilder.start() IOException —
            // ENOENT on the proot binary, EACCES, EAGAIN under memory
            // pressure) unwound with NOTHING written anywhere. The caller then
            // saw isAlive == false and reported the generic "[Shell not
            // running]", which is exactly the dead end the field reports keep
            // hitting. Record it and rethrow — swallowing the cause is what
            // made this class of failure undiagnosable.
            com.openminis.app.logging.AppLogger.error(
                TAG,
                "spawn threw: ${t.javaClass.simpleName}: ${t.message}",
            )
            throw t
        } finally {
            isStarting.set(false)
        }
    }

    /**
     * [T-android-seccomp-selfheal / GH#186] Once the seccomp workaround proves
     * necessary on this device, keep it for every subsequent respawn of this
     * shell. Without stickiness the shell would crash-and-retry on every
     * restart, doubling startup latency for exactly the users already hitting
     * the bug.
     */
    @Volatile
    private var useNoSeccomp = false

    private fun startProcess() {
        Log.i(TAG, "Starting persistent shell process")

        val rootfsManager = RootfsManager.getInstance(context)

        // [T-android-shell-death-diagnosability] One-line spawn context in the
        // FILE log. Field reports of "[Shell not running] (exit code: -1)" have
        // had two distinct causes already (missing proot ELF loaders after
        // bc2566b2, and at least one custom-ROM death we couldn't classify),
        // and a user log that only says "process exited" cannot tell them
        // apart. Loader presence is the first thing to rule out: without
        // PROOT_LOADER, proot bare-execve's rootfs busybox and SELinux kills
        // it on Android 10+ (see a25d93f7).
        com.openminis.app.logging.AppLogger.info(
            TAG,
            "spawn ctx: proot=${rootfsManager.prootBinary.exists()} " +
                "rootfs=${File(rootfsManager.rootfsDir, "bin/busybox").exists()} " +
                "loader64=${PRootKernel.prootLoaderPath.isNotEmpty()} " +
                "loader32=${PRootKernel.prootLoader32Path.isNotEmpty()}",
        )
        // Fresh capture per process incarnation — a respawned shell must not
        // report its predecessor's dying output as its own.
        synchronized(outputTail) {
            outputHead.setLength(0)
            outputTail.setLength(0)
            outputTotal = 0
        }
        lastExitCode = null

        val cmd = mutableListOf<String>()
        cmd.add(rootfsManager.prootBinary.absolutePath)
        cmd.add("-0")
        // T141: see PRootKernel.buildProotCommand for rationale — translates
        // hardlinks to symlinks so apk install of binutils/gcc works.
        cmd.add("--link2symlink")
        cmd.add("-r")
        cmd.add(rootfsManager.rootfsDir.absolutePath)
        cmd.add("-b"); cmd.add("/dev")
        cmd.add("-b"); cmd.add("/proc")
        cmd.add("-b"); cmd.add("/sys")
        cmd.add("-w"); cmd.add("/root")

        // Apply this session's bind mounts (session-specific, not global)
        for ((linuxPath, hostPath) in sessionBindMounts) {
            cmd.add("-b")
            cmd.add("$hostPath:$linuxPath")
        }

        val handlers = NativeOffloadServer.registeredHandlers
        if (handlers.isNotEmpty()) {
            cmd.add("--native-offload=${NativeOffloadServer.socketName}:${handlers.joinToString(",")}")
        }

        cmd.add("/bin/sh")

        val debugOffload = com.openminis.app.BuildConfig.DEBUG

        val processBuilder = ProcessBuilder(cmd)
        // Keep the captured command-output contract identical in debug and
        // release: stderr must reach the reader so the end marker is observed
        // and callers receive stderr as part of the command result.
        processBuilder.redirectErrorStream(true)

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
        env["TERM"] = "dumb"
        env["PS1"] = ""  // Suppress prompt to avoid polluting output
        // Timezone: customEnvironment["TZ"] is seeded at PRootKernel.boot(),
        // but refresh it here in case the system timezone changed between boot
        // and now.
        env["TZ"] = PRootKernel.posixTz()
        if (debugOffload) env["MINIS_NOFF_DEBUG"] = "1"
        // T340: forward the chat session id to native_offload handlers via
        // proot env. NativeOffloadServer reads this off `request.env` and
        // hands it to OffloadPermissionManager so ASK_ONCE grants/denials
        // are scoped per chat session, not globally.
        env["MINIS_CHAT_SESSION_ID"] = sessionId

        for ((key, value) in PRootKernel.customEnvironment) {
            env[key] = value
        }

        // [T-android-seccomp-selfheal / GH#186] Applied last so nothing above
        // can clobber it once this device is known to need it.
        if (useNoSeccomp) {
            env[SeccompFallbackPolicy.NO_SECCOMP_ENV] = SeccompFallbackPolicy.NO_SECCOMP_VALUE
        }

        val p = processBuilder.start()
        process = p
        stdinWriter = BufferedWriter(OutputStreamWriter(p.outputStream, StandardCharsets.UTF_8))

        // Start background reader thread
        Thread({
            readLoop(p)
        }, "PersistentShell-reader").apply {
            isDaemon = true
            start()
        }

        // Wait briefly for shell to initialize
        try {
            Thread.sleep(200)
        } catch (_: InterruptedException) {}

        // [T-android-shell-spawn-outcome] Record the OUTCOME of the spawn, not
        // just that one was attempted. "Starting persistent shell process"
        // followed by silence is the signature every field report has, and it
        // cannot distinguish "proot is running fine" from "proot exited during
        // the 200ms window" — the two cases that lead to completely different
        // investigations. Logged to the FILE log (AppLogger, not Log.i) because
        // that is what a user can actually send us; logcat is gone by then.
        val alive = isAlive
        val exit = runCatching { process?.exitValue() }.getOrNull()
        val early = synchronized(outputTail) { outputHead.toString().take(300) }
        com.openminis.app.logging.AppLogger.info(
            TAG,
            "spawn outcome: alive=$alive" +
                (if (exit != null) " exit=$exit" else "") +
                " loader=${PRootKernel.prootLoaderPath.isNotEmpty()}" +
                " noSeccomp=$useNoSeccomp" +
                (if (early.isNotEmpty()) " early=${early.replace('\n', '|')}" else ""),
        )
        Log.i(TAG, "Persistent shell started")
    }

    /**
     * [T-android-shell-death-diagnosability] Captured shell output for
     * premature-death reporting, including chunks that arrive with no pending
     * callback — which readLoop previously discarded outright. Stderr is
     * merged into stdout in every build, so proot's dying words land exactly
     * in that discarded window.
     *
     * HEAD + rolling TAIL, not tail-only. The first crDroid field log proved
     * tail-only insufficient: proot prints its one-line cause FIRST ("proot
     * error: …") and then talloc_enable_leak_report() dumps a multi-KB
     * allocation tree at exit — which evicted the cause and left us staring at
     * HandlerEntry leak rows. The head is where the answer lives; the tail
     * still shows how it ended.
     */
    private val outputHead = StringBuilder()
    private val outputTail = StringBuilder()
    private var outputTotal = 0

    private fun appendTail(text: String) {
        synchronized(outputTail) {
            outputTotal += text.length
            if (outputHead.length < OUTPUT_HEAD_MAX) {
                outputHead.append(text.take(OUTPUT_HEAD_MAX - outputHead.length))
            }
            outputTail.append(text)
            val over = outputTail.length - OUTPUT_TAIL_MAX
            if (over > 0) outputTail.delete(0, over)
        }
    }

    /**
     * Captured output (trimmed) for premature-death reporting: the head (where
     * proot's error line lives), plus the tail when output outgrew the head
     * window, with the elided middle marked.
     */
    fun deathTail(): String = synchronized(outputTail) {
        val head = outputHead.toString().trim()
        if (outputTotal <= OUTPUT_HEAD_MAX) return head // head holds everything
        // Tail buffer starts at byte (outputTotal - tail.length); the head
        // covers [0, OUTPUT_HEAD_MAX). Drop any overlap from the tail so the
        // two windows concatenate without duplication.
        val overlap = OUTPUT_HEAD_MAX - (outputTotal - outputTail.length)
        val tail = outputTail.substring(overlap.coerceIn(0, outputTail.length)).trim()
        if (tail.isEmpty()) return head
        val elided = (-overlap).coerceAtLeast(0)
        val sep = if (elided > 0) "\n…[$elided bytes elided]…\n" else "\n"
        "$head$sep$tail"
    }

    /** Exit code of the dead shell process, when known. */
    @Volatile
    var lastExitCode: Int? = null
        private set

    private fun readLoop(p: Process) {
        val decoder = StreamingUtf8Decoder()
        fun processText(text: String) {
            if (text.isEmpty()) return
            appendTail(text)

            val cb = pendingCallback.get() ?: return
            val event = cb.scan(text) ?: return
            if (event.result != null || event.readerExitCode != null) pendingCallback.compareAndSet(cb, null)
            deliver(event, cb, cb.onComplete)
        }

        try {
            val buffer = ByteArray(4096)
            val stream = p.inputStream
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                processText(decoder.decode(buffer, n))
            }
        } catch (e: Exception) {
            Log.d(TAG, "Reader loop ended: ${e.message}")
        }
        try {
            processText(decoder.finish())
        } catch (e: Exception) {
            Log.d(TAG, "UTF-8 decoder finish failed: ${e.message}")
        }

        // Process exited
        val cb = pendingCallback.get()
        if (cb != null) {
            val event = cb.finish(-1)
            pendingCallback.compareAndSet(cb, null)
            if (event != null) deliver(event, cb, cb.onComplete)
        }

        // [T-android-shell-death-diagnosability] Name the cause in the FILE
        // log. exitValue distinguishes death classes (signal deaths are
        // 128+n: 132=SIGILL, 139=SIGSEGV, 159=SIGSYS/seccomp), and the tail
        // carries proot's own error line in release builds. Without these,
        // a field log reads "started → exited" 25ms apart and is
        // unactionable — precisely the shape of the crDroid report.
        val exit = runCatching { p.waitFor() }.getOrNull()
        lastExitCode = exit
        val tail = deathTail()
        val safeTail = com.openminis.app.data.EnvVarRedactor.redactContentIfEnabled(tail).first
        com.openminis.app.logging.AppLogger.error(
            TAG,
            "shell process exited code=$exit" +
                (if (tail.isNotEmpty()) " captureChars=${tail.length} capture=${safeTail.take(1200)}" else " capture=(no output)"),
        )

        if (process === p) process = null
        if (process == null) stdinWriter = null
        Log.i(TAG, "Persistent shell process exited")
    }

    /**
     * Execute a command in the persistent shell and wait for completion.
     *
     * Wraps the command with a unique marker to detect output boundaries:
     *   {command}; echo "__MINIS_DONE_{marker}_EXIT_$?__"
     *
     * @return Captured output, exit code, and explicit timeout state.
     */
    internal suspend fun executeCommand(
        command: String,
        timeout: Long = 600_000L,
        lineCallback: ((String) -> Unit)? = null,
    ): PersistentShellCommandResult {
        ensureStarted()

        val writer = stdinWriter
        if (writer == null || !isAlive) {
            // [T-android-shell-death-diagnosability] Surface WHY the shell is
            // down, not just that it is. The exit code and proot's own last
            // words (captured by outputTail; stderr is merged into stdout in
            // every build) turn "[Shell not running]" from a dead end into a
            // self-describing report — both for the agent reading the tool
            // result and for the screenshot a user sends us.
            val exit = lastExitCode
            val tail = deathTail()
            val detail = buildString {
                append("[Shell not running]")
                if (exit != null) append(" proot exit=$exit")
                if (tail.isNotEmpty()) append("\n${tail.take(300)}")
            }
            return PersistentShellCommandResult(detail, -1)
        }

        val marker = UUID.randomUUID().toString().take(8)
        val wrappedCommand = "$command\necho \"__MINIS_DONE_${marker}_EXIT_\$?__\"\n"

        return withContext(Dispatchers.IO) {
            val cb = CommandCallback(
                marker = marker,
                lineCallback = lineCallback,
            )
            val result = withTimeoutOrNull(timeout) {
                suspendCancellableCoroutine { cont ->
                    cb.onComplete = { output, exitCode ->
                        if (cont.isActive) cont.resume(PersistentShellCommandResult(output, exitCode))
                    }
                    if (!pendingCallback.compareAndSet(null, cb)) {
                        if (cont.isActive) cont.resume(PersistentShellCommandResult("[Shell command already pending]", -1))
                        return@suspendCancellableCoroutine
                    }
                    cont.invokeOnCancellation {
                        val ownedCancellation = cb.cancel()
                        pendingCallback.compareAndSet(cb, null)
                        if (ownedCancellation) stop()
                    }

                    try {
                        writer.write(wrappedCommand)
                        writer.flush()
                    } catch (e: Exception) {
                        val event = cb.finish(-1)
                        pendingCallback.compareAndSet(cb, null)
                        if (event != null) deliver(event, cb, cb.onComplete)
                    }
                }
            }

            if (result == null) {
                // The command may still be running and could consume output
                // belonging to a later command. Kill this shell; its owner
                // removes it from the session registry before returning 124.
                val timeoutEvent = cb.finish(124, timedOut = true, notify = false)
                pendingCallback.compareAndSet(cb, null)
                val alreadyCompleted = cb.existingFinalResult()
                if (alreadyCompleted != null && !alreadyCompleted.timedOut) return@withContext alreadyCompleted
                val partialOutput = timeoutEvent?.snapshot?.output ?: alreadyCompleted?.output.orEmpty()
                val timedOutProcess = process
                stop()
                if (timedOutProcess != null) {
                    runCatching { timedOutProcess.waitFor() }
                }
                PersistentShellCommandResult(partialOutput, 124, timedOut = true)
            } else {
                result
            }
        }
    }

    /**
     * Apply environment variables to the running shell.
     *
     * The shell is long-lived and reused across commands, so a stale `export`
     * from a previous turn lingers until something overwrites it. Caller can
     * supply [previousKeys] — the set of variable names injected on the prior
     * call — so any name absent from the new [envVars] is `unset` first. That
     * gives whole-snapshot semantics matching the per-command isolation iOS
     * gets for free with one `/bin/sh` process per command.
     *
     * Empty default for [previousKeys] preserves the original behaviour for
     * system broadcasts (TZ, proxy) that are only meant to overlay specific
     * keys, never wipe the user's env-var snapshot.
     */
    suspend fun applyEnvironment(
        envVars: Map<String, String>,
        previousKeys: Set<String> = emptySet(),
    ) {
        if (!isAlive) return
        val writer = stdinWriter ?: return
        withContext(Dispatchers.IO) {
            try {
                for (key in previousKeys - envVars.keys) {
                    writer.write("unset $key\n")
                }
                for ((key, value) in envVars) {
                    // Escape single quotes in values
                    val escaped = value.replace("'", "'\\''")
                    writer.write("export $key='$escaped'\n")
                }
                writer.flush()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to apply env vars: ${e.message}")
            }
        }
    }

    /**
     * Stop the persistent shell.
     */
    fun stop() {
        try { stdinWriter?.close() } catch (_: Exception) {}
        stdinWriter = null
        process?.destroyForcibly()
        process = null
        pendingCallback.getAndSet(null)?.let { callback ->
            val event = callback.finish(-1)
            if (event != null) deliver(event, callback, callback.onComplete)
        }
        Log.i(TAG, "Persistent shell stopped")
    }
}
