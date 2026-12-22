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
}
