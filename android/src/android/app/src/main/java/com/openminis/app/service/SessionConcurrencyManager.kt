package com.openminis.app.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import java.util.UUID

/**
 * Limits concurrent agent turns. A [TurnLease] is reserved synchronously at
 * the operation boundary and owns both preparation and streaming. Global slot
 * acquisition is FIFO and cancellation-safe; release is idempotent and scoped
 * to the lease token, never to a mutable session id.
 */
object SessionConcurrencyManager {
    const val MAX_CONCURRENT = 5
    private const val SLOT_WAIT_WARN_MS = 10_000L

    private val semaphore = Semaphore(MAX_CONCURRENT)
    private val lock = Any()
    private val leasesByToken = LinkedHashMap<String, TurnLease>()
    private val activeTokenBySession = HashMap<String, String>()
    private val waitingByToken = LinkedHashMap<String, String>()
    private val holdersByToken = LinkedHashMap<String, String>()
    private val legacyBySession = HashMap<String, TurnLease>()

    private val _runningSessions = MutableStateFlow<Set<String>>(emptySet())
    val runningSessions: StateFlow<Set<String>> = _runningSessions.asStateFlow()

    private val _suspendedSessions = MutableStateFlow<List<String>>(emptyList())
    val suspendedSessions: StateFlow<List<String>> = _suspendedSessions.asStateFlow()

    class TurnLease internal constructor(
        internal val token: String,
        sessionId: String,
        private val manager: SessionConcurrencyManager,
    ) {
        @Volatile var sessionId: String = sessionId
            private set
        private val released = CompletableDeferred<Unit>()

        suspend fun acquire() = manager.acquire(this)
        fun rebind(newSessionId: String) = manager.rebind(this, newSessionId)
        fun release() = manager.release(this)
        suspend fun awaitReleased() = released.await()

        internal fun setSessionId(value: String) { sessionId = value }
        internal fun markReleased() { released.complete(Unit) }
        val isReleased: Boolean get() = released.isCompleted
    }

    /** Reserve this session synchronously before any history/DB preparation. */
    fun reserveTurn(sessionId: String): TurnLease? {
        if (sessionId.isBlank()) return null
        synchronized(lock) {
            if (activeTokenBySession.containsKey(sessionId)) return null
            val lease = TurnLease(UUID.randomUUID().toString(), sessionId, this)
            leasesByToken[lease.token] = lease
            activeTokenBySession[sessionId] = lease.token
            return lease
        }
    }

    private suspend fun acquire(lease: TurnLease) {
        synchronized(lock) {
            check(leasesByToken[lease.token] === lease && !lease.isReleased) {
                "Cannot acquire a released or foreign turn lease"
            }
            check(lease.token !in holdersByToken && lease.token !in waitingByToken) {
                "Turn lease is already acquired or waiting"
            }
            waitingByToken[lease.token] = lease.sessionId
            publishStateLocked()
        }
        val waitStarted = System.nanoTime()
        var permitAcquired = false
        try {
            // kotlinx.coroutines.Semaphore is fair and removes cancelled waiters.
            semaphore.acquire()
            permitAcquired = true
            // A cancellation can arrive in the same turn that Semaphore grants
            // the permit. Do not publish a running lease for an already-cancelled
            // waiter; the catch below returns the permit in that case.
            currentCoroutineContext().ensureActive()
            synchronized(lock) {
                waitingByToken.remove(lease.token)
                if (lease.isReleased || leasesByToken[lease.token] !== lease) {
                    throw kotlinx.coroutines.CancellationException("Turn lease released while waiting")
                }
                holdersByToken[lease.token] = lease.sessionId
                permitAcquired = false // Ownership transfers to the holder map.
                publishStateLocked()
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            var removedHolder = false
            synchronized(lock) {
                waitingByToken.remove(lease.token)
                removedHolder = holdersByToken.remove(lease.token) != null
                publishStateLocked()
            }
            if (permitAcquired || removedHolder) semaphore.release()
            throw cancelled
        }
        println(
            "[T-STALL-DIAG] slot ACQUIRED token=${lease.token.take(8)} sid=${lease.sessionId} " +
                "waitedMs=${(System.nanoTime() - waitStarted) / 1_000_000} " + diagSnapshot(),
        )
    }

    private fun rebind(lease: TurnLease, newSessionId: String) {
        require(newSessionId.isNotBlank())
        synchronized(lock) {
            check(leasesByToken[lease.token] === lease && !lease.isReleased) {
                "Cannot rebind an inactive turn lease"
            }
            val conflictingToken = activeTokenBySession[newSessionId]
            check(conflictingToken == null || conflictingToken == lease.token) {
                "Session $newSessionId already has an active turn lease"
            }
            activeTokenBySession.remove(lease.sessionId, lease.token)
            activeTokenBySession[newSessionId] = lease.token
            lease.setSessionId(newSessionId)
            if (waitingByToken.containsKey(lease.token)) waitingByToken[lease.token] = newSessionId
            if (holdersByToken.containsKey(lease.token)) holdersByToken[lease.token] = newSessionId
            publishStateLocked()
        }
    }

    private fun release(lease: TurnLease) {
        var releasePermit = false
        synchronized(lock) {
            if (leasesByToken[lease.token] !== lease) return
            leasesByToken.remove(lease.token)
            activeTokenBySession.remove(lease.sessionId, lease.token)
            waitingByToken.remove(lease.token)
            releasePermit = holdersByToken.remove(lease.token) != null
            legacyBySession.remove(lease.sessionId, lease)
            lease.markReleased()
            publishStateLocked()
        }
        if (releasePermit) semaphore.release()
        println("[T-STALL-DIAG] slot RELEASED token=${lease.token.take(8)} sid=${lease.sessionId} held=$releasePermit ${diagSnapshot()}")
    }

    private fun publishStateLocked() {
        _runningSessions.value = holdersByToken.values.toSet()
        _suspendedSessions.value = waitingByToken.values.toList()
    }

    /** Snapshot for diagnostics before a turn attempts its global slot. */
    fun diagSnapshot(): String = synchronized(lock) {
        "running=${holdersByToken.size}/$MAX_CONCURRENT holders=${holdersByToken.values.joinToString(",")} " +
            "suspended=${waitingByToken.values.joinToString(",")}"
    }

    /** Compatibility bridge for call sites not yet migrated to explicit leases. */
    @Deprecated("Use reserveTurn() and TurnLease.acquire()/release()")
    suspend fun acquireSlot(sessionId: String) {
        val lease = synchronized(lock) { legacyBySession[sessionId] } ?: reserveTurn(sessionId)?.also {
            synchronized(lock) { legacyBySession[sessionId] = it }
        } ?: throw IllegalStateException("Session $sessionId already owns a turn lease")
        lease.acquire()
    }

    /** Compatibility bridge; an unowned session never releases a permit. */
    @Deprecated("Release the exact TurnLease")
    fun releaseSlot(sessionId: String) {
        val lease = synchronized(lock) { legacyBySession[sessionId] } ?: return
        lease.release()
    }

    fun isSuspended(sessionId: String): Boolean = synchronized(lock) {
        waitingByToken.values.any { it == sessionId }
    }
}
