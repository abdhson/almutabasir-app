package com.openminis.app.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveAccessibilityActionRulesTest {
    @Test fun expectedPackageAllowsOnlyTheRequestedForegroundPackage() {
        assertTrue(LiveAccessibilityActionRules.packageMatches(null, "com.whatsapp"))
        assertTrue(LiveAccessibilityActionRules.packageMatches("com.whatsapp", "com.whatsapp"))
        assertFalse(LiveAccessibilityActionRules.packageMatches("com.whatsapp", "com.telegram"))
        assertFalse(LiveAccessibilityActionRules.packageMatches("com.whatsapp", null))
    }

    @Test fun staleSnapshotIsRejectedButOptionalSnapshotRemainsBackwardCompatible() {
        assertTrue(LiveAccessibilityActionRules.snapshotMatches(null, "current"))
        assertTrue(LiveAccessibilityActionRules.snapshotMatches("current", "current"))
        assertFalse(LiveAccessibilityActionRules.snapshotMatches("old", "current"))
    }

    @Test fun passwordOrNonEditableFieldsCannotReceiveSetText() {
        assertTrue(LiveAccessibilityActionRules.canSetText(password = false, editable = true))
        assertFalse(LiveAccessibilityActionRules.canSetText(password = true, editable = true))
        assertFalse(LiveAccessibilityActionRules.canSetText(password = false, editable = false))
    }

    @Test fun openAppAliasesResolveArabicAndEnglishNames() {
        assertEquals("com.whatsapp", LiveAccessibilityActionRules.packageAlias("WhatsApp"))
        assertEquals("com.whatsapp", LiveAccessibilityActionRules.packageAlias("واتساب"))
        assertEquals("org.telegram.messenger", LiveAccessibilityActionRules.packageAlias("تيليجرام"))
        assertEquals("com.google.android.youtube", LiveAccessibilityActionRules.packageAlias("YouTube"))
        assertEquals("com.android.settings", LiveAccessibilityActionRules.packageAlias("الإعدادات"))
        assertEquals(null, LiveAccessibilityActionRules.packageAlias("not-installed"))
    }

    @Test fun tapFallbackUsesOnePixelLineAndFiftyMillisecondGesture() {
        assertEquals(1201f, LiveAccessibilityActionRules.tapEndY(1200f), 0f)
        assertEquals(50L, LiveAccessibilityActionRules.TAP_GESTURE_DURATION_MS)
    }
}
