package com.openminis.app.sandbox

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class ShellExecutorConcurrencyTest {
    private suspend fun runTimeoutFixture(): Pair<ShellExecutor.ShellResult, Process?> {
        val capturedProcess = AtomicReference<Process?>(null)
        val result = ShellExecutor.runProcess(
            processBuilder = ProcessBuilder("sh", "-c", "echo started; exec sleep 30"),
            command = "timeout fixture",
            timeout = 2_000,
            onProcessStarted = { capturedProcess.set(it) },
        )
        return result to capturedProcess.get()
    }

    @Test
    fun `timeout retains exit code 124`() = runBlocking {
        val result = runTimeoutFixture().first
        assertEquals(124, result.exitCode)
    }

    @Test
    fun `timeout reports a timeout message`() = runBlocking {
        val result = runTimeoutFixture().first
        assertTrue(result.output.contains("timed out"))
    }

    @Test
    fun `timeout destroys its command-local process`() = runBlocking {
        val process = runTimeoutFixture().second
        assertNotNull(process)
        assertFalse(process!!.isAlive)
    }

    @Test
    fun `external cancellation is rethrown after its own process is destroyed`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val capturedProcess = AtomicReference<Process?>(null)
        val command = async(Dispatchers.Default) {
            ShellExecutor.runProcess(
                processBuilder = ProcessBuilder("sh", "-c", "echo ready; exec sleep 30"),
                command = "cancellation fixture",
                timeout = 30_000,
                lineCallback = { if (it == "ready") started.complete(Unit) },
            )
        }
        started.await()
        capturedProcess.set(ShellExecutor.currentProcess)
        assertTrue("the command process should be visible while it is the only active process", capturedProcess.get()?.isAlive == true)

        command.cancelAndJoin()
        assertTrue(command.isCancelled)
        assertFalse("cancellation must destroy only the command process", capturedProcess.get()?.isAlive ?: true)
        assertNull(ShellExecutor.currentProcess)
    }

    @Test
    fun `destroyCurrent is a no-op when concurrent process ownership is ambiguous`() = runBlocking {
        val startedCount = AtomicInteger()
        val bothStarted = CompletableDeferred<Unit>()
        val command = "echo started; sleep 0.35; echo finished"
        val first = async(Dispatchers.Default) {
            ShellExecutor.runProcess(
                ProcessBuilder("sh", "-c", command), "parallel one", 5_000,
                lineCallback = { if (it == "started" && startedCount.incrementAndGet() == 2) bothStarted.complete(Unit) },
            )
        }
        val second = async(Dispatchers.Default) {
            ShellExecutor.runProcess(
                ProcessBuilder("sh", "-c", command), "parallel two", 5_000,
                lineCallback = { if (it == "started" && startedCount.incrementAndGet() == 2) bothStarted.complete(Unit) },
            )
        }

        withTimeout(3_000) { bothStarted.await() }
        assertNull("there is no safe singular legacy process while two commands run", ShellExecutor.currentProcess)
        ShellExecutor.destroyCurrent()

        val results = listOf(first.await(), second.await())
        assertTrue(results.all { it.exitCode == 0 })
        assertTrue(results.all { it.output.contains("finished") })
        assertNull(ShellExecutor.currentProcess)
    }

    @Test
    fun `ordinary process failures retain error result behavior`() = runBlocking {
        val result = ShellExecutor.runProcess(
            ProcessBuilder("sh", "-c", "echo ordinary; exit 9"),
            command = "ordinary exit fixture",
            timeout = 5_000,
        )
        assertEquals(9, result.exitCode)
        assertEquals("ordinary", result.output)
    }
}
