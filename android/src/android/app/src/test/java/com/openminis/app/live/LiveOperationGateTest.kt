package com.openminis.app.live

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveOperationGateTest {
    @Test fun oneLongRunningCheckBlocksConcurrentRefreshAndLiveStartUntilReleased() {
        val gate = LiveOperationGate()
        assertTrue("first operation acquires the gate", gate.tryLock())
        assertTrue(gate.isLocked())
        assertFalse("a second check/refresh cannot overlap", gate.tryLock())
        assertTrue("Live start guard observes the active operation", gate.isLocked())
        gate.unlock()
        assertFalse(gate.isLocked())
        assertTrue("new operations may start after the original completes", gate.tryLock())
    }
}
