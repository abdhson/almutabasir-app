package com.openminis.app.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveFrameGeometryTest {
    @Test fun portraitAndLandscapeFramesKeepAspectRatioAndStayWithin768Pixels() {
        val portrait = LiveFrameGeometry.scaledSize(1080, 2400)
        val landscape = LiveFrameGeometry.scaledSize(2400, 1080)
        assertEquals(LiveFrameGeometry.Size(346, 768), portrait)
        assertEquals(LiveFrameGeometry.Size(768, 346), landscape)
        assertTrue(maxOf(portrait.width, portrait.height) <= 768)
        assertTrue(maxOf(landscape.width, landscape.height) <= 768)
        assertEquals(1080.0 / 2400.0, portrait.width.toDouble() / portrait.height, 0.002)
    }

    @Test fun badgeBoundsScaleWithTheSameScreenToFrameRatio() {
        val target = LiveFrameGeometry.scaledSize(1080, 2400)
        val bounds = LiveFrameGeometry.scaleBounds(listOf(100, 200, 300, 400), 1080, 2400, target)
        assertEquals(32.0f, bounds.left, 0.1f)
        assertEquals(64.0f, bounds.top, 0.1f)
        assertEquals(96.0f, bounds.right, 0.12f)
        assertEquals(128.0f, bounds.bottom, 0.1f)
    }

    @Test fun framesWithinTheMaxSideAreNotUpscaled() {
        assertEquals(LiveFrameGeometry.Size(360, 768), LiveFrameGeometry.scaledSize(360, 768))
    }
}
