package com.openminis.app.backup

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The single process-wide gate every backup activity passes through.
 *
 * Wave 2 gave `BackupExporter` and `BackupImporter` a `Mutex` each. Two mutexes
 * do not exclude each other: an export and a restore could run at the same
 * time, and they share almost every destination they touch — the same staging
 * tree under `filesDir/backup-resume`, the same `minis-sessions/<id>` file
 * trees, the same provider config and env-var store. An export that copies a
 * session directory while a restore rewrites it produces a package whose index
 * and blobs disagree, and no rollback can describe that state.
 *
 * This is the Android counterpart of iOS's `BackupActivityLock` (review I3),
 * and it is deliberately the ONLY mutex of its kind: a second one reintroduces
 * exactly the hole it exists to close.
 *
 * Deletion is included, not exempt. `BackupHistoryFileCleanup` and the
 * destination browser's delete both remove remote packages that a restore may
 * be reading from, and `discardInterrupted` deletes the staging tree a resumed
 * export is about to reuse. They take the lock as [Activity.CLEANUP].
 *
 * Reentrancy is deliberately NOT supported: no activity calls another
 * activity's entry point while holding the lock, and a nested call would
 * deadlock rather than corrupt — the loud failure is the correct one here.
 */
object BackupActivityLock {

    /** What holds the lock. Reported in logs and tests, never user-facing. */
    enum class Activity(val label: String) {
        EXPORT("export"),
        RESTORE("restore"),
        CLEANUP("cleanup"),
    }

    private val mutex = Mutex()

    @Volatile
    private var owner: Activity? = null

    /** The activity currently inside the lock, or null when it is free. */
    val current: Activity? get() = owner

    /** True while any backup activity holds the lock. */
    val isHeld: Boolean get() = mutex.isLocked

    /**
     * Run [block] with exclusive access to every backup destination.
     *
     * Suspends until the current holder finishes, then runs [block] and
     * releases the lock even when it throws or is cancelled.
     */
    suspend fun <T> withActivity(activity: Activity, block: suspend () -> T): T = mutex.withLock {
        owner = activity
        try {
            block()
        } finally {
            owner = null
        }
    }
}
