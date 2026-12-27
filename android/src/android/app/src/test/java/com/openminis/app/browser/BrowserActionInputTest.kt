package com.openminis.app.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserActionInputTest {

    @Test
    fun `token marker and newline artefacts are removed from action`() {
        val input = BrowserActionInput.parse(
            "{\"action\":\"<value#6dd60f6a>nnavigate\",\"url\":\"https://example.com\"}"
        )

        assertEquals(BrowserAction.NAVIGATE, input?.action)
    }

    @Test
    fun `clean action remains unchanged`() {
        val input = BrowserActionInput.parse("{\"action\":\"navigate\"}")

        assertEquals(BrowserAction.NAVIGATE, input?.action)
    }

    @Test
    fun `unknown action remains rejected`() {
        assertNull(BrowserActionInput.parse("{\"action\":\"<value#6dd60f6a>xnavigate\"}"))
        assertNull(BrowserActionInput.parse("{\"action\":\"not-a-browser-action\"}"))
    }

    @Test
    fun `cookie summary retains names but never includes values`() {
        val summary = summarizeCookieHeader(
            url = "https://example.com/",
            rawCookieHeader = "session=secret-session-token; theme=dark",
            keywords = null,
            fuzzy = false,
        )

        org.junit.Assert.assertTrue(summary.contains("session"))
        org.junit.Assert.assertTrue(summary.contains("theme"))
        org.junit.Assert.assertFalse(summary.contains("secret-session-token"))
        org.junit.Assert.assertFalse(summary.contains("dark"))
    }

    @Test
    fun `cookie keywords accept parser array format and fuzzy defaults false`() {
        val input = BrowserActionInput.parse(
            """{"action":"get_cookies","keywords":["sess","theme"]}""",
        )

        assertEquals(listOf("sess", "theme"), input?.keywords)
        assertEquals(false, input?.fuzzy)
    }
}
