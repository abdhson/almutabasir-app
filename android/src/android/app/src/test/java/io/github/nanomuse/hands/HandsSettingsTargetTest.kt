package io.github.nanomuse.hands

import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HandsSettingsTargetTest {
    @Test fun `settings routes are explicit and app info requires a valid package`() {
        assertEquals(Settings.ACTION_SETTINGS, HandsSettingsTarget.route("main")?.action)
        assertEquals(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS, HandsSettingsTarget.route("developer_options")?.action)
        assertEquals(Settings.ACTION_DEVICE_INFO_SETTINGS, HandsSettingsTarget.route("about_phone")?.action)
        assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, HandsSettingsTarget.route("accessibility")?.action)
        assertNull(HandsSettingsTarget.route("app_info"))
        assertNull(HandsSettingsTarget.route("app_info", "not a package"))
        assertEquals("package:org.telegram.messenger", HandsSettingsTarget.route("app_info", "org.telegram.messenger")?.dataUri)
        assertNull(HandsSettingsTarget.route("wipe_all"))
    }

    @Test fun `task verification recognizes target apps and system settings`() {
        assertEquals("org.telegram.messenger", HandsTaskVerifier.expectedForegroundPackage("Open Telegram", emptyList()))
        assertEquals("com.android.settings", HandsTaskVerifier.expectedForegroundPackage("Open Developer Options", emptyList()))
        assertEquals("com.android.settings", HandsTaskVerifier.expectedForegroundPackage("Clear WhatsApp data", emptyList()))
        assertTrue(HandsTaskVerifier.confirms("com.android.settings", "com.android.settings"))
        assertFalse(HandsTaskVerifier.confirms("com.android.settings", "com.whatsapp"))
        assertTrue(HandsTaskVerifier.requiresForegroundPackageVerification("Open Telegram"))
        assertTrue(HandsTaskVerifier.foregroundTargetVerified("Open Telegram", emptyList(), "org.telegram.messenger"))
        assertFalse(HandsTaskVerifier.foregroundTargetVerified("Open Telegram", emptyList(), "com.whatsapp"))
        assertFalse(HandsTaskVerifier.foregroundTargetVerified("Open Mystery App", emptyList(), "com.mystery.app"))
    }

    @Test fun `completion requires matching visible effect evidence for mutations`() {
        listOf("Clear all data for WhatsApp", "Clear WhatsApp data", "Erase app data", "Delete WhatsApp data").forEach { task ->
            assertTrue("$task must require effect evidence", HandsTaskVerifier.requiresVisibleEffectEvidence(task))
            assertFalse(
                "$task must not accept a confirmation button as proof",
                HandsTaskVerifier.confirmsVisibleEffect(task, "Clear all data", "Clear all data button"),
            )
            assertTrue(
                "$task accepts a zero-storage outcome",
                HandsTaskVerifier.confirmsVisibleEffect(task, "Storage used 0 B", "Storage used 0 B"),
            )
        }

        val enableTask = "Enable Developer options"
        assertFalse(HandsTaskVerifier.confirmsVisibleEffect(enableTask, "Developer options", "Developer options"))
        assertTrue(HandsTaskVerifier.confirmsVisibleEffect(enableTask, "Developer options enabled", "Developer options enabled"))
        val turnOnTask = "Turn Developer options on"
        assertFalse(HandsTaskVerifier.confirmsVisibleEffect(turnOnTask, "Developer options", "Developer options"))
        assertFalse(HandsTaskVerifier.confirmsVisibleEffect(turnOnTask, "Developer options off", "Developer options off"))
        assertTrue(HandsTaskVerifier.confirmsVisibleEffect(turnOnTask, "Developer options on", "Developer options on"))
        val turnOffTask = "Turn Developer options off"
        assertFalse(HandsTaskVerifier.confirmsVisibleEffect(turnOffTask, "Developer options on", "Developer options on"))
        assertTrue(HandsTaskVerifier.confirmsVisibleEffect(turnOffTask, "Developer options off", "Developer options off"))
        assertFalse(HandsTaskVerifier.confirmsVisibleEffect("Enable Developer options", "Developer options not enabled", "Developer options not enabled"))
        assertTrue(HandsTaskVerifier.confirmsVisibleEffect("Disable Developer options", "Developer options not enabled", "Developer options not enabled"))
        assertTrue(HandsTaskVerifier.confirmsVisibleEffect("فعل خيارات المطور", "خيارات المطور مفعلة", "خيارات المطور مفعلة"))
        assertTrue(HandsTaskVerifier.confirmsVisibleEffect("عطل خيارات المطور", "خيارات المطور غير مفعل", "خيارات المطور غير مفعل"))

        assertFalse(HandsTaskVerifier.confirmsVisibleEffect("Change a setting", "Saved successfully", "Settings"))
        assertTrue(HandsTaskVerifier.confirmsVisibleEffect("Change a setting", "Saved successfully", "Settings", visualEvidenceAvailable = true))
        assertFalse(HandsTaskVerifier.requiresVisibleEffectEvidence("Go to Telegram"))
        assertTrue(HandsTaskVerifier.hasSubstantiveCompletionAnswer("Developer options are enabled"))
        assertTrue(HandsTaskVerifier.hasSubstantiveCompletionAnswer("ok"))
        assertFalse(HandsTaskVerifier.hasSubstantiveCompletionAnswer("  "))
    }
}
