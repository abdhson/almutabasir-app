package com.openminis.app.service

import com.openminis.app.ui.chat.publishCompactUiIfCurrent
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

    @Test
    fun deleteAfterCompactMarkerCommitBeforeMainPublicationDoesNotRestoreOldTranscript() {
        val barrier = SessionMutationBarrier()
        val sessionId = "session"
        val snapshot = requireNotNull(barrier.snapshotIfIdle { listOf("old transcript") })
        val databaseMessages = AtomicReference<List<String>>(listOf("old transcript"))
        val uiMessages = AtomicReference<List<String>>(listOf("old transcript"))
        val compactMarker = AtomicReference<String?>(null)
        val dividerVisible = AtomicReference(false)
        val publishAccepted = AtomicReference<Boolean?>(null)
        val sessionMutationMutex = Mutex()
        val markerCommitted = CountDownLatch(1)
        val deletionFinished = CountDownLatch(1)
        val threadFailure = AtomicReference<Throwable?>(null)

        val compactThread = Thread({
            try {
                runBlocking {
                    check(barrier.isIdleAndCurrent(snapshot.revision))
                    sessionMutationMutex.withLock {
                        compactMarker.set("marker-from-old-transcript")
                    }
                    // Reaching this point means marker write and commit lock are done.
                    markerCommitted.countDown()
                    check(deletionFinished.await(5, TimeUnit.SECONDS))
                }
            } catch (failure: Throwable) {
                threadFailure.compareAndSet(null, failure)
            }
        }, "compact-marker-commit")

        val deleteThread = Thread({
            try {
                runBlocking {
                    check(markerCommitted.await(5, TimeUnit.SECONDS))
                    barrier.beginMutation()
                    try {
                        sessionMutationMutex.withLock {
                            databaseMessages.set(emptyList())
                            compactMarker.set(null)
                            uiMessages.set(databaseMessages.get())
                        }
                    } finally {
                        barrier.finishMutation()
                    }
                }
            } catch (failure: Throwable) {
                threadFailure.compareAndSet(null, failure)
            } finally {
                deletionFinished.countDown()
            }
        }, "session-delete")

        val delayedMainPublication = Thread({
            try {
                check(markerCommitted.await(5, TimeUnit.SECONDS))
                check(deletionFinished.await(5, TimeUnit.SECONDS))
                publishAccepted.set(
                    publishCompactUiIfCurrent(
                        compactSessionId = sessionId,
                        currentSessionId = sessionId,
                        compactRevision = snapshot.revision,
                        barrier = barrier,
                    ) {
                        uiMessages.set(listOf("old transcript marked compacted"))
                        dividerVisible.set(true)
                    },
                )
            } catch (failure: Throwable) {
                threadFailure.compareAndSet(null, failure)
            }
        }, "delayed-main-publication")

        compactThread.start()
        deleteThread.start()
        delayedMainPublication.start()
        listOf(compactThread, deleteThread, delayedMainPublication).forEach { thread ->
            thread.join(5_000)
            assertFalse("${thread.name} did not finish", thread.isAlive)
        }
        threadFailure.get()?.let { throw AssertionError("Concurrent compact/delete test failed", it) }

        assertEquals(false, publishAccepted.get())
        assertEquals(emptyList<String>(), databaseMessages.get())
        assertEquals(databaseMessages.get(), uiMessages.get())
        assertNull(compactMarker.get())
        assertEquals(false, dividerVisible.get())

        var changedSessionPublished = false
        assertFalse(
            publishCompactUiIfCurrent(
                compactSessionId = sessionId,
                currentSessionId = "another-session",
                compactRevision = barrier.revision,
                barrier = barrier,
            ) { changedSessionPublished = true },
        )
        assertFalse(changedSessionPublished)
    }
}
