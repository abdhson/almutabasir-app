package com.openminis.app.sandbox

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/**
 * F-009: a command queued behind a running one must not resurrect a shell after
 * its session was closed.
 *
 * Retiring the lock alone was not enough. The waiting command still held a
 * valid lease, so when the running command finished it acquired the mutex and
 * created a fresh PRoot shell for a chat that no longer existed — one orphan
 * process per closed session, with bind mounts pointing at a directory nothing
 * owned.
 */
class SessionTerminationQueueTest {

    private lateinit var root: File

    @After
    fun tearDown() {
        if (::root.isInitialized) root.deleteRecursively()
    }

    @Test
    fun `a lease taken before termination becomes inactive`() {
        val registry = SessionCommandLockRegistry()
        val queued = registry.acquire("session")
        assertTrue(queued.isActive)

        registry.retire("session")
        assertFalse("the queued lease belongs to a dead generation", queued.isActive)

        // A command that arrives AFTER termination (a reopened chat) is live
        // again: retiring must not brick a session id that is reused later.
        val next = registry.acquire("session")
        try {
            assertTrue(next.isActive)
        } finally {
            next.close()
            queued.close()
        }
    }

    /**
     * The exact race: command A runs, command B waits, the session is closed,
     * A finishes. B must wake up and do nothing — no shell creation, no command.
     */
    @Test
    fun `a command queued behind a running one does not create a shell after termination`() = runBlocking {
        val registry = SessionCommandLockRegistry()
        val running = registry.acquire("session")
        val queued = registry.acquire("session")
        val shellsCreated = AtomicInteger()
        val runningEntered = CompletableDeferred<Unit>()
        val releaseRunning = CompletableDeferred<Unit>()

        try {
            val first = async(Dispatchers.Default) {
                running.mutex.withLock {
                    runningEntered.complete(Unit)
                    releaseRunning.await()
                }
            }
            withTimeout(5_000) { runningEntered.await() }

            val second = async(Dispatchers.Default) {
                queued.mutex.withLock {
                    // What ExecutionCoordinator does after acquiring the lock.
                    if (queued.isActive) shellsCreated.incrementAndGet()
                }
            }

            // Close the session while the second command is still waiting.
            registry.retire("session")
            releaseRunning.complete(Unit)

            withTimeout(5_000) { first.await() }
            withTimeout(5_000) { second.await() }
        } finally {
            releaseRunning.complete(Unit)
            running.close()
            queued.close()
        }

        assertEquals("the closed session must not get a new shell", 0, shellsCreated.get())
    }

    /**
     * The same guarantee through the real entry point: a lease that outlived
     * its session returns a terminal result instead of booting PRoot.
     */
    @Test
    fun `execute returns a closed-session result without starting a shell`() = runBlocking {
        root = Files.createTempDirectory("session-termination").toFile()
        val cache = File(root, "cache").apply { mkdirs() }
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.cacheDir).thenReturn(cache)
        `when`(context.filesDir).thenReturn(root)
        ExecutionCoordinator.init(context)

        val lease = ExecutionCoordinator.acquireCommandLease("closed-session")
        ExecutionCoordinator.sessionDidTerminate("closed-session")

        val result = ExecutionCoordinator.executeWithLease(
            lease = lease,
            sessionId = "closed-session",
            command = "echo never-runs",
            timeout = 1_000,
        )

        assertEquals("a dropped command reports a failure", 1, result.exitCode)
        assertEquals(SESSION_CLOSED_OUTPUT, result.output)
        assertFalse("no shell may be created for a closed session", ExecutionCoordinator.hasShell("closed-session"))
    }

    /** A command for a session that was never closed still runs normally. */
    @Test
    fun `an active lease is allowed through the guard`() {
        val registry = SessionCommandLockRegistry()
        val lease = registry.acquire("live-session")
        try {
            assertTrue(lease.isActive)
        } finally {
            lease.close()
        }
    }
}
