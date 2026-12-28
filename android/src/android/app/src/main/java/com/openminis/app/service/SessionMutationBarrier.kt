package com.openminis.app.service

/** Coordinates synchronous session-mutation claims with compaction snapshots. */
internal class SessionMutationBarrier {
    private val lock = Any()
    private var currentRevision = 0L
    private var activeCount = 0

    val revision: Long
        get() = synchronized(lock) { currentRevision }

    val activeSessionMutationCount: Int
        get() = synchronized(lock) { activeCount }

    /** Claim the barrier before changing visible or persisted session state. */
    fun beginMutation(): Long = synchronized(lock) {
        activeCount += 1
        currentRevision += 1
        currentRevision
    }

    /** Finish a claimed mutation only after its serialized DB/cache work ends. */
    fun finishMutation() = synchronized(lock) {
        check(activeCount > 0) { "No active session mutation to finish" }
        activeCount -= 1
        currentRevision += 1
    }

    /** Capture history atomically with respect to a mutation starting. */
    fun <T> snapshotIfIdle(capture: () -> T): Snapshot<T>? = synchronized(lock) {
        if (activeCount != 0) return@synchronized null
        val snapshotRevision = currentRevision
        val value = capture()
        if (activeCount != 0 || currentRevision != snapshotRevision) {
            null
        } else {
            Snapshot(snapshotRevision, value)
        }
    }

    /** A compact may commit only while the same revision remains idle. */
    fun isIdleAndCurrent(snapshotRevision: Long): Boolean = synchronized(lock) {
        activeCount == 0 && currentRevision == snapshotRevision
    }

    /** Used by a mutation that owns the active count (e.g. compact revert). */
    fun isRevisionCurrent(expectedRevision: Long): Boolean = synchronized(lock) {
        currentRevision == expectedRevision
    }

    data class Snapshot<T>(val revision: Long, val value: T)
}
