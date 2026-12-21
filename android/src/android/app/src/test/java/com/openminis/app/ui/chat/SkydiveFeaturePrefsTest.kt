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
}
