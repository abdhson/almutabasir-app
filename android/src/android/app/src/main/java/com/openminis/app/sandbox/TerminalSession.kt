package com.openminis.app.sandbox

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Interactive PTY shell session — mirrors iOS ISHKernel + TerminalSession.
 *
 * Uses [PtyBridge.forkExec] to spawn `proot /bin/sh -l -i` attached to a real
 * PTY (via bionic forkpty). The shell sees `isatty(0)==true`, emits its PS1
 * prompt, honours termios echo/canonical/ISIG modes, and responds to signals,
 * arrow keys, Tab completion, and interactive programs (vi, top, gh auth login)
 * identically to iSH on iOS.
 *
 * Output is delivered as raw bytes through [outputBytes]; a TerminalEmulator
 * should consume these and parse ANSI sequences.
 */
class TerminalSession(private val context: Context) {

    companion object {
        private const val TAG = "TerminalSession"
        private const val READ_BUFFER_SIZE = 8192
        /** Max bytes per PTY write; larger pastes are chunked so nothing is dropped. */
        private const val CHUNK_SIZE = 2048
        const val DEFAULT_COLS = 80
        const val DEFAULT_ROWS = 24

        /**
         * Weak-reference registry of live sessions so the Application can push
         * environment updates (e.g. ACTION_TIMEZONE_CHANGED) into already-running
         * interactive shells. Stale weak refs are cleaned on each iteration.
         */
        private val liveSessions = CopyOnWriteArrayList<WeakReference<TerminalSession>>()

        /** Broadcast `export TZ=<value>` to every live interactive shell. */
        fun broadcastTimezone(tz: String) {
            val dead = mutableListOf<WeakReference<TerminalSession>>()
            for (ref in liveSessions) {
                val s = ref.get()
                if (s == null) { dead.add(ref); continue }
                if (s.isRunning) s.applyTimezone(tz)
            }
            liveSessions.removeAll(dead)
        }

        /**
         * Broadcast the HTTP-proxy env block to every live interactive shell.
         * Sends `export KEY=value` for each pair — empty values clear a
         * previously-set proxy in one round trip.
         */
        fun broadcastProxy(env: Map<String, String>) {
            val dead = mutableListOf<WeakReference<TerminalSession>>()
            for (ref in liveSessions) {
                val s = ref.get()
                if (s == null) { dead.add(ref); continue }
                if (s.isRunning) s.applyEnvMap(env)
            }
            liveSessions.removeAll(dead)
        }
    }

    enum class State { IDLE, BOOTING, RUNNING, STOPPED }

    private val lifecycle = TerminalLifecycleGate()
    private val lifecycleLock = lifecycle.lock
    val state: StateFlow<State> = lifecycle.state

    /** Raw PTY output bytes (not sanitized — feed directly into TerminalEmulator). */
    private val _outputBytes = MutableSharedFlow<ByteArray>(
        extraBufferCapacity = 64,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
    )
    val outputBytes: SharedFlow<ByteArray> = _outputBytes.asSharedFlow()

    /** Counter bumped on every reset() / clearOutput() — lets UI wipe emulator state. */
    private val _clearVersion = MutableStateFlow(0)
    val clearVersion: StateFlow<Int> = _clearVersion.asStateFlow()

    private var masterFd: Int = -1
    private var childPid: Int = 0
    private var readerJob: Job? = null

    /**
     * [T-android-seccomp-selfheal / GH#186] Set once the interactive shell has
     * been restarted with PROOT_NO_SECCOMP=1; also the one-shot guard that
     * stops a crash-restart loop if the retry dies the same way.
     */
    @Volatile
    private var useNoSeccomp = false

    /**
     * Whether this PTY ever emitted output. A terminal that printed something
     * has begun a real session, so a later crash is the guest program's, not
     * the loader's — and restarting would wipe visible scrollback.
     */
    @Volatile
    private var sawOutput = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var cols: Int = DEFAULT_COLS
    @Volatile private var rows: Int = DEFAULT_ROWS

    val isRunning: Boolean get() = state.value == State.RUNNING

    /**
     * Start the PTY-backed shell. Call [setWindowSize] first if you know the
     * target geometry — otherwise boots at 80×24 and expects a resize callback.
     */
    fun start(sessionId: String? = null, initialCols: Int = DEFAULT_COLS, initialRows: Int = DEFAULT_ROWS) {
        val token = lifecycle.claimStart() ?: return
        synchronized(lifecycleLock) {
            cols = initialCols
            rows = initialRows
            // Fresh per PTY incarnation, so a retry is judged on its own output
            // rather than inheriting the dead attempt's.
            sawOutput = false
        }
        launchStart(token, sessionId, initialCols, initialRows)
    }

    private fun launchStart(token: Long, sessionId: String?, startCols: Int, startRows: Int) {
        scope.launch {
            var spawnedFd = -1
            var spawnedPid = 0
            var published = false
            try {
                if (!lifecycle.matches(token, State.BOOTING)) return@launch
                PRootKernel.boot(context)

                if (sessionId != null) {
                    ExecutionCoordinator.envVarRepository?.allAsDict()?.let { envVars ->
                        PRootKernel.customEnvironment.putAll(envVars)
                    }
                }

                val cmdList = buildInteractiveCommand()
                val cmd = cmdList.first()
                val argv = cmdList.toTypedArray()

                // Environment in KEY=VALUE form
                val envMap = LinkedHashMap<String, String>()
                envMap["PROOT_TMP_DIR"] = PRootKernel.getProotTmpDir(context).absolutePath
                if (PRootKernel.nativeLibDir.isNotEmpty())
                    envMap["LD_LIBRARY_PATH"] = PRootKernel.nativeLibDir
                if (PRootKernel.prootLoaderPath.isNotEmpty())
                    envMap["PROOT_LOADER"] = PRootKernel.prootLoaderPath
                if (PRootKernel.prootLoader32Path.isNotEmpty())
                    envMap["PROOT_LOADER_32"] = PRootKernel.prootLoader32Path
                envMap["TERM"] = "xterm-256color"
                envMap["LANG"] = "C.UTF-8"
                envMap["LC_ALL"] = "C.UTF-8"
                // Timezone: PRootKernel.boot() already seeded customEnvironment["TZ"],
                // but set a fresh value here too in case the kernel was booted earlier
                // and the system timezone changed since.
                envMap["TZ"] = PRootKernel.posixTz()
                for ((k, v) in PRootKernel.customEnvironment) envMap[k] = v
                ExecutionCoordinator.envVarRepository?.allAsDict()?.forEach { (k, v) -> envMap[k] = v }

                // [T-android-seccomp-selfheal / GH#186] Applied last so nothing
                // above can clobber it once this device is known to need it.
                if (useNoSeccomp) {
                    envMap[SeccompFallbackPolicy.NO_SECCOMP_ENV] = SeccompFallbackPolicy.NO_SECCOMP_VALUE
                }

                val envp = envMap.map { (k, v) -> "$k=$v" }.toTypedArray()
                val cwd = File(cmd).parentFile?.absolutePath

                val outPid = IntArray(1)
                val fd = PtyBridge.forkExec(cmd, argv, envp, cwd, startCols, startRows, outPid)
                if (fd < 0) {
                    Log.e(TAG, "forkExec failed: errno=${-fd}")
                    if (lifecycle.fail(token)) {
                        _outputBytes.emit("Failed to start PTY: errno=${-fd}\r\n".toByteArray())
                    }
                    return@launch
                }
                spawnedFd = fd
                spawnedPid = outPid[0]
                published = synchronized(lifecycleLock) {
                    if (!lifecycle.matches(token, State.BOOTING)) {
                        false
                    } else {
                        masterFd = fd
                        childPid = spawnedPid
                        lifecycle.publish(token)
                        readerJob = scope.launch { readLoop(token, fd) }
                        liveSessions.add(WeakReference(this@TerminalSession))
                        true
                    }
                }
                if (!published) {
                    PtyBridge.closeFd(fd)
                    if (spawnedPid > 0) PtyBridge.sendSignal(spawnedPid, 15)
                    return@launch
                }
                Log.i(TAG, "PTY started: fd=$fd pid=$spawnedPid cols=$startCols rows=$startRows")

                if (sessionId != null) {
                    kotlinx.coroutines.delay(300)
                    writeInputForGeneration(token, "cd /var/minis && clear\n".toByteArray())
                }

                // Wait for child exit in a sibling coroutine.
                val spawnedAt = System.currentTimeMillis()
                scope.launch {
                    val status = PtyBridge.waitFor(spawnedPid)
                    Log.i(TAG, "Child exited: status=$status")

                    // [T-android-seccomp-selfheal / GH#186] PtyBridge reports a
                    // signal death as -(128+signal) (pty_bridge.c:234), so
                    // negate before consulting the policy. If the interactive
                    // shell died on an early fatal signal, restart it once with
                    // PROOT_NO_SECCOMP=1 rather than leaving the user staring
                    // at a dead terminal they cannot fix from the UI.
                    handleChildExit(token, spawnedPid, status, spawnedAt, sessionId, startCols, startRows)
                }
            } catch (t: Throwable) {
                if (spawnedFd >= 0 && !published) {
                    runCatching { PtyBridge.closeFd(spawnedFd) }
                    if (spawnedPid > 0) runCatching { PtyBridge.sendSignal(spawnedPid, 15) }
                }
                Log.e(TAG, "Failed to start PTY session", t)
                if (lifecycle.fail(token)) _outputBytes.emit("Error: ${t.message}\r\n".toByteArray())
            }
        }
    }

    private suspend fun handleChildExit(
        token: Long,
        pid: Int,
        status: Int,
        spawnedAt: Long,
        sessionId: String?,
        startCols: Int,
        startRows: Int,
    ) {
        val aliveMs = System.currentTimeMillis() - spawnedAt
        val shouldRetry = SeccompFallbackPolicy.shouldRetryWithoutSeccomp(
            exitCode = if (status < 0) -status else null,
            durationMs = aliveMs,
            producedOutput = sawOutput,
            alreadyRetried = useNoSeccomp,
        )
        var fd = -1
        var oldReader: Job? = null
        var retryCols = startCols
        var retryRows = startRows
        val nextToken = synchronized(lifecycleLock) {
            if (!lifecycle.matches(token, State.RUNNING) || childPid != pid) return
            fd = masterFd
            oldReader = readerJob
            masterFd = -1
            childPid = 0
            readerJob = null
            if (shouldRetry) {
                useNoSeccomp = true
                sawOutput = false
                retryCols = cols
                retryRows = rows
                lifecycle.claimRestart(token)
            } else {
                lifecycle.finish(token)
                null
            }
        }
        oldReader?.cancel()
        if (fd >= 0) runCatching { PtyBridge.closeFd(fd) }
        liveSessions.removeAll { it.get() === this || it.get() == null }

        if (nextToken != null) {
            com.openminis.app.logging.AppLogger.warning(
                TAG,
                SeccompFallbackPolicy.retryLogLine(-status, aliveMs, "interactive terminal"),
            )
            launchStart(nextToken, sessionId, retryCols, retryRows)
        } else {
            _outputBytes.emit("\r\n[Process exited: $status]\r\n".toByteArray())
        }
    }

    private suspend fun readLoop(token: Long, fd: Int) {
        val buf = ByteArray(READ_BUFFER_SIZE)
        while (lifecycle.matches(token, State.RUNNING)) {
            val n = PtyBridge.readBytes(fd, buf, 0, buf.size)
            if (n <= 0) {
                // EOF or error → child exited / fd closed
                if (n < 0) Log.d(TAG, "readBytes returned errno=${-n}")
                break
            }
            if (!lifecycle.matches(token, State.RUNNING)) break
            sawOutput = true
            _outputBytes.emit(buf.copyOf(n))
        }
    }

    /** Send raw bytes to PTY master. Suitable for keystrokes, control codes, etc. */
    fun sendRawBytes(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val target = synchronized(lifecycleLock) {
            if (state.value != State.RUNNING || masterFd < 0) return
            masterFd to lifecycle.currentGeneration()
        }
        scope.launch { writeInput(bytes, target.first, target.second) }
    }

    /**
     * Send a UTF-8 string to the PTY, mirroring iOS TerminalInputView.insertText
     * semantics while covering the cases that iOS handles implicitly through UIKit:
     *
     *  - Unicode (CJK, emoji, combining chars): UTF-8 encoded verbatim.
     *  - Line endings: `\r\n` and bare `\n` both collapse to `\r`. A TTY expects
     *    CR for Enter; the kernel's ICRNL termios flag translates CR → NL on the
     *    shell's read side, so the shell sees a newline as usual.
     *  - Large pastes: chunked into ≤2048-byte writes and yielded between chunks
     *    so the PTY's input buffer has time to drain and bytes aren't dropped.
     *
     * Ctrl sequences, arrow keys, and function keys come through TerminalInputView
     * (hardware keys / accessory bar) as already-translated byte arrays via
     * [sendRawBytes]. They deliberately do NOT go through [sendText] — that
     * mirrors the iOS split where insertText handles printable text and
     * pressesBegan handles function/arrow keys.
     */
    fun sendText(text: String) {
        if (text.isEmpty()) return
        val normalized = normalizeLineEndings(text)
        sendRawBytes(normalized.toByteArray(Charsets.UTF_8))
    }

    /** Collapse CRLF / LF to CR so a real TTY treats them as Enter. */
    private fun normalizeLineEndings(text: String): String {
        // Fast path: no newlines to rewrite.
        if ('\n' !in text && '\r' !in text) return text
        val sb = StringBuilder(text.length)
        var i = 0
        val n = text.length
        while (i < n) {
            val c = text[i]
            when (c) {
                '\r' -> {
                    sb.append('\r')
                    // Swallow a following \n so \r\n becomes a single \r.
                    if (i + 1 < n && text[i + 1] == '\n') i++
                }
                '\n' -> sb.append('\r')
                else -> sb.append(c)
            }
            i++
        }
        return sb.toString()
    }

    /** Legacy API — same as [sendText] but appends a newline. Kept for the deprecated line-input UI. */
    @Deprecated("Use sendText / sendRawBytes instead — real TTY doesn't line-buffer.")
    fun sendInput(text: String) {
        // Use CR, not LF — a real TTY treats CR as Enter (termios ICRNL handles the rest).
        sendRawBytes((normalizeLineEndings(text) + "\r").toByteArray(Charsets.UTF_8))
    }

    /** Send SIGINT (Ctrl+C handled by kernel thanks to termios ISIG). */
    fun sendInterrupt() {
        // With a real PTY, writing 0x03 to the master triggers SIGINT via
        // termios VINTR — which is the correct, portable path.
        sendRawBytes(byteArrayOf(0x03))
    }

    /** Resize PTY window — emits SIGWINCH so the shell redraws its prompt. */
    fun setWindowSize(newCols: Int, newRows: Int) {
        if (newCols <= 0 || newRows <= 0) return
        val fd = synchronized(lifecycleLock) {
            cols = newCols
            rows = newRows
            masterFd.takeIf { state.value == State.RUNNING && it >= 0 }
        }
        if (fd != null) {
            val rc = PtyBridge.setWindowSize(fd, newCols, newRows)
            if (rc < 0) Log.w(TAG, "setWindowSize failed: errno=${-rc}")
        }
    }

    fun stop() {
        val (fd, pid, reader) = synchronized(lifecycleLock) {
            lifecycle.stop()
            val oldFd = masterFd
            val oldPid = childPid
            val oldReader = readerJob
            masterFd = -1
            childPid = 0
            readerJob = null
            Triple(oldFd, oldPid, oldReader)
        }
        reader?.cancel()
        if (fd >= 0) PtyBridge.closeFd(fd)
        if (pid > 0) PtyBridge.sendSignal(pid, 15) // SIGTERM
        liveSessions.removeAll { it.get() === this || it.get() == null }
    }

    /**
     * Push a new TZ value into the running interactive shell via stdin.
     * Uses CR as the line terminator (termios ICRNL maps it to NL for the shell).
     */
    private fun applyTimezone(tz: String) {
        val line = "export TZ='${tz.replace("'", "'\\''")}'\r"
        sendRawBytes(line.toByteArray(Charsets.UTF_8))
    }

    /**
     * Push a block of env vars into the running interactive shell via stdin.
     * Each key is `export`ed on its own line with POSIX single-quote escaping.
     * Empty values are exported verbatim — this lets a proxy-unset transition
     * clear previously-set proxy vars in one round trip.
     */
    private fun applyEnvMap(env: Map<String, String>) {
        if (env.isEmpty()) return
        val sb = StringBuilder()
        for ((k, v) in env) {
            val escaped = v.replace("'", "'\\''")
            sb.append("export ").append(k).append("='").append(escaped).append("'\r")
        }
        sendRawBytes(sb.toString().toByteArray(Charsets.UTF_8))
    }

    /** Signal UI to wipe the emulator. No PTY bytes are written. */
    fun clearOutput() {
        _clearVersion.value = _clearVersion.value + 1
    }

    private suspend fun writeInputForGeneration(token: Long, bytes: ByteArray) {
        val fd = synchronized(lifecycleLock) {
            if (lifecycle.matches(token, State.RUNNING)) masterFd else -1
        }
        if (fd >= 0) writeInput(bytes, fd, token)
    }

    private suspend fun writeInput(bytes: ByteArray, fd: Int, token: Long) {
        // PTY master writes may return a short count at PIPE_BUF (~4096) boundaries
        // or under backpressure. Loop until all bytes are written; cap per-call size
        // to CHUNK so large pastes don't monopolize the PTY or block the caller.
        var off = 0
        while (off < bytes.size) {
            if (!lifecycle.matches(token, State.RUNNING)) return
            val take = minOf(CHUNK_SIZE, bytes.size - off)
            val rc = PtyBridge.writeBytes(fd, bytes, off, take)
            if (rc < 0) {
                Log.w(TAG, "writeBytes failed: errno=${-rc}")
                return
            }
            if (rc == 0) {
                // Shouldn't happen on a healthy fd; bail rather than spin.
                Log.w(TAG, "writeBytes returned 0 at off=$off size=${bytes.size}")
                return
            }
            off += rc
            // Yield after each chunk so the PTY reader side has time to drain.
            if (off < bytes.size) kotlinx.coroutines.yield()
        }
    }

    private fun buildInteractiveCommand(): List<String> {
        check(PRootKernel.isBooted) { "PRootKernel must be booted" }
        val rootfsManager = RootfsManager.getInstance(context)
        val cmd = mutableListOf<String>()
        cmd.add(rootfsManager.prootBinary.absolutePath)
        cmd.add("-0")
        // T141: see PRootKernel.buildProotCommand for rationale — translates
        // hardlinks to symlinks so apk install of binutils/gcc works.
        cmd.add("--link2symlink")
        cmd.add("-r"); cmd.add(rootfsManager.rootfsDir.absolutePath)
        cmd.add("-b"); cmd.add("/dev")
        cmd.add("-b"); cmd.add("/proc")
        cmd.add("-b"); cmd.add("/sys")
        cmd.add("-w"); cmd.add("/root")

        for ((linuxPath, hostPath) in PRootKernel.bindMounts) {
            cmd.add("-b"); cmd.add("$hostPath:$linuxPath")
        }

        val handlers = NativeOffloadServer.registeredHandlers
        if (handlers.isNotEmpty()) {
            cmd.add("--native-offload=${NativeOffloadServer.socketName}:${handlers.joinToString(",")}")
        }

        // Login + interactive so /etc/profile is sourced (readline, history, color aliases).
        cmd.add("/bin/sh")
        cmd.add("-l")
        cmd.add("-i")
        return cmd
    }
}

/** Generation/state gate used by TerminalSession before publishing PTY resources. */
internal class TerminalLifecycleGate {
    val lock = Any()
    private val _state = MutableStateFlow(TerminalSession.State.IDLE)
    val state: StateFlow<TerminalSession.State> = _state.asStateFlow()
    private var generation = 0L

    fun claimStart(): Long? = synchronized(lock) {
        if (_state.value == TerminalSession.State.RUNNING || _state.value == TerminalSession.State.BOOTING) {
            return@synchronized null
        }
        generation += 1
        _state.value = TerminalSession.State.BOOTING
        generation
    }

    fun matches(token: Long, expected: TerminalSession.State): Boolean = synchronized(lock) {
        generation == token && _state.value == expected
    }

    fun currentGeneration(): Long = synchronized(lock) { generation }

    fun publish(token: Long): Boolean = synchronized(lock) {
        if (generation != token || _state.value != TerminalSession.State.BOOTING) return@synchronized false
        _state.value = TerminalSession.State.RUNNING
        true
    }

    fun fail(token: Long): Boolean = synchronized(lock) {
        if (generation != token || _state.value != TerminalSession.State.BOOTING) return@synchronized false
        generation += 1
        _state.value = TerminalSession.State.STOPPED
        true
    }

    fun claimRestart(token: Long): Long? = synchronized(lock) {
        if (generation != token || _state.value != TerminalSession.State.RUNNING) return@synchronized null
        generation += 1
        _state.value = TerminalSession.State.BOOTING
        generation
    }

    fun finish(token: Long): Boolean = synchronized(lock) {
        if (generation != token || _state.value != TerminalSession.State.RUNNING) return@synchronized false
        generation += 1
        _state.value = TerminalSession.State.STOPPED
        true
    }

    fun stop() = synchronized(lock) {
        generation += 1
        _state.value = TerminalSession.State.STOPPED
    }
}
