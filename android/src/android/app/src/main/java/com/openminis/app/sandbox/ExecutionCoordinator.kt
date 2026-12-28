package com.openminis.app.sandbox

import android.content.Context
import android.util.Log
import com.openminis.app.data.repository.EnvVarRepository
import io.github.nanomuse.sandbox.FeedSandboxScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.ConcurrentHashMap

internal const val COMMAND_TIMEOUT_PARTIAL_SUFFIX =
    "[Execution ended partially due to timeout; it may have left side effects.]"

/** Pure outcome formatting, kept separate so timeout-vs-exit-code behavior is JVM-testable. */
internal fun formatCommandOutcome(output: String, exitCode: Int, timedOut: Boolean): String {
    val suffix = when {
        timedOut -> COMMAND_TIMEOUT_PARTIAL_SUFFIX
        exitCode != 0 -> "(exit code: $exitCode)"
        else -> return output
    }
    return if (output.isEmpty()) suffix else "$output\n$suffix"
}

internal fun ensureExitCodeSuffixOnce(output: String, exitCode: Int, timedOut: Boolean): String {
    if (timedOut || exitCode == 0) return output
    val existingSuffix = Regex("\\(exit code:?\\s*${Regex.escape(exitCode.toString())}\\)\\s*$")
    if (existingSuffix.containsMatchIn(output)) return output
    return if (output.isEmpty()) "(exit code $exitCode)" else "$output (exit code $exitCode)"
}

/** Per-session locks remain registered until termination and the last queued command release. */
internal class SessionCommandLockRegistry {
    private data class Entry(val mutex: Mutex, var leases: Int = 0, var retired: Boolean = false)
    private val guard = Any()
    private val locks = HashMap<String, Entry>()

    internal class Lease(val mutex: Mutex, private val releaseAction: () -> Unit) {
        private var released = false

        fun close() {
            val shouldRelease = synchronized(this) {
                if (released) false else {
                    released = true
                    true
                }
            }
            if (shouldRelease) releaseAction()
        }
    }

    fun acquire(sessionId: String): Lease = synchronized(guard) {
        val entry = locks.getOrPut(sessionId) { Entry(Mutex()) }
        entry.leases += 1
        Lease(entry.mutex) { release(sessionId, entry) }
    }

    fun retire(sessionId: String) = synchronized(guard) {
        val entry = locks[sessionId] ?: return@synchronized
        entry.retired = true
        if (entry.leases == 0) locks.remove(sessionId)
    }

    private fun release(sessionId: String, entry: Entry) = synchronized(guard) {
        check(entry.leases > 0) { "Session command lock lease released more than once." }
        entry.leases -= 1
        if (entry.retired && entry.leases == 0 && locks[sessionId] === entry) {
            locks.remove(sessionId)
        }
    }
}

/**
 * Manages per-session persistent shell processes.
 *
 * Architecture:
 * - PRootKernel (rootfs + proot binary): global singleton, booted once
 * - PersistentShell: one per sessionId, owns its bind mounts and /bin/sh process
 * - Per-session Mutex: different sessions can run commands concurrently
 * - Concurrent shell map plus guarded, reference-counted session-lock registry
 *
 * Concurrency guarantees:
 * - Same session: commands are serialized by the per-session Mutex
 * - Different sessions: run concurrently (each has its own Mutex)
 * - Shell creation: protected by globalLock to prevent duplicate shells
 * - Shell death: detected on next command, shell is recreated with same bind mounts
 */
object ExecutionCoordinator {

    private const val TAG = "ExecutionCoordinator"

    data class CommandResult(
        val output: String,
        val exitCode: Int,
        val durationMs: Long,
        val timedOut: Boolean = false,
    )

    private lateinit var appContext: Context
    var envVarRepository: EnvVarRepository? = null

    /** Thread-safe per-session shell registry. */
    private val shells = ConcurrentHashMap<String, PersistentShell>()

    /** Leased lock registry; retired entries live until every active or waiting command releases. */
    private val sessionCommandLocks = SessionCommandLockRegistry()

    /**
     * Per-session snapshot of the env-var keys injected on the previous
     * `applyEnvironment` call. Used to issue `unset` for keys the user has
     * since deleted from EnvVarRepository. Long-lived shells would otherwise
     * keep the stale value around indefinitely.
     */
    private val lastInjectedKeys = ConcurrentHashMap<String, Set<String>>()

    /**
     * Global lock used only for shell creation to prevent duplicate shells
     * when the same session's first command arrives concurrently.
     */
    private val globalLock = Mutex()

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    // nanoMuse: test-only view of the per-session registry, so the instrumentation test can
    // observe a shell's lifetime without reflection (the old single mountedSessionId is gone).
    internal fun hasShell(sessionId: String): Boolean = shells.containsKey(sessionId)

    /**
     * Execute a command in the session's persistent shell.
     *
     * Flow:
     * 1. Acquire a reference-counted per-session Mutex lease
     * 2. Acquire per-session Mutex (serializes commands within same session)
     * 3. Get or create PersistentShell (protected by globalLock on creation)
     * 4. Execute command
     */
    suspend fun execute(
        sessionId: String,
        command: String,
        timeout: Long = 600_000L,
        lineCallback: ((String) -> Unit)? = null
    ): CommandResult {
        val lease = sessionCommandLocks.acquire(sessionId)
        return try {
            lease.mutex.withLock {
                val startTime = System.currentTimeMillis()

                // Auto-boot PRoot if not already booted
                if (!PRootKernel.isBooted) {
                    Log.i(TAG, "[$sessionId] Auto-booting PRootKernel")
                    PRootKernel.boot(appContext)
                }

                // nanoMuse: rebuild the disposable Feed view before every shell command. The real
                // app-owned Feed is never bound, even if a command bypasses the read-only wrappers.
                FeedSandboxScope.refresh(appContext, sessionId)

                // Keep command diagnostics non-reversible: never write command text to logs.
                Log.w(TAG, "execute sessionId=$sessionId commandLength=${command.length}")

                // Get or create shell — protected by globalLock to avoid duplicate creation
                val shell = getOrCreateShell(sessionId)

                // Inject user-defined environment variables as a *full snapshot*
                // (T124a). Pass the previously-injected key set so applyEnvironment
                // can `unset` anything the user has since removed from settings;
                // otherwise the long-lived shell would keep stale values.
                val envVars = envVarRepository?.allAsDict() ?: emptyMap()
                val previousKeys = lastInjectedKeys[sessionId] ?: emptySet()
                if (envVars.isNotEmpty() || previousKeys.isNotEmpty()) {
                    shell.applyEnvironment(envVars, previousKeys = previousKeys)
                    lastInjectedKeys[sessionId] = envVars.keys.toSet()
                }

                val shellResult = shell.executeCommand(
                    command = command,
                    timeout = timeout,
                    lineCallback = lineCallback,
                )

                if (shellResult.timedOut) {
                    // A timed-out command can continue producing output, so this
                    // shell must not be reused by the next command in the session.
                    // PersistentShell stops its process before returning a timeout;
                    // a live shell that returned 124 from a command is not a timeout.
                    shell.stop()
                    shells.remove(sessionId, shell)
                    lastInjectedKeys.remove(sessionId)
                }

                val durationMs = System.currentTimeMillis() - startTime
                val sanitized = TerminalSanitizer.sanitize(shellResult.output)
                val truncated = TerminalSanitizer.truncateIfNeeded(sanitized)
                val output = formatCommandOutcome(truncated, shellResult.exitCode, shellResult.timedOut)

                CommandResult(
                    output = output,
                    exitCode = shellResult.exitCode,
                    durationMs = durationMs,
                    timedOut = shellResult.timedOut,
                )
            }
        } finally {
            lease.close()
        }
    }

    /**
     * Get the existing shell for this session, or create a new one.
     * Uses globalLock to prevent two coroutines from simultaneously creating
     * a shell for the same session (e.g. if the old shell just died).
     */
    private suspend fun getOrCreateShell(sessionId: String): PersistentShell {
        // Fast path: existing alive shell
        val existing = shells[sessionId]
        if (existing != null && existing.isAlive) {
            Log.w(TAG, "[diag] reuse existing shell for sessionId=$sessionId attachmentsMount=${existing.debugBindMount("/var/minis/attachments")}")
            return existing
        }

        // Slow path: need to create (or recreate after crash)
        return globalLock.withLock {
            // Double-check after acquiring lock
            val recheck = shells[sessionId]
            if (recheck != null && recheck.isAlive) {
                Log.w(TAG, "[diag] reuse existing shell (post-lock) for sessionId=$sessionId attachmentsMount=${recheck.debugBindMount("/var/minis/attachments")}")
                return@withLock recheck
            }

            // Shell is dead or missing — clean up and create fresh
            if (recheck != null) {
                Log.w(TAG, "[$sessionId] Shell died unexpectedly, recreating")
                recheck.stop()
            }

            val bindMounts = buildSessionBindMounts(sessionId)
            val shell = PersistentShell(appContext, sessionId, bindMounts)
            shells[sessionId] = shell
            shell.ensureStarted()
            Log.i(TAG, "[$sessionId] Shell created with ${bindMounts.size} bind mounts")
            Log.w(TAG, "[diag] new shell created sessionId=$sessionId attachmentsMount=${bindMounts["/var/minis/attachments"]}")
            shell
        }
    }

    /**
     * Build bind mounts for a session:
     * - Session-level: workspace, attachments, offloads, browser → per-session dirs
     * - Global: memory, skills, shared → shared dirs across all sessions
     */
    private fun buildSessionBindMounts(sessionId: String): Map<String, String> {
        val filesDir = appContext.filesDir
        val mounts = linkedMapOf<String, String>()

        // [diag] previous attachments mount target — exposes cross-session
        // overwrite of the global bindMounts map (the suspected cause of
        // the "file disappears after first download" bug)
        val prevAttachments = PRootKernel.bindMounts["/var/minis/attachments"]

        // Session-specific directories
        val sessionBase = File(filesDir, "minis-sessions/$sessionId")
        listOf("attachments", "offloads", "workspace", "browser").forEach { subdir ->
            val hostDir = File(sessionBase, subdir).also { it.mkdirs() }
            val linuxPath = "/var/minis/$subdir"
            mounts[linuxPath] = hostDir.absolutePath
            PRootKernel.addBindMount(linuxPath, hostDir.absolutePath)
        }

        Log.w(TAG, "[diag] buildSessionBindMounts sessionId=$sessionId " +
            "attachments: prev=$prevAttachments new=${mounts["/var/minis/attachments"]}")

        // Global shared directories.
        // [T-android-mcp-bind-mount] mcp-servers MUST be here, not only in
        // PRootKernel.registerGlobalBindMounts: PersistentShell builds PRoot's
        // `-b` argv from THIS map, so a subdir missing here is invisible to the
        // shell that runs minis-mcp-cli — /var/minis/mcp-servers/servers.json
        // then resolves to the empty rootfs placeholder and `minis-mcp-cli list`
        // returns {"servers": [], "count": 0} even though the UI wrote the
        // server (the UI / debug.ls read via resolveHostPath, a separate map,
        // which is why they disagreed). Same trap as the external-mounts note
        // below.
        val globalBase = File(filesDir, "minis-global")
        listOf("memory", "skills", "shared", "mcp-servers").forEach { subdir ->
            val hostDir = File(globalBase, subdir).also { it.mkdirs() }
            val linuxPath = "/var/minis/$subdir"
            mounts[linuxPath] = hostDir.absolutePath
            PRootKernel.addBindMount(linuxPath, hostDir.absolutePath)
        }
        // nanoMuse: unlike the writable global dirs above, Feed uses a disposable mirror because
        // PRoot's bind syntax cannot make the app-private source read-only.
        val feedMirror = FeedSandboxScope.refresh(appContext, sessionId)
        mounts[FeedSandboxScope.LINUX_ROOT] = feedMirror.absolutePath

        // T277: user-mounted external folders (SAF-picked trees). PersistentShell
        // uses this map verbatim as PRoot's `-b` argv, so any mount missing here
        // is invisible to the shell — `ls /var/minis/mounts/<name>/` then shows
        // only the empty rootfs placeholder. PRootKernel.bindMounts is kept in
        // sync separately by applyMountedFoldersSnapshot for the resolveHostPath
        // path (debug.ls, file_read, …) but does NOT feed the live PRoot argv.
        // Skip entries whose SAF tree URI didn't decode to a POSIX path
        // (cloud providers, unmounted removable storage).
        PRootKernel.mountedFoldersStore?.entries?.value?.forEach { entry ->
            val host = entry.resolvedHostPath ?: return@forEach
            val linuxPath = "/var/minis/mounts/${entry.name}"
            mounts[linuxPath] = host
        }

        return mounts
    }

    /**
     * Called when a session is closed. Stops and removes the shell.
     */
    fun sessionDidTerminate(sessionId: String) {
        val shell = shells.remove(sessionId)
        // Retire only after this call; active and queued leases keep the same Mutex
        // until their last release, so a replacement generation cannot overlap them.
        sessionCommandLocks.retire(sessionId)
        // nanoMuse: this cache contains only the session's disposable, read-only Feed mirror.
        FeedSandboxScope.clear(appContext, sessionId)
        // T124a: drop the snapshot too — a future shell for the same id
        // restarts from a clean baseline, so the next applyEnvironment
        // shouldn't try to `unset` keys that don't exist in the new shell.
        lastInjectedKeys.remove(sessionId)
        shell?.stop()
        if (shell != null) Log.i(TAG, "[$sessionId] Shell terminated")
    }

    /**
     * Stop the shell for a specific session (e.g. user tapped cancel).
     * The shell process is killed; next command will recreate it.
     */
    fun stopCurrentCommand(sessionId: String? = null) {
        if (sessionId != null) {
            val shell = shells.remove(sessionId)
            // T124a: snapshot belongs to the now-dead shell.
            lastInjectedKeys.remove(sessionId)
            shell?.stop()
            Log.i(TAG, "[$sessionId] Shell stopped by user")
        } else {
            // Stop all sessions (legacy/fallback)
            shells.values.forEach { it.stop() }
            shells.clear()
            lastInjectedKeys.clear()
            ShellExecutor.destroyCurrent()
        }
    }

    /** Legacy overload for callers without sessionId. */
    fun stopCurrentCommand() = stopCurrentCommand(sessionId = null)

    /**
     * Propagate a system-timezone change to every live shell.
     *
     * - Updates [PRootKernel.customEnvironment]["TZ"] so future shells inherit
     *   the new value at spawn time.
     * - Exports the new TZ into every already-running [PersistentShell] via
     *   `export TZ=...` on stdin.
     * - Asks [TerminalSession] to do the same for every live interactive PTY.
     *
     * Safe to call before PRoot has booted — it's a no-op in that case.
     */
    suspend fun broadcastTimezoneChange() {
        if (!PRootKernel.isBooted) return
        val tz = PRootKernel.updateTimezone()
        val tzMap = mapOf("TZ" to tz)
        for ((_, shell) in shells) {
            if (shell.isAlive) shell.applyEnvironment(tzMap)
        }
        TerminalSession.broadcastTimezone(tz)
    }

    /**
     * Propagate a system-proxy change to every live shell. Exports all six
     * proxy keys as a block — empty strings when no proxy is configured, so
     * a disable transition clears the old values in-place without needing
     * a separate `unset`.
     *
     * Safe to call before PRoot has booted — it's a no-op in that case.
     */
    suspend fun broadcastProxyChange() {
        if (!PRootKernel.isBooted) return
        val env = PRootKernel.updateProxy(appContext)
        for ((_, shell) in shells) {
            if (shell.isAlive) shell.applyEnvironment(env)
        }
        TerminalSession.broadcastProxy(env)
    }
}
