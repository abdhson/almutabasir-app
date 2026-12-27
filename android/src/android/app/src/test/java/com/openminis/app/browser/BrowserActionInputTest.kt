package com.openminis.app.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun `action marker repair is not applied to other fields`() {
        assertNull(
            BrowserActionInput.parse(
                """{"action":"navigate","coordinate_x":"<value#6dd60f6a>12"}""",
            ),
        )
        assertNull(
            BrowserActionInput.parse(
                """{"action":"navigate","reset":"<value#6dd60f6a>true"}""",
            ),
        )
    }

    @Test
    fun `optional integer fields reject numeric strings`() {
        INTEGER_FIELDS.forEach { field ->
            assertNull(
                "$field must reject a string",
                BrowserActionInput.parse("""{"action":"navigate","$field":"7"}"""),
            )
        }
    }

    @Test
    fun `optional integer fields reject fractional and out of range values`() {
        INTEGER_FIELDS.forEach { field ->
            assertNull(
                "$field must reject a fractional number",
                BrowserActionInput.parse("""{"action":"navigate","$field":7.5}"""),
            )
            assertNull(
                "$field must reject an out of range number",
                BrowserActionInput.parse("""{"action":"navigate","$field":2147483648}"""),
            )
        }
    }

    @Test
    fun `optional integer fields accept whole in range values`() {
        INTEGER_FIELDS.forEach { field ->
            assertTrue(
                "$field should accept an in-range whole number",
                BrowserActionInput.parse("""{"action":"navigate","$field":7}""") != null,
            )
        }
    }

    @Test
    fun `optional boolean fields reject non boolean values and accept actual booleans`() {
        BOOLEAN_FIELDS.forEach { field ->
            assertNull(
                "$field must reject a boolean-looking string",
                BrowserActionInput.parse("""{"action":"navigate","$field":"true"}"""),
            )
            assertNull(
                "$field must reject a number",
                BrowserActionInput.parse("""{"action":"navigate","$field":1}"""),
            )
            assertTrue(
                "$field should accept true",
                BrowserActionInput.parse("""{"action":"navigate","$field":true}""") != null,
            )
            assertTrue(
                "$field should accept false",
                BrowserActionInput.parse("""{"action":"navigate","$field":false}""") != null,
            )
        }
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

    private companion object {
        val INTEGER_FIELDS = listOf(
            "coordinate_x", "coordinate_y", "amount", "max_depth", "tab_id",
            "viewport_width", "viewport_height", "scroll_count", "timeout",
        )
        val BOOLEAN_FIELDS = listOf("reset", "fuzzy", "full_page")
    }
}
