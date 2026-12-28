package com.openminis.app.ui.settings.backup

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

class BackupProgressSequencerTest {
    @Test
    fun `progress calls serialize and late callbacks cannot write after terminal`() {
        val sequencer = BackupProgressSequencer()
        val inside = AtomicInteger()
        val maximumConcurrent = AtomicInteger()
        val events = ConcurrentLinkedQueue<String>()
        val start = CountDownLatch(1)
        val threads = (0 until 12).map { index ->
            Thread {
                start.await()
                sequencer.publish {
                    val active = inside.incrementAndGet()
                    maximumConcurrent.updateAndGet { maxOf(it, active) }
                    events.add("progress-$index")
                    Thread.sleep(2)
                    inside.decrementAndGet()
                }
            }.apply { start() }
        }
        start.countDown()
        threads.forEach { it.join() }
        sequencer.finish { events.add("terminal") }
        sequencer.publish { events.add("late-progress") }

        assertEquals(1, maximumConcurrent.get())
        assertEquals("terminal", events.last())
        assertEquals(12, events.count { it.startsWith("progress-") })
        assertEquals(false, events.contains("late-progress"))
    }
}
