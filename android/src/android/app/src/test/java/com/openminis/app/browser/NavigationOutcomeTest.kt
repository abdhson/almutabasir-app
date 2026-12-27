package com.openminis.app.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationOutcomeTest {
    @Test
    fun `successful completion retains navigation metadata`() {
        val result = navigationActionResult("Loaded example.com", NavigationOutcome())

        assertTrue(result.success)
        assertEquals("Loaded example.com", result.text)
    }

    @Test
    fun `main frame load failure is not reported as success`() {
        val result = navigationActionResult(
            "",
            NavigationOutcome(failureReason = "net::ERR_NAME_NOT_RESOLVED (code -2)"),
        )

        assertFalse(result.success)
        assertTrue(result.text.contains("Navigation failed"))
        assertTrue(result.text.contains("ERR_NAME_NOT_RESOLVED"))
    }

    @Test
    fun `navigation timeout is not reported as success`() {
        val result = navigationActionResult(
            "",
            NavigationOutcome(failureReason = "Timed out after 30000 ms"),
        )

        assertFalse(result.success)
        assertTrue(result.text.contains("Timed out"))
    }

    @Test
    fun `main frame http error includes status and reason phrase`() {
        val result = navigationActionResult(
            "",
            NavigationOutcome(
                failureReason = "Server returned an HTTP error",
                httpStatus = 503,
                httpReasonPhrase = "Service Unavailable",
            ),
        )

        assertFalse(result.success)
        assertTrue(result.text.contains("HTTP 503"))
        assertTrue(result.text.contains("Service Unavailable"))
    }
}
