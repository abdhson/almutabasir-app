package com.openminis.app.live

import android.media.AudioTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveSessionAudioTest {
    @Test
    fun audioFormatAndPlaybackBufferUseExpectedPcmRatesAndDurations() {
        assertEquals(16_000, LiveSession.INPUT_RATE)
        assertEquals(24_000, LiveSession.OUTPUT_RATE)
        assertEquals(AudioTrack.WRITE_BLOCKING, LiveSession.OUTPUT_WRITE_MODE)
        assertEquals(200L, LiveSession.PREBUFFER_MS)
        assertEquals(9_600, LiveSession.PREBUFFER_BYTES)
        assertEquals(19_200, LiveSession.calculatedOutputBufferBytes(1_024))
        assertEquals(80_000, LiveSession.calculatedOutputBufferBytes(20_000))
    }

    @Test
    fun interruptionDropsQueuedChunksAndIsTheOnlyNonStopFlushReason() {
        val queue = LiveSession.PlaybackQueue(maxBytes = 16)
        assertTrue(queue.offer(byteArrayOf(1, 2, 3, 4), generation = 1))
        assertTrue(queue.hasItems())

        queue.interrupt()

        val event = queue.take(timeoutMs = 1L)
        assertEquals(LiveSession.PlaybackQueue.Kind.INTERRUPT, event?.kind)
        assertFalse(queue.hasItems())
        assertNull(queue.take(timeoutMs = 1L))
        assertTrue(LiveSession.shouldFlushOnPlaybackEvent(LiveSession.PlaybackQueue.Kind.INTERRUPT))
        assertFalse(LiveSession.shouldFlushOnPlaybackEvent(LiveSession.PlaybackQueue.Kind.CHUNK))
        assertFalse(LiveSession.shouldFlushOnPlaybackEvent(LiveSession.PlaybackQueue.Kind.END_REPLY))
    }

    @Test
    fun normalReplyChunksRemainOrderedBeforeEndMarkerWithoutFlush() {
        val queue = LiveSession.PlaybackQueue(maxBytes = 16)
        val payload = byteArrayOf(5, 6, 7)
        assertTrue(queue.offer(payload, generation = 9))
        queue.finishReply(generation = 9)

        val chunk = queue.take(timeoutMs = 1L)
        assertEquals(LiveSession.PlaybackQueue.Kind.CHUNK, chunk?.kind)
        assertTrue(payload.contentEquals(chunk?.bytes))
        val end = queue.take(timeoutMs = 1L)
        assertEquals(LiveSession.PlaybackQueue.Kind.END_REPLY, end?.kind)
        assertFalse(LiveSession.shouldFlushOnPlaybackEvent(end!!.kind))
    }

    @Test
    fun boundedPlaybackQueueRejectsPayloadsOverItsByteLimit() {
        val queue = LiveSession.PlaybackQueue(maxBytes = 3)
        assertFalse(queue.offer(byteArrayOf(1, 2, 3, 4), generation = 1))
        assertFalse(queue.hasItems())
    }
}
