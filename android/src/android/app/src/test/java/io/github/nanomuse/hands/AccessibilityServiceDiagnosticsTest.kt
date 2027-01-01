package io.github.nanomuse.hands

import io.github.nanomuse.accessibility.AccessibilityServicePhase
import io.github.nanomuse.accessibility.classifyAccessibilityService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AccessibilityServiceDiagnosticsTest {
    @Test
    fun distinguishesDisabledReconnectingAndConnectedStates() {
        assertEquals(
            AccessibilityServicePhase.DISABLED,
            classifyAccessibilityService(grantEnabled = false, managerEnabled = true, serviceListed = false, bound = false),
        )
        assertEquals(
            AccessibilityServicePhase.DISABLED,
            classifyAccessibilityService(grantEnabled = true, managerEnabled = false, serviceListed = false, bound = false),
        )
        assertEquals(
            AccessibilityServicePhase.RECONNECTING,
            classifyAccessibilityService(grantEnabled = true, managerEnabled = true, serviceListed = true, bound = false),
        )
        assertEquals(
            AccessibilityServicePhase.RECONNECTING,
            classifyAccessibilityService(grantEnabled = true, managerEnabled = true, serviceListed = false, bound = true),
        )
        assertEquals(
            AccessibilityServicePhase.CONNECTED,
            classifyAccessibilityService(grantEnabled = true, managerEnabled = true, serviceListed = true, bound = true),
        )
    }

    @Test
    fun diagnosticsUseAndroidSignalsAndKeepLifecycleDetailsNonSensitive() {
        val diagnostics = File("src/main/java/io/github/nanomuse/accessibility/AccessibilityServiceDiagnostics.kt").readText()
        assertTrue(diagnostics.contains("Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES"))
        assertTrue(diagnostics.contains("AccessibilityManager"))
        assertTrue(diagnostics.contains("bound: Boolean"))
        assertFalse(diagnostics.contains("failure.message"))

        val service = File("src/main/java/com/openminis/app/accessibility/MinisAccessibilityService.kt").readText()
        assertTrue(service.contains("AccessibilityServiceEndReason.ON_UNBIND"))
        assertTrue(service.contains("AccessibilityServiceEndReason.ON_DESTROY"))
        assertTrue(service.contains("AccessibilityServiceEndReason.EXCEPTION"))
        assertTrue(service.contains("override fun onRebind(intent: Intent?)"))
        assertTrue(service.contains("service rebound by framework"))
        assertTrue(service.contains("return safeAccessibilityCall(true)"))

        val manifest = File("src/main/AndroidManifest.xml").readText()
        // AgentForegroundService and MinisAccessibilityService each
        // intentionally outlive task removal so active sessions can stop cleanly.
        // (The old Gemini Live foreground service was removed when its engine
        // merged into the unified Direct Control accessibility bridge.)
        assertEquals(2, Regex("android:stopWithTask=\"false\"").findAll(manifest).count())
        val activity = File("src/main/java/com/openminis/app/MainActivity.kt").readText()
        val onDestroy = activity.substringAfter("override fun onDestroy()").substringBefore("\n    }")
        assertFalse(onDestroy.contains("stopService("))
    }
}
