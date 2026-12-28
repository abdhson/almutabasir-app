package com.openminis.app.sandbox

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersistentShellCompletionRaceTest {
    @Test
    fun `reader marker and cancellation have exactly one terminal owner`() {
        repeat(50) {
            val marker = "race0001"
            val callback = PersistentShell.CommandCallback(marker, lineCallback = null)
            val markerText = "payload\n__MINIS_DONE_${marker}_EXIT_7__"
            val start = CountDownLatch(1)
            val pool = Executors.newFixedThreadPool(2)
            val reader = pool.submit<Pair<PersistentShell.CommandCallback.Event?, PersistentShellCommandResult?>> {
                start.await()
                val event = callback.scan(markerText)
                val completed = event?.readerExitCode?.let(callback::completeReader)
                event to completed
            }
            val cancel = pool.submit<Boolean> {
                start.await()
                callback.cancel()
            }
            start.countDown()

            val (_, readerResult) = reader.get(2, TimeUnit.SECONDS)
            val cancelOwned = cancel.get(2, TimeUnit.SECONDS)
            val terminalEvents = (if (readerResult != null) 1 else 0) + if (cancelOwned) 1 else 0
            assertEquals(1, terminalEvents)
            assertNull(callback.scan("__MINIS_DONE_${marker}_EXIT_0__"))
            pool.shutdownNow()
        }
    }

    @Test
    fun `stop style finish and late reader marker deliver one result only`() {
        val callback = PersistentShell.CommandCallback("marker001", lineCallback = null)
        val stopResult = callback.finish(exitCode = -1)
        val readerResult = callback.scan("__MINIS_DONE_marker001_EXIT_0__")

        assertNotNull(stopResult)
        assertNotNull(stopResult?.result)
        assertNull(readerResult)
        assertEquals(-1, stopResult?.result?.exitCode)
        assertFalse(callback.cancel())
    }

    @Test
    fun `cancellation waits for in flight line callback and suppresses queued lines`() {
        val delivered = java.util.concurrent.CopyOnWriteArrayList<String>()
        val callbackEntered = CountDownLatch(1)
        val releaseCallback = CountDownLatch(1)
        val cancelAttempted = CountDownLatch(1)
        val command = PersistentShell.CommandCallback("marker003", lineCallback = { line ->
            delivered += line
            callbackEntered.countDown()
            releaseCallback.await()
        })
        val first = checkNotNull(command.scan("first\n"))
        val second = checkNotNull(command.scan("second\n"))
        val pool = Executors.newFixedThreadPool(2)

        try {
            val delivery = pool.submit {
                command.deliverLines(first.lines, first.lineCallback, terminalOwner = false)
            }
            assertTrue(callbackEntered.await(2, TimeUnit.SECONDS))

            val cancellation = pool.submit<Boolean> {
                cancelAttempted.countDown()
                command.cancel()
            }
            assertTrue(cancelAttempted.await(2, TimeUnit.SECONDS))
            assertFalse("terminal claim must wait until the in-flight callback returns", cancellation.isDone)

            releaseCallback.countDown()
            delivery.get(2, TimeUnit.SECONDS)
            assertTrue(cancellation.get(2, TimeUnit.SECONDS))
            command.deliverLines(second.lines, second.lineCallback, terminalOwner = false)

            assertEquals(listOf("first"), delivered.toList())
        } finally {
            releaseCallback.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun `callback finish is one shot when many terminal sources race`() {
        repeat(50) {
            val callback = PersistentShell.CommandCallback("marker002", lineCallback = null)
            val callbacks = AtomicInteger()
            callback.onComplete = { _, _ -> callbacks.incrementAndGet() }
            val start = CountDownLatch(1)
            val pool = Executors.newFixedThreadPool(4)
            val futures = (1..4).map { exit ->
                pool.submit {
                    start.await()
                    val event = callback.finish(exitCode = exit)
                    if (event?.result != null) callback.onComplete?.invoke(event.result.output, event.result.exitCode)
                }
            }
            start.countDown()
            futures.forEach { it.get(2, TimeUnit.SECONDS) }
            assertEquals(1, callbacks.get())
            pool.shutdownNow()
        }
    }
}
