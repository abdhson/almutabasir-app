package com.openminis.app.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private class LeaseTestScope {
    private val leases = mutableListOf<SessionConcurrencyManager.TurnLease>()

    fun lease(session: String): SessionConcurrencyManager.TurnLease =
        requireNotNull(SessionConcurrencyManager.reserveTurn(session)) { "failed to reserve $session" }
            .also(leases::add)

    fun releaseAll() {
        leases.asReversed().forEach { runCatching { it.release() } }
    }
}

/** Every test owns one cleanup scope, so an assertion failure cannot pollute the singleton. */
private suspend fun withLeases(block: suspend LeaseTestScope.() -> Unit) {
    val scope = LeaseTestScope()
    try {
        scope.block()
    } finally {
        scope.releaseAll()
    }
}

class SessionConcurrencyManagerTest {
    @Test
    fun reservationIsUniquePerSessionAndReleaseIsIdempotent() = runTest {
        withLeases {
            val first = lease("lease-unique-${System.nanoTime()}")
            assertNull(SessionConcurrencyManager.reserveTurn(first.sessionId))
            first.acquire()
            assertTrue(first.sessionId in SessionConcurrencyManager.runningSessions.value)
            first.release()
            first.release()
            first.awaitReleased()
            assertFalse(first.sessionId in SessionConcurrencyManager.runningSessions.value)
            val replacement = lease("${first.sessionId}-next")
            replacement.release()
        }
    }

    @Test
    fun waitersAreGrantedInFifoOrderAndOnlyUpToCapacity() = runTest {
        withLeases {
            val holders = (0 until SessionConcurrencyManager.MAX_CONCURRENT)
                .map { lease("fifo-hold-$it-${System.nanoTime()}") }
            holders.forEach { it.acquire() }
            assertEquals(SessionConcurrencyManager.MAX_CONCURRENT, SessionConcurrencyManager.runningSessions.value.size)

            val order = mutableListOf<Int>()
            val waiters = (0 until 3).map { lease("fifo-wait-$it-${System.nanoTime()}") }
            val jobs = waiters.mapIndexed { index, waiter ->
                launch {
                    waiter.acquire()
                    order += index
                    waiter.awaitReleased()
                }
            }
            runCurrent()
            assertEquals(3, SessionConcurrencyManager.suspendedSessions.value.size)
            holders.first().release()
            runCurrent()
            assertEquals(listOf(0), order)
            waiters[0].release()
            runCurrent()
            assertEquals(listOf(0, 1), order)
            waiters[1].release()
            runCurrent()
            assertEquals(listOf(0, 1, 2), order)
            waiters[2].release()
            runCurrent()
            holders.drop(1).forEach { it.release() }
            jobs.joinAll()
            assertTrue(SessionConcurrencyManager.runningSessions.value.isEmpty())
            assertTrue(SessionConcurrencyManager.suspendedSessions.value.isEmpty())
        }
    }

    @Test
    fun cancellingAQueuedLeaseRemovesOnlyThatToken() = runTest {
        withLeases {
            val holders = (0 until SessionConcurrencyManager.MAX_CONCURRENT)
                .map { lease("cancel-hold-$it-${System.nanoTime()}") }
            holders.forEach { it.acquire() }
            val cancelled = lease("cancel-wait-${System.nanoTime()}")
            val survivor = lease("cancel-survive-${System.nanoTime()}")
            val cancelledJob = launch { cancelled.acquire() }
            val survivorJob = launch { survivor.acquire(); survivor.awaitReleased() }
            runCurrent()
            assertTrue(SessionConcurrencyManager.isSuspended(cancelled.sessionId))
            assertTrue(SessionConcurrencyManager.isSuspended(survivor.sessionId))
            cancelledJob.cancelAndJoin()
            cancelled.release()
            runCurrent()
            assertFalse(SessionConcurrencyManager.isSuspended(cancelled.sessionId))
            holders.first().release()
            runCurrent()
            assertTrue(survivor.sessionId in SessionConcurrencyManager.runningSessions.value)
            survivor.release()
            runCurrent()
            holders.drop(1).forEach { it.release() }
            survivorJob.join()
            assertTrue(SessionConcurrencyManager.runningSessions.value.isEmpty())
            assertTrue(SessionConcurrencyManager.suspendedSessions.value.isEmpty())
        }
    }

    @Test
    fun releasingWhileWaitingDoesNotConsumeTheNextGrantedPermit() = runTest {
        withLeases {
            val holders = (0 until SessionConcurrencyManager.MAX_CONCURRENT)
                .map { lease("release-wait-hold-$it-${System.nanoTime()}") }
            holders.forEach { it.acquire() }
            val releasedWaiter = lease("released-waiter-${System.nanoTime()}")
            val nextWaiter = lease("next-waiter-${System.nanoTime()}")
            var releasedWaiterWasRejected = false
            var nextWaiterAcquired = false
            val releasedJob = launch {
                try {
                    releasedWaiter.acquire()
                    releasedWaiterWasRejected = false
                } catch (_: kotlinx.coroutines.CancellationException) {
                    releasedWaiterWasRejected = true
                }
            }
            val nextJob = launch {
                nextWaiter.acquire()
                nextWaiterAcquired = true
                nextWaiter.awaitReleased()
            }
            runCurrent()
            assertTrue(SessionConcurrencyManager.isSuspended(releasedWaiter.sessionId))
            assertTrue(SessionConcurrencyManager.isSuspended(nextWaiter.sessionId))

            releasedWaiter.release() // The coroutine is deliberately not cancelled.
            holders.first().release()
            runCurrent()
            releasedJob.join()
            assertTrue(releasedWaiterWasRejected)
            assertTrue(nextWaiterAcquired)
            assertTrue(nextWaiter.sessionId in SessionConcurrencyManager.runningSessions.value)
            nextWaiter.release()
            runCurrent()
            holders.drop(1).forEach { it.release() }
            nextJob.join()
            assertTrue(SessionConcurrencyManager.runningSessions.value.isEmpty())
            assertTrue(SessionConcurrencyManager.suspendedSessions.value.isEmpty())
        }
    }

    @Test
    fun failedRebindLeavesTheOldReservationAndSessionMapsIntact() = runTest {
        withLeases {
            val draft = "rebind-draft-${System.nanoTime()}"
            val occupied = "rebind-occupied-${System.nanoTime()}"
            val first = lease(draft)
            val blocker = lease(occupied)
            try {
                first.rebind(occupied)
                throw AssertionError("rebind to a reserved session unexpectedly succeeded")
            } catch (_: IllegalStateException) {
                // Expected: the failed rebind must be atomic.
            }
            assertEquals(draft, first.sessionId)
            assertNull(SessionConcurrencyManager.reserveTurn(draft))
            assertNull(SessionConcurrencyManager.reserveTurn(occupied))
            assertFalse(SessionConcurrencyManager.isSuspended(draft))
            assertFalse(SessionConcurrencyManager.isSuspended(occupied))

            first.acquire()
            blocker.acquire()
            assertTrue(draft in SessionConcurrencyManager.runningSessions.value)
            assertTrue(occupied in SessionConcurrencyManager.runningSessions.value)
            first.release()
            blocker.release()
            val freeDraft = lease(draft)
            val freeTarget = lease(occupied)
            freeDraft.release()
            freeTarget.release()
        }
    }

    @Test
    fun leaseRebindKeepsSingleReservationAndStaleReleaseCannotAffectReplacement() = runTest {
        withLeases {
            val draft = "draft-${System.nanoTime()}"
            val real = "real-${System.nanoTime()}"
            val first = lease(draft)
            first.rebind(real)
            assertNull(SessionConcurrencyManager.reserveTurn(real))
            first.acquire()
            first.release()
            val replacement = lease(real)
            replacement.acquire()
            first.release()
            assertTrue(real in SessionConcurrencyManager.runningSessions.value)
            replacement.release()
            assertTrue(SessionConcurrencyManager.runningSessions.value.isEmpty())
        }
    }

    @Test
    fun cancellationRacingPermitGrantDoesNotLeakRunningStateOrCapacity() = runBlocking {
        withLeases {
            repeat(20) { round ->
                val holders = (0 until SessionConcurrencyManager.MAX_CONCURRENT)
                    .map { lease("grant-race-$round-hold-$it-${System.nanoTime()}") }
                holders.forEach { it.acquire() }
                val waiter = lease("grant-race-$round-wait-${System.nanoTime()}")
                val entered = CompletableDeferred<Unit>()
                val waiterJob = launch(Dispatchers.Default) {
                    try {
                        entered.complete(Unit)
                        waiter.acquire()
                    } finally {
                        waiter.release()
                    }
                }
                entered.await()
                withTimeout(5_000) {
                    while (!SessionConcurrencyManager.isSuspended(waiter.sessionId)) delay(1)
                }

                val raceStart = CountDownLatch(1)
                val releaseJob = launch(Dispatchers.Default) {
                    check(raceStart.await(5, TimeUnit.SECONDS))
                    holders.first().release()
                }
                val cancelJob = launch(Dispatchers.Default) {
                    check(raceStart.await(5, TimeUnit.SECONDS))
                    waiterJob.cancel()
                }
                raceStart.countDown()
                kotlinx.coroutines.joinAll(releaseJob, cancelJob, waiterJob)
                holders.drop(1).forEach { it.release() }
                assertFalse(waiter.sessionId in SessionConcurrencyManager.runningSessions.value)
                assertTrue(SessionConcurrencyManager.runningSessions.value.isEmpty())
                assertTrue(SessionConcurrencyManager.suspendedSessions.value.isEmpty())

                val probe = lease("grant-race-$round-probe-${System.nanoTime()}")
                probe.acquire()
                probe.release()
                assertTrue(SessionConcurrencyManager.runningSessions.value.isEmpty())
            }
        }
    }

    @Test
    fun defaultDispatcherStressRespectsLimitWithSharedStartBarrier() = runBlocking {
        withLeases {
            val workerCount = 24
            val all = (0 until workerCount).map { lease("stress-$it-${System.nanoTime()}") }
            val readyCount = AtomicInteger(0)
            val allReady = CompletableDeferred<Unit>()
            val start = CompletableDeferred<Unit>()
            val active = AtomicInteger(0)
            val peak = AtomicInteger(0)
            val jobs = all.map { item ->
                launch(Dispatchers.Default) {
                    if (readyCount.incrementAndGet() == workerCount) allReady.complete(Unit)
                    start.await()
                    var counted = false
                    try {
                        item.acquire()
                        val now = active.incrementAndGet()
                        counted = true
                        peak.updateAndGet { previous -> maxOf(previous, now) }
                        Thread.sleep(3)
                    } finally {
                        if (counted) active.decrementAndGet()
                        item.release()
                    }
                }
            }
            try {
                withTimeout(10_000) { allReady.await() }
                start.complete(Unit)
                withTimeout(30_000) { jobs.joinAll() }
                assertTrue("peak=${peak.get()}", peak.get() <= SessionConcurrencyManager.MAX_CONCURRENT)
                assertEquals(0, active.get())
                assertTrue(SessionConcurrencyManager.runningSessions.value.isEmpty())
                assertTrue(SessionConcurrencyManager.suspendedSessions.value.isEmpty())
            } finally {
                start.complete(Unit)
                all.forEach { it.release() }
            }
        }
    }
}
