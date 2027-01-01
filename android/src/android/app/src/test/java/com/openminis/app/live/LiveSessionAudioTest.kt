package com.openminis.app.live

import android.media.AudioTrack
import android.media.AudioDeviceInfo
import org.junit.Assert.assertArrayEquals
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

    @Test
    fun communicationRoutingRejectsOneWayBluetoothBleAndUsbOutputs() {
        val rejected = listOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_BLE_BROADCAST,
            AudioDeviceInfo.TYPE_USB_DEVICE,
        )
        assertTrue(LiveAudioPolicy.eligibleCommunicationTypes(rejected).isEmpty())
        assertEquals(LiveAudioPolicy.Route.BUILTIN_SPEAKER, LiveAudioPolicy.chooseRoute(rejected))

        val headsetTypes = rejected + AudioDeviceInfo.TYPE_BLUETOOTH_SCO + AudioDeviceInfo.TYPE_WIRED_HEADSET
        assertEquals(
            listOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_WIRED_HEADSET),
            LiveAudioPolicy.eligibleCommunicationTypes(headsetTypes),
        )
        assertEquals(LiveAudioPolicy.Route.COMMUNICATION_HEADSET, LiveAudioPolicy.chooseRoute(headsetTypes))
        assertEquals(LiveAudioPolicy.Route.SYSTEM_DEFAULT, LiveAudioPolicy.chooseRoute(rejected, preferClearSpeaker = false))
    }

    @Test
    fun outputGainIsClampedAndPcmSoftClipsWithoutOverflow() {
        assertEquals(100, LiveAudioGain.clampPercent(20))
        assertEquals(180, LiveAudioGain.clampPercent(999))
        val pcm = byteArrayOf(0, 0x70, 0, 0x70, 0, 0x80.toByte(), 0, 0x80.toByte())
        val gained = LiveAudioGain.apply(pcm, 180)
        assertEquals(pcm.size, gained.size)
        for (i in gained.indices step 2) {
            val unsigned = (gained[i].toInt() and 0xff) or ((gained[i + 1].toInt() and 0xff) shl 8)
            val signed = if (unsigned >= 0x8000) unsigned - 0x1_0000 else unsigned
            assertTrue("sample remains valid PCM16", signed in Short.MIN_VALUE.toInt()..Short.MAX_VALUE.toInt())
        }
        assertTrue("positive sample should be boosted", (gained[1].toInt() and 0xff) > (pcm[1].toInt() and 0xff))
        assertTrue("negative sample remains negative", (gained[5].toInt() and 0x80) != 0)
        assertArrayEquals(pcm, LiveAudioGain.apply(pcm, 99))
    }

    @Test
    fun mutingOutputClearsPendingOutputButNeverRequestsFlush() {
        val queue = LiveSession.PlaybackQueue(maxBytes = 16)
        assertTrue(queue.offer(byteArrayOf(1, 2, 3, 4), generation = 1))
        queue.setOutputEnabled(false)
        val event = queue.take(timeoutMs = 1L)
        assertEquals(LiveSession.PlaybackQueue.Kind.OUTPUT_MUTED, event?.kind)
        assertFalse(queue.hasItems())
        assertFalse(LiveSession.shouldFlushOnPlaybackEvent(event!!.kind))

        queue.setOutputEnabled(true)
        assertEquals(LiveSession.PlaybackQueue.Kind.OUTPUT_ENABLED, queue.take(1L)?.kind)
        assertFalse(LiveSession.shouldFlushOnPlaybackEvent(LiveSession.PlaybackQueue.Kind.OUTPUT_ENABLED))
        assertTrue(LiveSession.shouldFlushOnPlaybackEvent(LiveSession.PlaybackQueue.Kind.INTERRUPT))
    }
}
