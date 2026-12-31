package com.openminis.app.live

import com.openminis.app.accessibility.GestureDispatchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class LiveCoordinateMapperTest {
    @Test
    fun mapsNormalizedCornersToDisplayPixelBounds() {
        assertEquals(LiveCoordinateMapper.PixelPoint(0f, 0f), LiveCoordinateMapper.map(0.0, 0.0, 1080, 2400))
        assertEquals(LiveCoordinateMapper.PixelPoint(1079f, 2399f), LiveCoordinateMapper.map(1000.0, 1000.0, 1080, 2400))
    }

    @Test
    fun clampsCoordinatesOutsideNormalizedRange() {
        assertEquals(LiveCoordinateMapper.PixelPoint(0f, 2399f), LiveCoordinateMapper.map(-40.0, 1200.0, 1080, 2400))
    }

    @Test
    fun requiresUsableDisplayDimensions() {
        assertThrows(IllegalArgumentException::class.java) { LiveCoordinateMapper.map(0.0, 0.0, 0, 100) }
    }

    @Test
    fun gestureResultsExposeDistinctPublicStates() {
        assertEquals(
            setOf("COMPLETED", "CANCELLED", "REJECTED", "TIMEOUT", "DISCONNECTED"),
            GestureDispatchResult.values().map { it.name }.toSet(),
        )
        assertEquals(null, gestureResultError(GestureDispatchResult.COMPLETED))
        assertEquals("gesture_cancelled", gestureResultError(GestureDispatchResult.CANCELLED))
        assertEquals("gesture_rejected", gestureResultError(GestureDispatchResult.REJECTED))
        assertEquals("gesture_timeout", gestureResultError(GestureDispatchResult.TIMEOUT))
        assertEquals("gesture_disconnected", gestureResultError(GestureDispatchResult.DISCONNECTED))
    }
}
