package com.openminis.app.service

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class SessionMutationBarrierTest {
    @Test
    fun deletionInFlightBlocksFreshCompactSnapshotAndRejectsOldMarkerCommit() = runBlocking {
        val barrier = SessionMutationBarrier()
        val history = mutableListOf("old transcript")
        val compactSnapshot = barrier.snapshotIfIdle { history.toList() }
        assertNotNull(compactSnapshot)
        val snapshot = requireNotNull(compactSnapshot)

        val deleteStarted = CountDownLatch(1)
        val finishDelete = CountDownLatch(1)
        val deletion = Thread {
            barrier.beginMutation()
            try {
                deleteStarted.countDown()
                check(finishDelete.await(5, TimeUnit.SECONDS))
                history.clear()
            } finally {
                barrier.finishMutation()
            }
        }
        deletion.start()
        try {
            assertTrue(deleteStarted.await(5, TimeUnit.SECONDS))
            assertEquals(1, barrier.activeSessionMutationCount)
            assertNull(barrier.snapshotIfIdle { history.toList() })

            // A compact that already summarized the old snapshot must also fail
            // its serialized commit guard while deletion is still active.
            val marker = AtomicReference<String?>(null)
            if (barrier.isIdleAndCurrent(snapshot.revision)) {
                marker.set("marker-from-old-history")
            }
            assertNull(marker.get())
            assertFalse(barrier.isRevisionCurrent(snapshot.revision))
        } finally {
            finishDelete.countDown()
            deletion.join(5_000)
        }

        assertFalse(deletion.isAlive)
        assertEquals(0, barrier.activeSessionMutationCount)
        assertTrue(barrier.revision > snapshot.revision)
        val fresh = barrier.snapshotIfIdle { history.toList() }
        assertNotNull(fresh)
        assertEquals(emptyList<String>(), requireNotNull(fresh).value)
    }
}
