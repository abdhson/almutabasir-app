package com.openminis.app.multiagent.orchestration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking

class AdkKoogPatternsTest {
    @Test fun retryConfigUsesCappedExponentialBackoff() {
        val retry = AdkRetryConfig(initialDelayMs = 10, maxDelayMs = 25)
        assertEquals(10L, retry.delayFor(0))
        assertEquals(20L, retry.delayFor(1))
        assertEquals(25L, retry.delayFor(2))
    }

    @Test fun cancellationIsNeverRetried() = runBlocking {
        assertThrows(CancellationException::class.java) {
            runBlocking { runAdkNode(AdkNodeConfig(timeoutMs = 100, retry = AdkRetryConfig(3))) { throw CancellationException("stop") } }
        }
    }

    @Test fun streamingBufferEmitsOnlyOnCompletion() {
        val buffer = KoogStreamingEventBuffer()
        buffer.accept(KoogStreamingEvent.Starting("s", "b"))
        assertEquals("a", buffer.accept(KoogStreamingEvent.Delta("s", "b", "a")))
        assertEquals("ab", buffer.accept(KoogStreamingEvent.Delta("s", "b", "b")))
        assertEquals("ab", buffer.accept(KoogStreamingEvent.Completed("s", "b")))
    }

    @Test fun historyCompressionKeepsTail() {
        assertEquals(listOf("[تم ضغط 2 رسالة سابقة]", "c", "d"), compressKoogHistory(listOf("a", "b", "c", "d"), 2))
    }
}
