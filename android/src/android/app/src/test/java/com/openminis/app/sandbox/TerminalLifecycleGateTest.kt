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

class TerminalLifecycleGateTest {
    @Test
    fun `concurrent start requests claim exactly one boot generation`() {
        val gate = TerminalLifecycleGate()
        val workers = 24
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(workers)
        val winners = AtomicInteger()
        val futures = (0 until workers).map {
            pool.submit {
                start.await()
                if (gate.claimStart() != null) winners.incrementAndGet()
            }
        }
        start.countDown()
        futures.forEach { it.get(2, TimeUnit.SECONDS) }

        assertEquals(1, winners.get())
        assertEquals(TerminalSession.State.BOOTING, gate.state.value)
        pool.shutdownNow()
    }

    @Test
    fun `stop during boot invalidates late PTY publication and allows a fresh generation`() {
        val gate = TerminalLifecycleGate()
        val bootingGeneration = gate.claimStart()
        assertNotNull(bootingGeneration)

        gate.stop()
        assertFalse(gate.publish(checkNotNull(bootingGeneration)))
        assertEquals(TerminalSession.State.STOPPED, gate.state.value)

        val newGeneration = gate.claimStart()
        assertNotNull(newGeneration)
        assertTrue(gate.publish(checkNotNull(newGeneration)))
        assertFalse(gate.publish(checkNotNull(bootingGeneration)))
        assertEquals(TerminalSession.State.RUNNING, gate.state.value)
    }

    @Test
    fun `failed boot invalidates its token before any delayed publish`() {
        val gate = TerminalLifecycleGate()
        val generation = checkNotNull(gate.claimStart())
        assertTrue(gate.fail(generation))
        assertFalse(gate.publish(generation))
        assertNull(gate.claimRestart(generation))
        assertEquals(TerminalSession.State.STOPPED, gate.state.value)
    }

    @Test
    fun `running generation may be replaced only by explicit restart claim`() {
        val gate = TerminalLifecycleGate()
        val first = checkNotNull(gate.claimStart())
        assertTrue(gate.publish(first))
        assertNull(gate.claimStart())

        val second = checkNotNull(gate.claimRestart(first))
        assertTrue(second > first)
        assertEquals(TerminalSession.State.BOOTING, gate.state.value)
        assertFalse(gate.publish(first))
        assertTrue(gate.publish(second))
    }
}
