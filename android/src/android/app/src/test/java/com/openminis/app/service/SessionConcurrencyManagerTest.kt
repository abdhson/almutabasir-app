package com.openminis.app.service

import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionConcurrencyManagerTest {
    private fun lease(session: String) =
        requireNotNull(SessionConcurrencyManager.reserveTurn(session)) { "failed to reserve $session" }

    @Test
    fun reservationIsUniquePerSessionAndReleaseIsIdempotent() = runTest {
        val lease = lease("lease-unique-${System.nanoTime()}")
        assertNull(SessionConcurrencyManager.reserveTurn(lease.sessionId))
        lease.acquire()
        assertTrue(lease.sessionId in SessionConcurrencyManager.runningSessions.value)
        lease.release()
        lease.release()
        lease.awaitReleased()
        assertFalse(lease.sessionId in SessionConcurrencyManager.runningSessions.value)
        val replacement = lease("${lease.sessionId}-next")
        replacement.release()
    }

    @Test
    fun waitersAreGrantedInFifoOrderAndOnlyUpToCapacity() = runTest {
        val holders = (0 until SessionConcurrencyManager.MAX_CONCURRENT).map { lease("fifo-hold-$it-${System.nanoTime()}") }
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
        jobs.forEach { it.join() }
        assertTrue(SessionConcurrencyManager.runningSessions.value.isEmpty())
        assertTrue(SessionConcurrencyManager.suspendedSessions.value.isEmpty())
    }

    @Test
    fun cancellingAQueuedLeaseRemovesOnlyThatToken() = runTest {
        val holders = (0 until SessionConcurrencyManager.MAX_CONCURRENT).map { lease("cancel-hold-$it-${System.nanoTime()}") }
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

    @Test
    fun leaseRebindKeepsSingleReservationAndStaleReleaseCannotAffectReplacement() = runTest {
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

    @Test
    fun concurrentLeasesNeverExceedGlobalLimit() = runTest {
        var active = 0
        var peak = 0
        val leases = (0 until 12).map { lease("parallel-$it-${System.nanoTime()}") }
        val jobs = leases.map { item ->
            async {
                item.acquire()
                active++
                peak = maxOf(peak, active)
                kotlinx.coroutines.yield()
                active--
                item.release()
            }
        }
        jobs.forEach { it.await() }
        assertTrue("peak=$peak", peak <= SessionConcurrencyManager.MAX_CONCURRENT)
        assertEquals(0, active)
        assertTrue(SessionConcurrencyManager.runningSessions.value.isEmpty())
    }
}
