package com.openminis.app.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AccessibilityCallbackResultTest {
    @Test fun `late screenshot callback is rejected and released after timeout`() {
        val gate = OneShotCallbackResult("TIMEOUT")
        gate.complete("TIMEOUT")

        var released = 0
        gate.complete("late-bitmap") { released++ }

        assertEquals("TIMEOUT", gate.get())
        assertEquals(1, released)
    }

    @Test fun `first callback result wins over a later completion`() {
        val gate = OneShotCallbackResult("TIMEOUT")
        gate.complete("captured-bitmap")

        var released = 0
        gate.complete("duplicate-bitmap") { released++ }

        assertEquals("captured-bitmap", gate.get())
        assertEquals(1, released)
    }

    @Test fun `framework interrupt does not mark a still-bound service disconnected`() {
        val source = File("src/main/java/com/openminis/app/accessibility/MinisAccessibilityService.kt").readText()
        val interrupt = source.substringAfter("override fun onInterrupt()").substringBefore("override fun onUnbind")
        assertFalse(interrupt.contains("markConnection("))
        assertFalse(interrupt.contains("DISCONNECTED"))
    }

    @Test fun `late screenshot callback executor survives caller timeout`() {
        val source = File("src/main/java/com/openminis/app/accessibility/MinisAccessibilityService.kt").readText()
        val capture = source.substringAfter("fun captureScreenshot(").substringBefore("fun setNodeText(")
        assertTrue(capture.contains("screenshotCallbackExecutor"))
        assertFalse(capture.contains("shutdownNow"))
    }

    @Test fun `late accessibility events cannot resurrect a disconnected instance`() {
        val source = File("src/main/java/com/openminis/app/accessibility/MinisAccessibilityService.kt").readText()
        val event = source.substringAfter("override fun onAccessibilityEvent(").substringBefore("override fun onInterrupt()")
        val connection = source.substringAfter("private fun markConnection(").substringBefore("override fun onServiceConnected()")
        assertFalse(event.contains("markConnection("))
        assertTrue(connection.contains("else if (_instance === this)"))
    }
}
