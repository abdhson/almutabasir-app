package com.openminis.app.backup.remote

import android.content.Context
import com.openminis.app.backup.BackupFormat
import com.openminis.app.logging.AppLogger
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicLong

/**
 * Tracks upload paths owned by rclone jobs across [RcloneChunkedUpload] instances.
 *
 * The registry intentionally lives for the Android process lifetime: librclone
 * and its jobs are embedded in that process, so process death also ends those
 * jobs. On a later launch, old `.partial` objects are therefore treated as
 * abandoned; persisting job IDs across launches would be unsafe because rclone
 * may reuse them and cannot report the state of a job from a dead runtime.
 */
internal object UnconfirmedUploadJobRegistry {
    private data class RemotePath(val fs: String, val backend: String, val path: String)
    private data class JobRecord(var jobId: Int? = null, var unconfirmed: Boolean = false)

    class PathAlreadyOwnedException(val jobId: Int?, val unconfirmed: Boolean) :
        Exception("The remote path is already owned by an upload job.")

    private val lock = Any()
    private val nextToken = AtomicLong()
    private val jobs = mutableMapOf<RemotePath, MutableMap<Long, JobRecord>>()

    /**
     * Reserve a path exclusively before starting rclone. An unconfirmed prior
     * job is released only after the caller confirms `finished=true`; an active
     * owner remains exclusive through its final verification/rename.
     */
    fun reserve(
        fs: String,
        backend: String,
        path: String,
        isFinished: (Int) -> Boolean,
    ): Long = synchronized(lock) {
        val key = remotePath(fs, backend, path)
        jobs[key]?.let { records ->
            val iterator = records.iterator()
            while (iterator.hasNext()) {
                val record = iterator.next().value
                val jobId = record.jobId
                if (record.unconfirmed && jobId != null && isFinished(jobId)) iterator.remove()
            }
            if (records.isEmpty()) jobs.remove(key)
            val owner = records.values.firstOrNull()
            if (owner != null) throw PathAlreadyOwnedException(owner.jobId, owner.unconfirmed)
        }
        val token = nextToken.incrementAndGet()
        jobs.getOrPut(key) { linkedMapOf() }[token] = JobRecord()
        token
    }

    fun attach(fs: String, backend: String, path: String, token: Long, jobId: Int) = synchronized(lock) {
        jobs[remotePath(fs, backend, path)]?.get(token)?.jobId = jobId
    }

    fun markUnconfirmed(fs: String, backend: String, path: String, token: Long, jobId: Int?) = synchronized(lock) {
        jobs[remotePath(fs, backend, path)]?.get(token)?.let { record ->
            record.jobId = jobId
            record.unconfirmed = true
        }
    }

    fun finish(fs: String, backend: String, path: String, token: Long) = synchronized(lock) {
        val key = remotePath(fs, backend, path)
        jobs[key]?.let { records ->
            records.remove(token)
            if (records.isEmpty()) jobs.remove(key)
        }
    }

    fun samePath(fs: String, backend: String, first: String, second: String): Boolean =
        remotePath(fs, backend, first) == remotePath(fs, backend, second)

    /**
     * Delete only when no active record remains. An unconfirmed record is
     * released only by a fresh `job/status` response with `finished=true`.
     * The status checks and deletion share the registry lock with registration,
     * so another uploader cannot register the path between the check and delete.
     */
    fun deleteIfUnowned(
        fs: String,
        backend: String,
        path: String,
        isFinished: (Int) -> Boolean,
        delete: () -> Unit,
    ): Boolean = synchronized(lock) {
        val key = remotePath(fs, backend, path)
        jobs[key]?.let { records ->
            val iterator = records.iterator()
            while (iterator.hasNext()) {
                val record = iterator.next().value
                val jobId = record.jobId
                if (record.unconfirmed && jobId != null && isFinished(jobId)) iterator.remove()
            }
            if (records.isEmpty()) jobs.remove(key)
        }
        if (jobs.containsKey(key)) return@synchronized false
        delete()
        true
    }

    /**
     * Collapse redundant/trailing separators while preserving whether the path
     * is absolute. That distinction is essential for SFTP (`/x` vs `x`) and a
     * leading slash can also retarget URL/prefix backends to their server root.
     * Dot segments are deliberately not resolved because that could change the
     * backend's meaning of a path.
     */
    private fun remotePath(fs: String, backend: String, path: String): RemotePath {
        val leadingSlashes = path.takeWhile { it == '/' }
        val normalizedBody = path.drop(leadingSlashes.length)
            .split('/')
            .filter { it.isNotEmpty() }
            .joinToString("/")
        val normalized = leadingSlashes + normalizedBody
        return RemotePath(fs, backend, normalized)
    }
}

/**
 * Uploads a backup package to an rclone remote as ONE file, and reads packages
 * back. Mirrors `src/ios/Agent/Backup/Remote/RcloneChunkedUpload.swift`.
 *
 * ## History: this used to chunk
 *
 * An earlier revision split the package into 8 MiB parts under
 * `.minis-parts/<backupId>/` with a resume journal, because rclone has no
 * cross-process resume for a single file and a killed 300-of-500 MB upload
 * restarts from zero. That bought resumability at a real cost: every package
 * over 8 MiB lived on the server as a directory of anonymous fragments —
 * unusable by hand, dependent on our own reassembly logic on the restore side,
 * and invisible to the iOS restore picker, which lists `.minisbak` files only.
 * A user looking at their NAS saw no backup at all.
 *
 * iOS re-evaluated the trade on 2026-08-16 and decided it the other way; this
 * is the Android side of that change. The server always holds a clean,
 * self-contained `.minisbak` a user can grab with any client, and an
 * interrupted upload simply re-runs. A failure is surfaced per-destination by
 * the caller, so it is visible, not silent.
 *
 * **New uploads never write `.minis-parts` again.** Reading it back is kept as
 * backward compatibility only: packages a previous build already uploaded in
 * fragments must stay restorable (see [listPackages] / [download]).
 *
 * ## What "success" means
 *
 * A transfer only counts once the remote object's SIZE matches the local file.
 * rclone's copyfile returning cleanly is necessary but not sufficient — a
 * backend can acknowledge a truncated write. Size is the strongest check that
 * works everywhere (WebDAV mostly has no server-side hashes, and rclone's own
 * transport already error-checks each request).
 *
 * The upload goes to a `<name>.partial` scratch object first and is renamed
 * only after the size check passes: a half-uploaded file must never be
 * listable under the real package name.
 */
class RcloneChunkedUpload(
    private val context: Context,
    /**
     * rclone's JSON-RPC entry point.
     *
     * Injected rather than called through [RcloneBridge] directly so the
     * transfer lifecycle — cancel, stop, timeout, cleanup ordering — can be
     * driven by a fake in unit tests. Production always passes the bridge.
     */
    private val rpc: (String, Map<String, Any?>) -> JSONObject = RcloneBridge::rpc,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) {

    /** Progress across the whole file. */
    data class Progress(
        val bytesSent: Long,
        val totalBytes: Long,
        /** Bytes/second, when the transport can report or derive it. */
        val bytesPerSecond: Double = 0.0,
    ) {
        val fraction: Double get() = if (totalBytes > 0) bytesSent.toDouble() / totalBytes else 0.0

        /** Seconds left at the current rate, or null when it cannot be judged. */
        val secondsRemaining: Long?
            get() {
                if (bytesPerSecond <= 0 || totalBytes <= 0) return null
                val left = totalBytes - bytesSent
                if (left <= 0) return 0
                return (left / bytesPerSecond).toLong()
            }
    }

    /**
     * [T-android-restore-cancel] Cancellation shared across threads.
     *
     * A plain captured Boolean is not enough: the flag is set on the main
     * thread while the download loop reads it on an IO thread, so it needs a
     * single piece of storage both sides genuinely share. iOS hit the same
     * problem from the other direction — its flag lived in SwiftUI @State, the
     * view struct was replaced on every state change, and the closure kept
     * reading a stale copy that never turned true.
     */
    class CancelFlag {
        @Volatile
        private var cancelled = false
        fun cancel() { cancelled = true }
        fun isCancelled(): Boolean = cancelled
    }

    class UploadException(message: String) : Exception(message)
    class CancelledException : Exception("Upload cancelled.")

    /**
     * rclone never confirmed that a transfer job ended.
     *
     * `job/stop` is a request, not a guarantee: rclone acknowledges through
     * `finished=true` on `job/status`. When the grace period expires without
     * that acknowledgement the job may still be writing, so the scratch file is
     * deliberately LEFT in place and this failure carries the job id. Deleting
     * the file here is how a cancelled multi-gigabyte upload ends up half
     * deleted and half re-created by the transfer's next chunk.
     *
     * It is not a [CancelledException]: "cancelled" reads as "nothing happened",
     * and something may still be happening.
     */
    class JobUnconfirmedException(
        val jobId: Int,
        message: String,
        cause: Throwable? = null,
    ) : Exception(message, cause)

    // MARK: - Upload

    /**
     * Upload [packageFile] into [remote] as a single object, verifying the
     * uploaded size before the final rename. Retries the transfer once — a
     * transient network drop shouldn't fail the whole backup run. Blocking;
     * call off the main thread.
     *
     * [backupId] is accepted for call-site compatibility and logging only; it
     * no longer names anything on the remote.
     */
    fun upload(
        packageFile: File,
        remote: RcloneRemoteStore.Remote,
        backupId: String = "",
        isCancelled: () -> Boolean = { false },
        onProgress: ((Progress) -> Unit)? = null,
    ) {
        if (!packageFile.exists()) throw UploadException("Couldn't read the backup file.")
        val size = packageFile.length()
        val name = packageFile.name
        val fs = remote.fsSpec

        // NOT dot-prefixed. WebDAV gateways routinely filter dotfiles out of
        // directory listings (verified against alist), and [sweepAbandonedPartials]
        // finds its victims by LISTING — so on those servers a dotted scratch
        // name could never be seen, and never deleted, stranding a full-size
        // object on the user's NAS after every interrupted upload.
        //
        // A plain suffix is invisible to that filter and still cannot be
        // mistaken for a backup: the restore list matches `.minisbak` exactly.
        val partial = remote.join("$name.$PARTIAL_SUFFIX")
        val final = remote.join(name)

        throwIfUploadCancelled(isCancelled)
        val jobToken = try {
            UnconfirmedUploadJobRegistry.reserve(
                fs = fs,
                backend = remote.backend,
                path = partial,
                isFinished = { previousJobId ->
                    runCatching {
                        rpc("job/status", mapOf("jobid" to previousJobId)).optBoolean("finished")
                    }.getOrDefault(false)
                },
            )
        } catch (owned: UnconfirmedUploadJobRegistry.PathAlreadyOwnedException) {
            val job = owned.jobId?.let { " (rclone job $it)" } ?: ""
            if (owned.unconfirmed && owned.jobId != null) {
                throw JobUnconfirmedException(
                    owned.jobId,
                    "Cannot start upload to '$partial': the path is still protected by " +
                        "unconfirmed rclone job ${owned.jobId}. No new copy was started and " +
                        "the existing partial was left untouched.",
                    owned,
                )
            }
            val reason = if (owned.unconfirmed) "an unresolved upload" else "an active upload$job"
            throw UploadException(
                "Cannot start upload to '$partial': the path is still owned by $reason. " +
                    "No new copy was started and the existing partial was left untouched."
            )
        }

        // Kept only when the running job could not be confirmed stopped. All
        // other exits release the reservation in finally, including failures.
        var keepReservation = false
        try {
            sweepAbandonedPartials(remote, keeping = partial)

            var lastError: Exception? = null
            for (attempt in 1..2) {
                if (isCancelled()) throw CancelledException()
                // A per-attempt group scopes the byte counter to this transfer, so
                // progress is not skewed by anything else the process is moving.
                val group = "backup-${java.util.UUID.randomUUID()}"
                var jobId = -1
                var asyncRefused = false
                try {
                    // call. A blocking `operations/copyfile` owns its thread inside
                    // Go until the last byte lands, so Cancel could only be
                    // observed after the transfer it was meant to stop — the exact
                    // failure the download path already fixed. With a job id,
                    // `job/stop` aborts the upload immediately, and RcloneJob.await
                    // waits for the job to actually finish before this method
                    // touches the scratch object.
                    jobId = startCopyJob(packageFile, fs, partial, group)
                    if (jobId < 0) {
                        // [Wave 3.1] No silent fallback to a blocking copy. A
                        // blocking `operations/copyfile` owns its thread inside Go,
                        // so Cancel is only observed after the last byte lands: the
                        // upload would LOOK cancellable while it kept running for
                        // hundreds of megabytes. Refusing outright is the honest
                        // answer, and it cannot strand a transfer nobody can stop.
                        //
                        // Retrying cannot help either: the request was understood
                        // and declined, so the second attempt would be declined
                        // identically. Nothing was uploaded, so there is nothing to
                        // clean up.
                        asyncRefused = true
                        throw UploadException(
                            "The server did not accept the upload as a background job, " +
                            "so it cannot be cancelled safely. Nothing was uploaded."
                        )
                    }
                    UnconfirmedUploadJobRegistry.attach(fs, remote.backend, partial, jobToken, jobId)
                    val outcome = RcloneJob.await(
                        jobId = jobId,
                        group = group,
                        isCancelled = isCancelled,
                        rpc = rpc,
                        totalBytes = size,
                        timeoutMs = JOB_TIMEOUT_MS,
                        stallTimeoutMs = JOB_STALL_TIMEOUT_MS,
                        onProgress = { moved, total, speed ->
                            onProgress?.invoke(progressOf(moved, total, speed))
                        },
                        pollIntervalMs = POLL_INTERVAL_MS,
                        now = clock,
                        sleep = sleep,
                    )
                    // Order matters: an unconfirmed job outranks cancellation and
                    // timeout, because in all three cases the transfer may still be
                    // writing and the scratch object is not ours to delete.
                    if (outcome.unconfirmed) throw unconfirmedJob(jobId, "upload", remote, partial)
                    if (outcome.cancelled) throw CancelledException()
                    if (outcome.timedOut) {
                        throw UploadException(
                            "Upload to '${remote.name}' stopped responding and was cancelled."
                        )
                    }
                    outcome.error?.let { throw UploadException(it) }

                    throwIfUploadCancelled(isCancelled)
                    // The size check IS the success condition, not decoration.
                    val uploaded = remoteSize(fs, partial)
                    if (uploaded != size) {
                        throw UploadException(
                            "Upload verification failed: the server has $uploaded bytes " +
                                "but the backup is $size bytes."
                        )
                    }
                    throwIfUploadCancelled(isCancelled)
                    rpc(
                        "operations/movefile",
                        mapOf(
                            "srcFs" to fs, "srcRemote" to partial,
                            "dstFs" to fs, "dstRemote" to final,
                        ),
                    )
                    onProgress?.invoke(Progress(size, size))
                    AppLogger.info(
                        TAG,
                        "[Rclone] uploaded $name ($size bytes, verified) -> ${remote.name}, attempt $attempt"
                    )
                    return
                } catch (e: Exception) {
                    lastError = e
                    if (asyncRefused) throw e
                    // Stop the job and WAIT for it before deleting what it writes:
                    // deleting the scratch object under a still-running transfer
                    // either fails or, worse, is recreated by the transfer's next
                    // chunk. RcloneJob guarantees the job is finished on every
                    // return path; this repeats the stop for the failure paths that
                    // never reached it (for example a failed size check).
                    var unconfirmedJobId = (e as? JobUnconfirmedException)?.jobId
                    if (jobId >= 0 && unconfirmedJobId == null) {
                        val stopped = runCatching {
                            RcloneJob.stopAndAwait(
                                jobId, rpc, POLL_INTERVAL_MS, now = clock, sleep = sleep,
                            )
                        }.getOrDefault(false)
                        if (!stopped) unconfirmedJobId = jobId
                    }
                    if (unconfirmedJobId != null) {
                        UnconfirmedUploadJobRegistry.markUnconfirmed(
                            fs, remote.backend, partial, jobToken, unconfirmedJobId,
                        )
                        keepReservation = true
                        // [Wave 3.1] The transfer may still be writing. Keep the
                        // scratch object AND keep the job id visible: no later
                        // cleanup failure is allowed to replace this message.
                        if (e is JobUnconfirmedException) throw e
                        throw unconfirmedJob(unconfirmedJobId, "upload", remote, partial, e)
                    }
                    if (jobId < 0) {
                        // The RPC failed before returning a job id. Its outcome is
                        // ambiguous, so retain the path rather than risk deleting
                        // a file a newly-started job may own.
                        UnconfirmedUploadJobRegistry.markUnconfirmed(
                            fs, remote.backend, partial, jobToken, null,
                        )
                        keepReservation = true
                        throw e
                    }
                    // A failed or unverified transfer must not leave the scratch
                    // object behind. A cleanup failure must not replace the error.
                    runCatching {
                        rpc("operations/deletefile", mapOf("fs" to fs, "remote" to partial))
                    }.onFailure {
                        AppLogger.warning(TAG, "[Rclone] couldn't remove '$partial': ${it.message}")
                    }
                    AppLogger.warning(
                        TAG,
                        "[Rclone] upload attempt $attempt to '${remote.name}' failed: ${e.message}"
                    )
                    throwIfUploadCancelled(isCancelled)
                }
            }
            throw UploadException(lastError?.message ?: "The remote rejected the upload.")
        } finally {
            if (!keepReservation) {
                UnconfirmedUploadJobRegistry.finish(fs, remote.backend, partial, jobToken)
            }
        }
    }

    /** Start `operations/copyfile` as a job; -1 when rclone refuses to queue it. */
    private fun startCopyJob(packageFile: File, fs: String, dstRemote: String, group: String): Int {
        val started = rpc(
            "operations/copyfile",
            mapOf(
                "srcFs" to (packageFile.parentFile?.absolutePath ?: ""),
                "srcRemote" to packageFile.name,
                "dstFs" to fs,
                "dstRemote" to dstRemote,
                "_async" to true,
                "_group" to group,
            ),
        )
        return started.optInt("jobid", -1)
    }

    /**
     * Delete `.partial` scratch objects left by interrupted uploads.
     *
     * A killed transfer leaves its scratch file on the server for good. They
     * are hidden from the restore list (the filter requires a `.minisbak`
     * suffix) so they never look like backups, but they are full-size — one per
     * interruption, each potentially gigabytes, quietly consuming the user's
     * NAS. Nothing else ever removes them.
     *
     * Best-effort by design: a server that refuses the listing or the delete
     * must not fail the backup that is about to run — the point is to reclaim
     * space, not to gate the transfer on housekeeping. It deletes ONLY
     * `.partial` scratch objects, never a user's `.minisbak` and never the
     * historical `.minis-parts` directory.
     */
    private fun sweepAbandonedPartials(remote: RcloneRemoteStore.Remote, keeping: String) {
        val fs = remote.fsSpec
        val list = runCatching {
            rpc("operations/list", mapOf("fs" to fs, "remote" to remote.listRoot))
                .optJSONArray("list")
        }.getOrNull() ?: return

        var removed = 0
        var bytes = 0L
        for (i in 0 until list.length()) {
            val e = list.optJSONObject(i) ?: continue
            if (e.optBoolean("IsDir")) continue
            val name = e.optString("Name")
            if (!name.endsWith(".$PARTIAL_SUFFIX")) continue
            val path = remote.join(name)
            if (UnconfirmedUploadJobRegistry.samePath(fs, remote.backend, path, keeping)) {
                continue // this run reuses its own, including slash-equivalent forms
            }
            runCatching {
                UnconfirmedUploadJobRegistry.deleteIfUnowned(
                    fs = fs,
                    backend = remote.backend,
                    path = path,
                    isFinished = { jobId ->
                        runCatching {
                            rpc("job/status", mapOf("jobid" to jobId)).optBoolean("finished")
                        }.getOrDefault(false)
                    },
                    delete = { rpc("operations/deletefile", mapOf("fs" to fs, "remote" to path)) },
                )
            }.onSuccess { deleted ->
                if (deleted) {
                    removed++
                    bytes += e.optLong("Size")
                }
            }
        }
        if (removed > 0) {
            AppLogger.info(
                TAG,
                "[Rclone] swept $removed abandoned .$PARTIAL_SUFFIX upload(s) from " +
                    "'${remote.name}', freeing $bytes bytes"
            )
        }
    }

    /**
     * Delete one package from a remote. Mirrors iOS `RcloneTransfer.deletePackage`.
     *
     * Throws on failure so the caller can report which destination refused —
     * "deleted from 2 of 3 servers" is only useful if the third can be named.
     */
    fun deletePackage(remote: RcloneRemoteStore.Remote, packageName: String) {
        rpc(
            "operations/deletefile",
            mapOf("fs" to remote.fsSpec, "remote" to remote.join(packageName)),
        )
        AppLogger.info(TAG, "[Rclone] deleted $packageName from ${remote.name}")
    }

    /**
     * Delete a listed package, whole or legacy-chunked.
     *
     * A `.minis-parts/<id>/` upload is a DIRECTORY, and `deletefile` on it
     * does nothing while still reporting success — the UI would show the
     * package gone and a refresh would bring it straight back. iOS never hits
     * this because it dropped chunking before the delete path existed; Android
     * still lists those packages for backward compatibility, so it has to be
     * able to remove them too.
     */
    fun deletePackage(remote: RcloneRemoteStore.Remote, pkg: RemotePackage) {
        if (!pkg.isChunked) {
            deletePackage(remote, pkg.displayName)
            return
        }
        rpc("operations/purge", mapOf("fs" to remote.fsSpec, "remote" to pkg.key))
        AppLogger.info(
            TAG,
            "[Rclone] purged legacy parts dir ${pkg.key} (${pkg.partCount} parts) from ${remote.name}",
        )
    }

    /** Size of a remote object, or throws if it does not exist. */
    private fun remoteSize(fs: String, path: String): Long {
        val item = rpc("operations/stat", mapOf("fs" to fs, "remote" to path))
            .optJSONObject("item")
            ?: throw UploadException("Uploaded file not found on the server.")
        return item.optLong("Size", -1L)
    }

    /**
     * Progress for the UI, never past the file's own size.
     *
     * `core/stats` can include bookkeeping beyond the payload, and a bar that
     * overshoots reads as a bug even when the transfer is fine. An unknown
     * total (a legacy parts directory whose size could not be summed) is
     * reported as the bytes moved so far rather than as a fraction of zero.
     */
    private fun progressOf(moved: Long, total: Long, speed: Double): Progress =
        Progress(if (total > 0) minOf(moved, total) else moved, total, speed)

    // MARK: - Reading back

    /** A backup found on a remote — a whole file, or a legacy set of parts. */
    data class RemotePackage(
        /** Path used to fetch it: the file, or the legacy parts directory. */
        val key: String,
        val displayName: String,
        val size: Long,
        val modified: Long?,
        /**
         * >1 only for a `.minis-parts` upload written by an older build.
         * Uploads produced by this class are always 1.
         */
        val partCount: Int,
    ) {
        val isChunked: Boolean get() = partCount > 1
    }

    /**
     * [T-android-restore-browse] One entry in a directory listing — a folder to
     * descend into, or a package to restore from.
     */
    data class RemoteEntry(
        val path: String,
        val name: String,
        val isDirectory: Boolean,
        val size: Long,
        val modified: Long?,
    )

    /**
     * List ONE directory level on a remote. Mirrors iOS `listDirectory`.
     *
     * Level-by-level rather than one recursive sweep: a NAS with a deep tree
     * (or one shared root holding far more than backups) made a single
     * exhaustive listing slow enough to look hung, and it surfaced folders the
     * user had no interest in. This asks only for what is being looked at.
     *
     * Dotfiles are skipped — that hides `.minis-parts` scratch and the
     * `.partial` upload objects, neither of which is something to restore from
     * by hand.
     */
    fun listDirectory(remote: RcloneRemoteStore.Remote, path: String): List<RemoteEntry> {
        val cleaned = path.trim('/')
        val listing = rpc(
            "operations/list", mapOf("fs" to remote.fsSpec, "remote" to cleaned),
        ).optJSONArray("list")
        val dirs = mutableListOf<RemoteEntry>()
        val files = mutableListOf<RemoteEntry>()
        for (i in 0 until (listing?.length() ?: 0)) {
            val e = listing?.optJSONObject(i) ?: continue
            val name = e.optString("Name")
            if (name.isEmpty() || name.startsWith(".")) continue
            val isDir = e.optBoolean("IsDir")
            val entry = RemoteEntry(
                path = if (cleaned.isEmpty()) name else "$cleaned/$name",
                name = name,
                isDirectory = isDir,
                size = e.optLong("Size"),
                modified = parseTime(e.optString("ModTime")),
            )
            if (isDir) dirs.add(entry)
            else if (name.endsWith(".${BackupFormat.FILE_EXTENSION}")) files.add(entry)
        }
        // Folders first and alphabetical, which is how a file browser reads;
        // packages newest-first, which is the order someone restoring wants.
        return dirs.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name } ) +
            files.sortedByDescending { it.modified ?: 0L }
    }

    /**
     * Everything restorable in [remote]: whole `.minisbak` packages, plus any
     * chunked upload a PREVIOUS build left behind.
     *
     * In-flight scratch files never show up here: they are named
     * `<package>.minisbak.partial`, and the filter below requires the name to
     * END in `.minisbak`.
     */
    fun listPackages(remote: RcloneRemoteStore.Remote): List<RemotePackage> {
        val found = mutableListOf<RemotePackage>()

        val root = rpc(
            "operations/list", mapOf("fs" to remote.fsSpec, "remote" to remote.listRoot)
        ).optJSONArray("list")
        for (i in 0 until (root?.length() ?: 0)) {
            val e = root?.optJSONObject(i) ?: continue
            val name = e.optString("Name")
            if (e.optBoolean("IsDir") || !name.endsWith(".${BackupFormat.FILE_EXTENSION}")) continue
            found.add(
                RemotePackage(
                    key = remote.join(name),
                    displayName = name,
                    size = e.optLong("Size"),
                    modified = parseTime(e.optString("ModTime")),
                    partCount = 1,
                )
            )
        }

        // BACKWARD COMPATIBILITY ONLY. Nothing writes `.minis-parts` any more,
        // but a package uploaded in fragments by an older build must stay
        // restorable, so the directory is still discovered and surfaced in the
        // same list as whole packages.
        val partsRoot = remote.join(PARTS_DIR)
        val dirs = runCatching {
            rpc("operations/list", mapOf("fs" to remote.fsSpec, "remote" to partsRoot))
                .optJSONArray("list")
        }.getOrNull()
        for (i in 0 until (dirs?.length() ?: 0)) {
            val d = dirs?.optJSONObject(i) ?: continue
            if (!d.optBoolean("IsDir")) continue
            val backupId = d.optString("Name")
            val dir = "$partsRoot/$backupId"
            val parts = runCatching {
                rpc("operations/list", mapOf("fs" to remote.fsSpec, "remote" to dir))
                    .optJSONArray("list")
            }.getOrNull() ?: continue
            if (parts.length() == 0) continue
            var total = 0L
            for (j in 0 until parts.length()) total += parts.optJSONObject(j)?.optLong("Size") ?: 0
            found.add(
                RemotePackage(
                    key = dir,
                    displayName = backupId,
                    size = total,
                    modified = parseTime(parts.optJSONObject(0)?.optString("ModTime")),
                    partCount = parts.length(),
                )
            )
        }
        return found.sortedByDescending { it.modified ?: 0 }
    }

    /**
     * Fetch a package to a local file, reassembling it when it is a legacy
     * chunked upload.
     *
     * Parts are concatenated in NAME order, which is why they were written as
     * zero-padded `%06d` — lexical order then equals numeric order, and a
     * missing part shows up as a gap rather than silently shifting everything
     * after it. A short count is refused outright: half a ZIP would fail later
     * as "corrupt archive", which is a much worse thing to hand a user
     * restoring on a new device.
     */
    /**
     * Fetch a single-file package, cancellably, reporting speed.
     *
     * Runs the copy as an ASYNC rclone job rather than a blocking call. That is
     * what makes Cancel work at all: a blocking `operations/copyfile` owns its
     * thread inside Go until the whole file has landed, so there is nothing to
     * interrupt from Kotlin. `_async` returns a jobid immediately, and
     * `job/stop` with that id aborts the transfer for real.
     *
     * `_group` scopes the byte counter to this job, so progress is not skewed
     * by anything else transferring at the same time.
     */
    private fun downloadWholeFile(
        pkg: RemotePackage,
        remote: RcloneRemoteStore.Remote,
        destination: File,
        cancelFlag: CancelFlag?,
        onProgress: ((Progress) -> Unit)?,
    ) {
        val fs = remote.fsSpec
        val dstFs = destination.parentFile?.absolutePath ?: ""
        val group = "restore-${java.util.UUID.randomUUID()}"
        val started = rpc(
            "operations/copyfile",
            mapOf(
                "srcFs" to fs, "srcRemote" to pkg.key,
                "dstFs" to dstFs, "dstRemote" to destination.name,
                "_async" to true, "_group" to group,
            ),
        )
        val jobId = started.optInt("jobid", -1)
        if (jobId < 0) {
            // [Wave 3.1] Same rule as the upload path: a blocking download
            // cannot be cancelled, so Cancel would be ignored until the last
            // byte. Fail with a clear reason instead of silently starting one.
            throw UploadException(
                "The server did not accept the download as a background job, " +
                    "so it cannot be cancelled safely. Nothing was downloaded."
            )
        }

        try {
            val outcome = RcloneJob.await(
                jobId = jobId,
                group = group,
                isCancelled = { cancelFlag?.isCancelled() == true },
                rpc = rpc,
                totalBytes = pkg.size,
                timeoutMs = JOB_TIMEOUT_MS,
                stallTimeoutMs = JOB_STALL_TIMEOUT_MS,
                onProgress = { moved, total, speed ->
                    onProgress?.invoke(progressOf(moved, total, speed))
                },
                pollIntervalMs = POLL_INTERVAL_MS,
                now = clock,
                sleep = sleep,
            )
            // Checked before cancellation/timeout for the same reason as the
            // upload: an unconfirmed job may still be writing the file.
            if (outcome.unconfirmed) {
                throw unconfirmedJob(jobId, "download", remote, destination.name)
            }
            if (outcome.cancelled) throw CancelledException()
            if (outcome.timedOut) {
                throw UploadException(
                    "The download stopped responding for too long and was cancelled.",
                )
            }
            outcome.error?.let { throw UploadException(it) }
            verifyDownload(pkg, destination, onProgress)
        } catch (e: Throwable) {
            // RcloneJob.await never returns while the job is running — its
            // finally stops the job and waits even when a progress callback
            // throws. Only then is the local partial file safe to delete, and
            // a cancelled or failed download must leave nothing behind for the
            // restore step to mistake for a package.
            if (e is JobUnconfirmedException) throw e
            val stopped = runCatching {
                RcloneJob.stopAndAwait(jobId, rpc, POLL_INTERVAL_MS, now = clock, sleep = sleep)
            }.getOrDefault(false)
            if (!stopped) {
                // The transfer may still be writing the local file: keep it and
                // report the job id rather than deleting a file in use.
                throw unconfirmedJob(jobId, "download", remote, destination.name, e)
            }
            destination.delete()
            throw e
        }
    }

    /**
     * The failure for a job rclone never confirmed stopped.
     *
     * [cause] is kept so the transfer's own reason is not lost, and the job id
     * is in the message so a report names the transfer that may still run.
     * Nothing here deletes [scratch]: that is the whole point.
     */
    private fun unconfirmedJob(
        jobId: Int,
        action: String,
        remote: RcloneRemoteStore.Remote,
        scratch: String,
        cause: Throwable? = null,
    ): JobUnconfirmedException {
        AppLogger.error(
            TAG,
            "[Rclone] $action job $jobId never reported finished; keeping '$scratch' " +
                "on '${remote.name}'",
        )
        val reason = cause?.message?.takeIf { it.isNotBlank() }?.let { " Last error: $it" } ?: ""
        return JobUnconfirmedException(
            jobId,
            "The $action with '${remote.name}' could not be confirmed stopped " +
                "(rclone job $jobId never reported finished). The file it was writing was " +
                "left in place because the transfer may still be running.$reason",
            cause,
        )
    }

    /**
     * Size check, the same rule as upload in the other direction: a short
     * package would otherwise fail later as a corrupt archive, which is a far
     * worse message to hand someone restoring a new device.
     */
    private fun verifyDownload(
        pkg: RemotePackage,
        destination: File,
        onProgress: ((Progress) -> Unit)?,
    ) {
        val local = destination.length()
        if (pkg.size > 0 && local != pkg.size) {
            destination.delete()
            throw UploadException(
                "Download verification failed: got $local bytes but the backup is ${pkg.size} bytes.",
            )
        }
        onProgress?.invoke(Progress(pkg.size, pkg.size))
        AppLogger.info(TAG, "[Rclone] downloaded ${pkg.displayName} ($local bytes, verified)")
    }

    fun download(
        pkg: RemotePackage,
        remote: RcloneRemoteStore.Remote,
        destination: File,
        cancelFlag: CancelFlag? = null,
        onProgress: ((Progress) -> Unit)? = null,
    ) {
        destination.delete()
        destination.parentFile?.mkdirs()

        if (!pkg.isChunked) {
            downloadWholeFile(pkg, remote, destination, cancelFlag, onProgress)
            if (cancelFlag?.isCancelled() == true) {
                destination.delete()
                throw CancelledException()
            }
            return
        }

        checkLegacyDownloadNotCancelled { cancelFlag?.isCancelled() == true }
        val listing = rpc(
            "operations/list", mapOf("fs" to remote.fsSpec, "remote" to pkg.key)
        ).optJSONArray("list")
        checkLegacyDownloadNotCancelled { cancelFlag?.isCancelled() == true }
        val names = (0 until (listing?.length() ?: 0))
            .mapNotNull { listing?.optJSONObject(it)?.optString("Name") }
            .filter { it.isNotEmpty() }
            .sorted()
        if (names.size != pkg.partCount) {
            throw UploadException(
                "Expected ${pkg.partCount} parts but found ${names.size} — the upload is incomplete."
            )
        }

        val scratch = File(context.cacheDir, "minis-dl-${java.util.UUID.randomUUID()}")
        LegacyChunkedDownload.reassemble(
            names = names,
            expectedBytes = pkg.size,
            destination = destination,
            scratch = scratch,
            isCancelled = { cancelFlag?.isCancelled() == true },
            onProgress = onProgress,
        ) { name, partDirectory ->
            rpc(
                "operations/copyfile",
                mapOf(
                    "srcFs" to remote.fsSpec, "srcRemote" to "${pkg.key}/$name",
                    "dstFs" to partDirectory.absolutePath, "dstRemote" to name,
                ),
            )
        }
        AppLogger.info(TAG, "[Rclone] reassembled ${names.size} legacy part(s) -> ${destination.name}")
    }

    private fun parseTime(s: String?): Long? {
        if (s.isNullOrEmpty()) return null
        for (pattern in TIME_PATTERNS) {
            runCatching {
                val f = SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                return f.parse(s)?.time
            }
        }
        return null
    }

    companion object {
        private const val TAG = "Rclone"

        /** 250ms, not 500: Cancel is user-facing and the poll interval is the
         *  floor on how long it appears to hang. */
        private const val POLL_INTERVAL_MS = 250L

        /**
         * Ceiling on how long ONE async transfer may take in total.
         *
         * Generous on purpose: a multi-gigabyte package over a slow home link
         * is a legitimate hour-long upload, and cutting it short would turn a
         * working backup into a failure. It exists only so a job that never
         * reports `finished` cannot hang the screen forever.
         */
        private const val JOB_TIMEOUT_MS = 6 * 60 * 60 * 1000L

        /**
         * Ceiling on how long a job may report "not finished" with NO bytes
         * moving. rclone's own IO timeout (45s, one retry) normally fails a
         * dead link first; this is the backstop for a job that is wedged in a
         * way rclone does not notice.
         */
        private const val JOB_STALL_TIMEOUT_MS = 5 * 60 * 1000L

        /**
         * Scratch suffix for an in-flight upload. Deliberately not dot-prefixed
         * — see the note in [upload].
         */
        const val PARTIAL_SUFFIX = "partial"

        /**
         * Legacy chunked-upload directory. READ-ONLY: retained so packages an
         * older build uploaded in fragments stay restorable. Nothing writes it.
         */
        const val PARTS_DIR = ".minis-parts"

        private val TIME_PATTERNS = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSSSSSSSSXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
        )
    }
}

/** Shared legacy reassembly core; isolated so cancellation/cleanup is unit-testable without rclone. */
internal object LegacyChunkedDownload {
    fun reassemble(
        names: List<String>,
        expectedBytes: Long,
        destination: File,
        scratch: File,
        isCancelled: () -> Boolean,
        onProgress: ((RcloneChunkedUpload.Progress) -> Unit)?,
        fetchPart: (String, File) -> Unit,
    ) {
        val staged = File(
            destination.parentFile,
            ".${destination.name}.partial-${java.util.UUID.randomUUID()}",
        )
        destination.delete()
        scratch.mkdirs()
        try {
            checkLegacyDownloadNotCancelled(isCancelled)
            staged.outputStream().buffered().use { out ->
                var written = 0L
                for (name in names) {
                    checkLegacyDownloadNotCancelled(isCancelled)
                    require(name.isNotEmpty() && name != "." && name != ".." &&
                        '/' !in name && '\\' !in name) { "Invalid legacy backup part name." }
                    fetchPart(name, scratch)
                    // A synchronous RPC cannot be stopped mid-call; observe the
                    // request immediately when it returns, before reading it.
                    checkLegacyDownloadNotCancelled(isCancelled)
                    val local = File(scratch, name)
                    if (!local.isFile) throw RcloneChunkedUpload.UploadException(
                        "Downloaded backup part is missing: $name",
                    )
                    local.inputStream().buffered().use { it.copyTo(out) }
                    written += local.length()
                    local.delete()
                    checkLegacyDownloadNotCancelled(isCancelled)
                    onProgress?.invoke(RcloneChunkedUpload.Progress(written, expectedBytes))
                }
            }
            checkLegacyDownloadNotCancelled(isCancelled)
            val actual = staged.length()
            if (expectedBytes > 0 && actual != expectedBytes) {
                throw RcloneChunkedUpload.UploadException(
                    "Download verification failed: got $actual bytes but the backup is $expectedBytes bytes.",
                )
            }
            if (!staged.renameTo(destination)) {
                throw RcloneChunkedUpload.UploadException("Could not finalise the downloaded backup.")
            }
        } catch (e: Throwable) {
            staged.delete()
            destination.delete()
            throw e
        } finally {
            scratch.deleteRecursively()
        }
    }
}

private fun checkLegacyDownloadNotCancelled(isCancelled: () -> Boolean) {
    if (isCancelled()) throw RcloneChunkedUpload.CancelledException()
}

internal fun throwIfUploadCancelled(isCancelled: () -> Boolean) {
    if (isCancelled()) throw RcloneChunkedUpload.CancelledException()
}
