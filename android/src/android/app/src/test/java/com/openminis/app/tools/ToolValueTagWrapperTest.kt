package com.openminis.app.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolValueTagWrapperTest {
    @Test
    fun `file_write path wrapper preserves the absolute leading slash and leaves content untouched`() {
        val json = org.json.JSONObject(
            """{"path":"<value#45e24f48>\n/tmp/report.txt\n</value#45e24f48>","content":"<value#45e24f48>literal file content</value#45e24f48>"}""",
        )
        val result = unwrapToolValueTag(json.optString("path"))

        assertTrue(result is ToolValueTagResult.Ready)
        assertEquals("/tmp/report.txt", (result as ToolValueTagResult.Ready).value)
        assertEquals("<value#45e24f48>literal file content</value#45e24f48>", json.optString("content"))
    }

    @Test
    fun `single opening path prefix is unwrapped without removing its leading slash`() {
        val result = unwrapToolValueTag("<value#45e24f48>\n/var/minis/workspace/out.txt")

        assertTrue(result is ToolValueTagResult.Ready)
        assertEquals("/var/minis/workspace/out.txt", (result as ToolValueTagResult.Ready).value)
    }

    @Test
    fun `mismatched nested and stray tags are rejected with reason codes`() {
        val invalid = listOf(
            "<value#abc> /tmp/a </value#def>" to "hash_mismatch",
            "<value#abc>/tmp/<value#def>x</value#def></value#abc>" to "nested_tag",
            "</value#abc>" to "stray_closing_tag",
            "before <value#abc>/tmp/a" to "inner_tag",
        )

        for ((raw, reason) in invalid) {
            val result = unwrapToolValueTag(raw)
            assertTrue("expected rejection for $raw", result is ToolValueTagResult.Rejected)
            assertEquals(reason, (result as ToolValueTagResult.Rejected).reasonCode)
        }
    }

    @Test
    fun `ordinary path remains unchanged`() {
        val raw = "/tmp/plain.txt"
        val result = unwrapToolValueTag(raw)

        assertTrue(result is ToolValueTagResult.Ready)
        assertEquals(raw, (result as ToolValueTagResult.Ready).value)
        assertFalse(result.wasUnwrapped)
    }
}
