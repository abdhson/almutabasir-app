package com.openminis.app.util

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StrictJsonValuesTest {

    @Test
    fun `optional integer returns null when absent and accepts whole in range numbers`() {
        assertNull(StrictJsonValues.optionalInt(JSONObject(), "value"))
        assertEquals(0, StrictJsonValues.optionalInt(JSONObject("""{"value":0}"""), "value"))
        assertEquals(Int.MIN_VALUE, StrictJsonValues.optionalInt(JSONObject("""{"value":-2147483648}"""), "value"))
        assertEquals(Int.MAX_VALUE, StrictJsonValues.optionalInt(JSONObject("""{"value":2147483647}"""), "value"))
        // A decimal-form JSON number is accepted only when its numeric value is whole.
        assertEquals(12, StrictJsonValues.optionalInt(JSONObject("""{"value":12.0}"""), "value"))
    }

    @Test
    fun `optional integer rejects strings fractions and out of range numbers`() {
        listOf(
            """{"value":"12"}""",
            """{"value":12.5}""",
            """{"value":2147483648}""",
            """{"value":-2147483649}""",
            """{"value":null}""",
        ).forEach { json ->
            try {
                StrictJsonValues.optionalInt(JSONObject(json), "value")
                throw AssertionError("Expected strict integer validation to reject $json")
            } catch (expected: IllegalArgumentException) {
                // Expected: malformed present values are not treated as absent/defaulted.
            }
        }
    }

    @Test
    fun `integer text parser accepts canonical values and rejects fractions and overflow`() {
        assertEquals(30, StrictJsonValues.parseIntegerText("timeout", "30"))
        assertEquals(Int.MIN_VALUE, StrictJsonValues.parseIntegerText("offset", "-2147483648"))
        listOf("2.5", "01", "+1", "1e2", "2147483648", "-2147483649").forEach { text ->
            try {
                StrictJsonValues.parseIntegerText("value", text)
                throw AssertionError("Expected strict integer text validation to reject input")
            } catch (expected: IllegalArgumentException) {
                // Expected: CLI numeric text must be canonical and in Int range.
            }
        }
    }

    @Test
    fun `optional boolean returns null when absent and accepts only actual booleans`() {
        assertNull(StrictJsonValues.optionalBoolean(JSONObject(), "value"))
        assertEquals(true, StrictJsonValues.optionalBoolean(JSONObject("""{"value":true}"""), "value"))
        assertEquals(false, StrictJsonValues.optionalBoolean(JSONObject("""{"value":false}"""), "value"))

        listOf(
            """{"value":"true"}""",
            """{"value":1}""",
            """{"value":null}""",
        ).forEach { json ->
            try {
                StrictJsonValues.optionalBoolean(JSONObject(json), "value")
                throw AssertionError("Expected strict Boolean validation to reject $json")
            } catch (expected: IllegalArgumentException) {
                // Expected: malformed present values are not treated as absent/defaulted.
            }
        }
    }
}
