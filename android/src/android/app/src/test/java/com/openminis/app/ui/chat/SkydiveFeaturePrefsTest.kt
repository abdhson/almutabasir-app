package com.openminis.app.ui.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkydiveFeaturePrefsTest {
    @Test
    fun entryVisibilityFollowsSwitchState() {
        assertFalse(SkydiveFeaturePrefs.shouldShowEntry(enabled = false))
        assertTrue(SkydiveFeaturePrefs.shouldShowEntry(enabled = true))
    }

    @Test
    fun cardAndErrorAreHiddenWhenSwitchIsOff() {
        assertFalse(SkydiveFeaturePrefs.shouldShowCard(enabled = false, active = true, hasError = true))
        assertFalse(SkydiveFeaturePrefs.shouldShowCard(enabled = false, active = false, hasError = true))
        assertTrue(SkydiveFeaturePrefs.shouldShowCard(enabled = true, active = true, hasError = false))
        assertTrue(SkydiveFeaturePrefs.shouldShowCard(enabled = true, active = false, hasError = true))
        assertFalse(SkydiveFeaturePrefs.shouldShowCard(enabled = true, active = false, hasError = false))
    }

    @Test
    fun inlineErrorBannerExposesDismissContract() {
        val source = java.io.File(
            "src/main/java/com/openminis/app/ui/chat/ChatAssistantMessageUI.kt",
        ).readText()
        assertTrue(source.contains("onDismiss: (() -> Unit)? = null"))
        assertTrue(source.contains("contentDescription = \"إغلاق الخطأ\""))
    }
}
