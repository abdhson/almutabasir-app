package io.github.nanomuse.hands

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HandsCurrentRunTest {
    @Test
    fun chatStopOnlyReachesTheRunOwnedByThatSession() {
        val reasons = mutableListOf<String>()
        val target = HandsStopTarget { reasons += it }
        Hands.setActive(false)
        assertTrue(Hands.claim())
        try {
            Hands.attachCurrent(target, "chat-a", "run-a")
            assertFalse(Hands.stopCurrentForSession("chat-b"))
            assertTrue(Hands.stopCurrentForSession("chat-a", "from chat a"))
            assertEquals(listOf("from chat a"), reasons)
        } finally {
            Hands.releaseCurrent(target)
            Hands.setActive(false)
        }
    }

    @Test
    fun lateReleaseCannotDetachANewerOwner() {
        val old = HandsStopTarget {}
        var stopped = false
        val current = HandsStopTarget { stopped = true }
        Hands.setActive(false)
        assertTrue(Hands.claim())
        try {
            Hands.attachCurrent(old, "old-chat", "old-run")
            Hands.attachCurrent(current, "new-chat", "new-run")
            Hands.releaseCurrent(old)
            assertTrue(Hands.stopCurrentForSession("new-chat"))
            assertTrue(stopped)
        } finally {
            Hands.releaseCurrent(current)
            Hands.setActive(false)
        }
    }

    @Test
    fun voicePreemptionStaysInsideTheCurrentSessionAndDoesNotRequestStop() {
        val stopped = mutableListOf<String>()
        val commands = mutableListOf<String>()
        val target = object : HandsStopTarget {
            override fun requestStop(reason: String) { stopped += reason }
            override fun requestVoicePreemption(command: String): Boolean {
                commands += command
                return true
            }
        }
        Hands.setActive(false)
        assertTrue(Hands.claim())
        try {
            Hands.attachCurrent(target, "voice-chat", "voice-run")
            assertFalse(Hands.preemptCurrentForSession("other-chat", "افتح تلكرام"))
            assertTrue(Hands.preemptCurrentForSession("voice-chat", "افتح تلكرام"))
            assertEquals(listOf("افتح تلكرام"), commands)
            assertTrue(stopped.isEmpty())
        } finally {
            Hands.releaseCurrent(target)
            Hands.setActive(false)
        }
    }

    @Test
    fun bargeInWakeupRestoresTheLatestCommandForTheSameRunToApply() {
        val queue = HandsVoiceCommandQueue()
        assertTrue(queue.replaceLatest("افتح واتساب"))
        assertTrue(queue.replaceLatest("افتح تلكرام"))

        assertTrue(queue.waitAndRestore(0L, java.util.concurrent.TimeUnit.MILLISECONDS))
        assertEquals("افتح تلكرام", queue.poll())
        assertEquals(null, queue.poll())
    }

    @Test
    fun voiceCommandQueueReplacesTheOldGoalWithTheLatestCommand() {
        val queue = HandsVoiceCommandQueue()
        assertTrue(queue.replaceLatest("افتح واتساب"))
        assertTrue(queue.replaceLatest("افتح تلكرام"))
        assertEquals("افتح تلكرام", queue.poll())
        assertEquals(null, queue.poll())
        assertFalse(queue.replaceLatest("   "))
    }
}
