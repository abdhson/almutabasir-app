package com.openminis.app.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import java.util.LinkedList
import java.util.UUID
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume

/**
 * Limits concurrent agent loop sessions to [MAX_CONCURRENT]. Excess sessions wait
 * FIFO, with an owner token so a late finally block cannot release a newer turn
 * that happens to use the same session id.
 */
object SessionConcurrencyManager {
    const val MAX_CONCURRENT = 5

    /** [T-STALL-DIAG] Heartbeat cadence while a turn is blocked on a slot. */
    private const val SLOT_WAIT_WARN_MS = 10_000L
    /** Safety valve: no cancelled or stale waiter may remain suspended forever. */
    private const val SLOT_WAIT_TIMEOUT_MS = 120_000L

    private val _runningSessions = MutableStateFlow<Set<String>>(emptySet())
    val runningSessions: StateFlow<Set<String>> = _runningSessions.asStateFlow()

    private val _suspendedSessions = MutableStateFlow<List<String>>(emptyList())
    val suspendedSessions: StateFlow<List<String>> = _suspendedSessions.asStateFlow()

    data class SlotOwner(val sessionId: String, val token: String = UUID.randomUUID().toString())
    private data class Waiter(val owner: SlotOwner, val continuation: Continuation<Unit>)

    private val waitQueue = LinkedList<Waiter>()
    private val activeOwners = LinkedHashMap<String, SlotOwner>()

    suspend fun acquireSlot(sessionId: String): SlotOwner {
        val owner = SlotOwner(sessionId)
        synchronized(this) {
            if (activeOwners.size < MAX_CONCURRENT) {
                activeOwners[owner.token] = owner
                _runningSessions.value = _runningSessions.value + sessionId
                println(
                    "[T-STALL-DIAG] slot ACQUIRED-fast sid=$sessionId token=${owner.token} " +
                        "running=${activeOwners.size}/$MAX_CONCURRENT " +
                        "holders=${_runningSessions.value.joinToString(",")}",
                )
                return owner
            }
        }

        val holdersAtWait = _runningSessions.value.toList()
        val waitStartMs = android.os.SystemClock.elapsedRealtime()
        println(
            "[T-STALL-DIAG] slot WAIT-BEGIN sid=$sessionId token=${owner.token} " +
                "running=${holdersAtWait.size}/$MAX_CONCURRENT " +
                "holders=${holdersAtWait.joinToString(",")} " +
                "queueDepth=${_suspendedSessions.value.size}",
        )
        val watchdog = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            var waited = 0L
            while (true) {
                kotlinx.coroutines.delay(SLOT_WAIT_WARN_MS)
                waited += SLOT_WAIT_WARN_MS
                println(
                    "[T-STALL-DIAG] slot STILL-WAITING sid=$sessionId token=${owner.token} waitedMs=$waited " +
                        "holders=${_runningSessions.value.joinToString(",")} " +
                        "queueDepth=${_suspendedSessions.value.size}",
                )
            }
        }

        try {
            withTimeout(SLOT_WAIT_TIMEOUT_MS) {
                suspendCancellableCoroutine { cont ->
                    synchronized(this@SessionConcurrencyManager) {
                        waitQueue.add(Waiter(owner, cont))
                        _suspendedSessions.value = _suspendedSessions.value + sessionId
                    }
                    cont.invokeOnCancellation {
                        synchronized(this@SessionConcurrencyManager) {
                            val removed = waitQueue.removeAll { it.owner.token == owner.token }
                            if (removed) {
                                _suspendedSessions.value = _suspendedSessions.value - sessionId
                            }
                        }
                    }
                }
            }
            return owner
        } catch (e: TimeoutCancellationException) {
            // A release may have raced the timeout and granted this owner. Never leak it.
            releaseSlot(owner)
            throw e
        } catch (e: CancellationException) {
            // Cancellation cleanup is handled by the continuation callback; this second
            // release is harmless and closes the grant-vs-cancel race.
            releaseSlot(owner)
            throw e
        } finally {
            watchdog.cancel()
            synchronized(this) {
                waitQueue.removeAll { it.owner.token == owner.token }
                _suspendedSessions.value = _suspendedSessions.value - sessionId
            }
            println(
                "[T-STALL-DIAG] slot WAIT-END sid=$sessionId token=${owner.token} " +
                    "waitedMs=${android.os.SystemClock.elapsedRealtime() - waitStartMs}",
            )
        }
    }

    fun diagSnapshot(): String = synchronized(this) {
        "running=${activeOwners.size}/$MAX_CONCURRENT " +
            "holders=${_runningSessions.value.joinToString(",")} " +
            "suspended=${_suspendedSessions.value.joinToString(",")}"
    }

    @Synchronized
    fun releaseSlot(owner: SlotOwner) {
        val held = activeOwners.remove(owner.token) ?: return
        if (activeOwners.values.none { it.sessionId == held.sessionId }) {
            _runningSessions.value = _runningSessions.value - held.sessionId
        }
        println(
            "[T-STALL-DIAG] slot RELEASED sid=${held.sessionId} token=${held.token} " +
                "running=${activeOwners.size}/$MAX_CONCURRENT " +
                "holders=${_runningSessions.value.joinToString(",")}",
        )

        val next = waitQueue.pollFirst() ?: return
        _suspendedSessions.value = _suspendedSessions.value - next.owner.sessionId
        activeOwners[next.owner.token] = next.owner
        _runningSessions.value = _runningSessions.value + next.owner.sessionId
        next.continuation.resume(Unit)
    }

    fun isSuspended(sessionId: String): Boolean = sessionId in _suspendedSessions.value
}
