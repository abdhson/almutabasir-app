package com.openminis.app.accessibility

import android.accessibilityservice.AccessibilityService
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenshotRateLimitTest {
    @Test fun classifiesOnlyTheFrameworkIntervalErrorAsRateLimited() {
        assertTrue(isScreenshotRateLimitError(AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT))
        assertFalse(isScreenshotRateLimitError(AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR))
    }
}
