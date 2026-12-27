package com.openminis.app.tools

import com.openminis.app.browser.BrowserActionInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentToolsSchemaTest {
    private val definitions by lazy { AgentTools.makeAgentTools(supportsImageInput = false) }

    @Test
    fun `browser schema declares parser-compatible cookie keywords and screenshot option`() {
        val browser = definitions.single { it.name == "browser_use" }
        assertEquals("array", browser.parameters.getValue("keywords").type)
        assertEquals("string", browser.parameters.getValue("keywords").itemsType)
        assertEquals("string", browser.parameters.getValue("keywords").toJson()
            .getJSONObject("items").getString("type"))
        assertEquals("STRING", browser.parameters.getValue("keywords").toGeminiJson()
            .getJSONObject("items").getString("type"))
        assertEquals("boolean", browser.parameters.getValue("fuzzy").type)
        assertTrue(browser.parameters.getValue("fuzzy").description.contains("Defaults to false"))
        assertEquals("boolean", browser.parameters.getValue("full_page").type)
        assertFalse(browser.required.contains("full_page"))

        val parsed = BrowserActionInput.parse(
            """{"action":"get_cookies","keywords":["session"],"fuzzy":false,"full_page":true}""",
        )
        assertEquals(listOf("session"), parsed?.keywords)
        assertEquals(false, parsed?.fuzzy)
        assertEquals(true, parsed?.fullPage)
    }

    @Test
    fun `memory write schema exposes same target values and replace option as MemoryTools`() {
        val agentMemory = definitions.single { it.name == "memory_write" }
        val target = agentMemory.parameters.getValue("target")
        assertEquals("string", target.type)
        assertEquals(listOf("daily", "global", "user"), target.enumValues)
        assertEquals("boolean", agentMemory.parameters.getValue("replace").type)

        val memoryToolsSchema = MemoryTools.memoryWriteToolDefinition()
            .getJSONObject("input_schema")
            .getJSONObject("properties")
        val memoryTarget = memoryToolsSchema.getJSONObject("target")
        assertEquals(target.enumValues, (0 until memoryTarget.getJSONArray("enum").length())
            .map { memoryTarget.getJSONArray("enum").getString(it) })
        assertEquals("boolean", memoryToolsSchema.getJSONObject("replace").getString("type"))
        assertTrue(agentMemory.required.containsAll(listOf("tool_title", "content")))
    }

    @Test
    fun `shell schema describes persistent per-session state`() {
        val shell = definitions.single { it.name == "shell_execute" }
        assertTrue(shell.description.contains("persistent Linux shell for this session"))
        assertTrue(shell.description.contains("cwd and environment changes persist"))
        assertFalse(shell.description.contains("fresh process"))
    }
}
