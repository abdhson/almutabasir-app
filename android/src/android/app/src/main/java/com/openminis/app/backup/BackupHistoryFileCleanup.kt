package com.openminis.app.backup

import android.content.Context
import com.openminis.app.backup.remote.RcloneChunkedUpload
import com.openminis.app.backup.remote.RcloneRemoteStore
import com.openminis.app.logging.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * App-process-scoped best-effort deletion for the history screen's remote files.
 * A pop of the screen cannot cancel this job. Remote deletes are not transactional:
 * every completed destination is checkpointed, and failed destinations remain
 * pending so the operation can be retried without pretending earlier deletes rolled back.
 */
internal object BackupHistoryFileCleanup {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeIds = ConcurrentHashMap.newKeySet<String>()

    fun start(context: Context, id: String) {
        val appContext = context.applicationContext
        val history = BackupHistory.get(appContext)
        val original = history.records().firstOrNull { it.id == id } ?: return
        if (!original.canBeRemoved || !activeIds.add(id)) return

        val pending = original.fileCleanupPending.ifEmpty {
            original.destinations.filter { it.succeeded }.map { it.name }.distinct()
        }
        if (pending.isEmpty()) {
            history.remove(id)
            activeIds.remove(id)
            return
        }
        val packageName = original.packageName
        if (packageName.isNullOrEmpty()) {
            history.upsert(
                original.copy(errorMessage = "Cannot delete remote files: package name is unavailable.")
                    .appendCleanupLog(
                        "Remote files were not deleted because this record has no package name; the record was retained.",
                        true,
                    ),
            )
            activeIds.remove(id)
            return
        }

        var current = original.copy(
            fileCleanupPending = pending,
            fileCleanupRunning = true,
            errorMessage = null,
        ).appendCleanupLog("Remote package cleanup started for ${pending.size} destination(s).", false)
        history.upsert(current)

        scope.launch {
            fun checkpoint(message: String, problem: Boolean, remaining: List<String> = current.fileCleanupPending) {
                current = current.copy(
                    fileCleanupPending = remaining,
                    log = current.log + BackupHistory.LogEntry(System.currentTimeMillis(), message, problem),
                )
                history.upsert(current)
            }

            try {
                // [Wave 3] Deletion takes the shared backup lock: a restore may be
                // reading the very package this loop is about to remove, and a
                // resumed export may be reusing the same history record. Waiting
                // for it to finish is the only ordering that cannot delete a
                // package out from under an in-flight read.
                BackupActivityLock.withActivity(BackupActivityLock.Activity.CLEANUP) {
                    val store = RcloneRemoteStore(appContext)
                    val syncError = try {
                        store.syncToRclone()
                        null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        e
                    }
                    if (syncError != null) {
                        checkpoint(
                            "Could not connect to destinations for remote cleanup: ${syncError.message ?: "error"}.",
                            true,
                        )
                    } else {
                        val uploader = RcloneChunkedUpload(appContext)
                        for (name in current.fileCleanupPending.toList()) {
                            val remote = store.remotes.firstOrNull { it.name == name }
                            if (remote == null) {
                                checkpoint("Could not delete from '$name': destination is not configured; pending for retry.", true)
                                continue
                            }
                            try {
                                uploader.deletePackage(remote, packageName)
                                checkpoint("Deleted '$packageName' from '$name'.", false, current.fileCleanupPending - name)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                AppLogger.error(TAG, "[Backup] deleting '$packageName' from '$name' failed: ${e.message}")
                                checkpoint("Deletion from '$name' failed: ${e.message ?: "remote error"}; pending for retry.", true)
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                current = current.copy(fileCleanupRunning = false).appendCleanupLog(
                    "Remote cleanup was interrupted; pending destinations can be retried.", true,
                )
                history.upsert(current)
                throw e
            } catch (e: Exception) {
                AppLogger.error(TAG, "[Backup] remote cleanup failed: ${e.message}")
                checkpoint("Remote cleanup stopped: ${e.message ?: "remote error"}; pending destinations can be retried.", true)
            } finally {
                activeIds.remove(id)
            }

            current = current.copy(
                fileCleanupRunning = false,
                errorMessage = if (current.fileCleanupPending.isNotEmpty()) {
                    "Remote cleanup incomplete; remaining destinations are listed for retry."
                } else null,
            )
            history.upsert(current)
            if (current.fileCleanupPending.isEmpty()) history.remove(id)
        }
    }

    private fun BackupHistory.Record.appendCleanupLog(message: String, problem: Boolean) = copy(
        log = log + BackupHistory.LogEntry(System.currentTimeMillis(), message, problem),
    )

    private const val TAG = "BackupHistoryCleanup"
}
