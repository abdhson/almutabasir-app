package com.openminis.app.backup.remote

import com.openminis.app.logging.AppLogger
import org.json.JSONObject

/**
 * Waits on an rclone `_async` job and guarantees it is not left running.
 *
 * ## Why a job at all
 *
 * A blocking `operations/copyfile` owns its thread inside Go until the whole
 * file has landed, so nothing on the Kotlin side can interrupt it: Cancel is
 * only observed after the transfer finishes, which is the same as not working.
 * `_async` returns a job id immediately and `job/stop` aborts the transfer for
 * real. The cost is that the caller now owns a lifecycle — poll, stop, wait,
 * clean up — and getting that wrong strands a transfer that keeps writing into
 * a file the caller is about to delete.
 *
 * ## What this enforces
 *
 * 1. **A stop is always followed by a wait.** [await] does not return while the
 *    job is still running: if it exits through an exception (a progress
 *    callback that throws, a cancelled coroutine) the `finally` requests the
 *    stop and polls until rclone reports the job finished. Callers may delete
 *    their scratch files only once that confirmation arrived — point 4 is the
 *    case where it did not.
 * 2. **Waiting is bounded.** A job that never reports `finished` — a dead
 *    backend, a wedged connection, a status call that keeps failing — would
 *    otherwise hang the restore forever. Two budgets apply: a total one, and a
 *    stall one measured since bytes last moved. Either fires `job/stop` and
 *    gives the job a short grace period to acknowledge.
 * 3. **Cancel wins over progress.** Once [isCancelled] turns true the job is
 *    stopped on that same poll, not after the next one.
 * 4. **A stop that is never acknowledged is a FAILURE, not a completion.**
 *    `job/stop` only asks; rclone confirms through `finished=true`. If the
 *    grace period runs out without that confirmation the job may still be
 *    writing, so [Outcome.unconfirmed] is set and every caller must treat the
 *    scratch file as in use — deleting it then either fails or, worse, is
 *    recreated by the transfer's next chunk.
 */
internal object RcloneJob {

    private const val TAG = "Rclone"

    /** 250ms: the poll interval is the floor on how long Cancel appears to hang. */
    const val DEFAULT_POLL_MS = 250L

    /** How long a stopped job gets to report `finished` before the caller gives up. */
    const val DEFAULT_STOP_GRACE_MS = 30_000L

    /** EMA weight for the derived transfer rate. */
    private const val RATE_ALPHA = 0.3

    data class Outcome(
        val movedBytes: Long = 0,
        val speed: Double = 0.0,
        val cancelled: Boolean = false,
        val error: String? = null,
        val timedOut: Boolean = false,
        /** True only when rclone itself reported `finished=true`. */
        val finished: Boolean = false,
        /**
         * True when rclone never confirmed the job ended, even after
         * `job/stop` and the grace period. The job may still be writing its
         * destination: the caller must NOT delete any file it was writing, and
         * must surface a failure instead of reporting a clean stop.
         */
        val unconfirmed: Boolean = false,
    )

    /**
     * Poll [jobId] until it finishes, is cancelled, or runs out of time.
     *
     * @param group the `_group` the job was started with, so progress counts
     *   only this transfer instead of every byte the process has ever moved.
     * @param timeoutMs absolute ceiling for the whole wait.
     * @param stallTimeoutMs ceiling for "no bytes moved and still not finished".
     */
    fun await(
        jobId: Int,
        group: String?,
        isCancelled: () -> Boolean,
        rpc: (String, Map<String, Any?>) -> JSONObject,
        totalBytes: Long = 0,
        timeoutMs: Long,
        stallTimeoutMs: Long,
        onProgress: ((moved: Long, total: Long, speed: Double) -> Unit)? = null,
        pollIntervalMs: Long = DEFAULT_POLL_MS,
        stopGraceMs: Long = DEFAULT_STOP_GRACE_MS,
        now: () -> Long = System::currentTimeMillis,
        sleep: (Long) -> Unit = { Thread.sleep(it) },
    ): Outcome {
        val startedAt = now()
        var lastTick = startedAt
        var lastProgressAt = startedAt
        var lastBytes = 0L
        var smoothed: Double? = null
        var cancelled = false
        var stopAt: Long? = null
        var finished = false
        var unconfirmed = false
        var error: String? = null
        var timedOut = false

        fun requestStop() {
            if (stopAt != null) return
            stopAt = now()
            runCatching { rpc("job/stop", mapOf("jobid" to jobId)) }
                .onFailure { AppLogger.warning(TAG, "[Rclone] job/stop $jobId failed: ${it.message}") }
        }

        try {
            while (true) {
                sleep(pollIntervalMs)

                if (!cancelled && isCancelled()) {
                    cancelled = true
                    requestStop()
                }

                val status = runCatching { rpc("job/status", mapOf("jobid" to jobId)) }.getOrNull()
                if (status?.optBoolean("finished") == true) {
                    finished = true
                    error = status.optString("error").takeIf { it.isNotEmpty() }
                    break
                }

                val nowMs = now()
                val stats = runCatching {
                    rpc("core/stats", if (group != null) mapOf("group" to group) else emptyMap())
                }.getOrNull()
                val moved = (stats?.optLong("bytes") ?: 0L).coerceAtLeast(0L)
                val elapsed = (nowMs - lastTick) / 1000.0
                val reported = stats?.optDouble("speed", 0.0) ?: 0.0
                if (reported > 0) {
                    // rclone already averages over the transfer; prefer its number.
                    smoothed = reported
                } else if (elapsed > 0 && moved >= lastBytes) {
                    val instant = (moved - lastBytes) / elapsed
                    smoothed = smoothed?.let { it * (1 - RATE_ALPHA) + instant * RATE_ALPHA } ?: instant
                }
                if (moved > lastBytes) lastProgressAt = nowMs
                lastBytes = moved
                lastTick = nowMs
                onProgress?.invoke(moved, totalBytes, smoothed ?: 0.0)

                val stoppedAt = stopAt
                if (stoppedAt == null) {
                    if (nowMs - startedAt >= timeoutMs) {
                        timedOut = true
                        requestStop()
                    } else if (nowMs - lastProgressAt >= stallTimeoutMs) {
                        timedOut = true
                        requestStop()
                    }
                } else if (nowMs - stoppedAt >= stopGraceMs) {
                    // The job never acknowledged the stop. Leave the loop; the
                    // finally below asks once more and the caller cleans up.
                    AppLogger.warning(TAG, "[Rclone] job $jobId did not stop within ${stopGraceMs}ms")
                    break
                }
            }
        } finally {
            if (!finished) {
                requestStop()
                if (awaitFinished(jobId, rpc, now, sleep, pollIntervalMs, stopGraceMs)) {
                    finished = true
                } else {
                    // Never claim a stop we cannot prove. The caller still owns
                    // a job id whose transfer may be running, and the file it
                    // writes is not the caller's to delete.
                    unconfirmed = true
                    AppLogger.error(
                        TAG,
                        "[Rclone] job $jobId did not report finished after job/stop; " +
                            "the transfer may still be running",
                    )
                }
            }
        }

        return Outcome(
            movedBytes = lastBytes,
            speed = smoothed ?: 0.0,
            cancelled = cancelled,
            error = error,
            timedOut = timedOut,
            finished = finished,
            unconfirmed = unconfirmed,
        )
    }

    /**
     * Stop [jobId] and wait, bounded, for rclone to confirm it is done.
     *
     * Used by callers that hold a job id outside [await] — the cleanup path
     * must not delete a file a live transfer is still writing.
     *
     * @return true ONLY when rclone reported `finished=true`. False means the
     *   job is still unconfirmed: keep whatever it writes and report the id.
     */
    fun stopAndAwait(
        jobId: Int,
        rpc: (String, Map<String, Any?>) -> JSONObject,
        pollIntervalMs: Long = DEFAULT_POLL_MS,
        stopGraceMs: Long = DEFAULT_STOP_GRACE_MS,
        now: () -> Long = System::currentTimeMillis,
        sleep: (Long) -> Unit = { Thread.sleep(it) },
    ): Boolean {
        runCatching { rpc("job/stop", mapOf("jobid" to jobId)) }
            .onFailure { AppLogger.warning(TAG, "[Rclone] job/stop $jobId failed: ${it.message}") }
        return awaitFinished(jobId, rpc, now, sleep, pollIntervalMs, stopGraceMs)
    }

    /** True once rclone reports [jobId] finished, or false when the grace ran out. */
    private fun awaitFinished(
        jobId: Int,
        rpc: (String, Map<String, Any?>) -> JSONObject,
        now: () -> Long,
        sleep: (Long) -> Unit,
        pollIntervalMs: Long,
        graceMs: Long,
    ): Boolean {
        val deadline = now() + graceMs
        while (now() < deadline) {
            sleep(pollIntervalMs)
            val status = runCatching { rpc("job/status", mapOf("jobid" to jobId)) }.getOrNull()
            if (status?.optBoolean("finished") == true) return true
        }
        return false
    }
}
