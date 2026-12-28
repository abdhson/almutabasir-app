package com.openminis.app.sandbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersistentShellMarkerTest {

    @Test
    fun `short complete lines are emitted without waiting for a full marker window`() {
        val result = scanPersistentShellMarker(
            previousTail = "",
            chunk = "first\n",
            marker = "marker003",
        )

        assertNull(result.exitCode)
        assertEquals("first\n", result.output)
        assertEquals("", result.carry)
    }

    @Test
    fun `marker split between chunks is detected and excluded from output`() {
        val marker = "a1b2c3d4"
        val expectedOutput = "command output\n" + "x".repeat(100)
        val endMarker = "__MINIS_DONE_${marker}_EXIT_0__"
        val split = endMarker.indexOf("_EXIT_") + 2
        val first = scanPersistentShellMarker(
            previousTail = "",
            chunk = expectedOutput + endMarker.substring(0, split),
            marker = marker,
        )

        assertNull(first.exitCode)
        assertTrue(first.carry.isNotEmpty())

        val second = scanPersistentShellMarker(
            previousTail = first.carry,
            chunk = endMarker.substring(split),
            marker = marker,
        )

        assertEquals(0, second.exitCode)
        assertEquals("", second.carry)
        assertEquals(expectedOutput, first.output + second.output)
    }
}
