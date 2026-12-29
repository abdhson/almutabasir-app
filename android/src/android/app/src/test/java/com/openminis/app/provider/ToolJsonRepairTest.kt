package com.openminis.app.provider

import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.data.model.AgentToolParam
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolJsonRepairTest {

    private val tool = AgentToolDefinition(
        name = "length_tool",
        description = "Accepts an integer length",
        parameters = mapOf(
            "max_length" to AgentToolParam("integer", "Maximum length"),
            "timeout" to AgentToolParam("integer", "Timeout seconds"),
            "label" to AgentToolParam("string", "Optional label"),
        ),
        required = listOf("max_length"),
    )

    @Test
    fun `complete string integer is converted into a JSON number`() {
        val args = JSONObject("""{"max_length":"2000"}""")

        val repairs = ToolJsonRepair.repair("length_tool", args, null, listOf(tool))

        assertEquals(listOf("integer-coerce:max_length"), repairs)
        assertTrue(args.opt("max_length") is Number)
        assertEquals(2000, (args.opt("max_length") as Number).toInt())
    }

    @Test
    fun `plain and valid wrapped integer strings become Int before preflight`() {
        val args = JSONObject(
            """{"max_length":"<value#abc123>\n80000\n</value#abc123>","timeout":"<value#45e24f48>\n120"}""",
        )

        val repairs = ToolJsonRepair.repair("length_tool", args, null, listOf(tool))

        assertTrue(repairs.contains("integer-coerce:max_length"))
        assertTrue(repairs.contains("integer-coerce:timeout"))
        assertEquals(80_000, args.getInt("max_length"))
        assertEquals(120, args.getInt("timeout"))
        assertTrue(args.opt("max_length") is Int)
        assertTrue(args.opt("timeout") is Int)
    }

    @Test
    fun `nonnumeric fractional exponent and out of range strings are not converted`() {
        val invalidStrings = listOf(
            "many",
            "2.5",
            "2e3",
            " 2000",
            "2000 ",
            "+2000",
            "01",
            "2147483648",
            "-2147483649",
            "9223372036854775808",
        )

        for (value in invalidStrings) {
            val args = JSONObject().put("max_length", value)
            val repairs = ToolJsonRepair.repair("length_tool", args, null, listOf(tool))

            assertFalse("unexpected repair for '$value': $repairs", repairs.contains("integer-coerce:max_length"))
            assertTrue("'$value' should remain a string", args.opt("max_length") is String)
            assertEquals(value, args.optString("max_length"))
        }
    }

    @Test
    fun `fractional JSON number is left numeric for preflight to reject`() {
        val args = JSONObject("""{"max_length":2.5}""")

        val repairs = ToolJsonRepair.repair("length_tool", args, null, listOf(tool))

        assertTrue(repairs.isEmpty())
        assertTrue(args.opt("max_length") is Number)
        assertEquals(2.5, (args.opt("max_length") as Number).toDouble(), 0.0)
    }

    @Test
    fun `numeric integer arguments stay numeric during repair`() {
        val args = JSONObject("""{"max_length":2000,"label":7}""")

        val repairs = ToolJsonRepair.repair("length_tool", args, null, listOf(tool))

        assertTrue(repairs.isEmpty())
        // An integer already represented as a JSON number must not be changed;
        // optional fields are untouched by the legacy required-field strategy.
        assertTrue(args.opt("max_length") is Number)
        assertTrue(args.opt("label") is Number)
    }

    @Test
    fun `shell command truncation and fuzzy key repair are never used`() {
        val shell = AgentToolDefinition(
            name = "shell_execute",
            description = "Run an exact command",
            parameters = mapOf("command" to AgentToolParam("string", "Command")),
            required = listOf("command"),
        )
        val truncated = JSONObject()
        val truncationRepairs = ToolJsonRepair.repair(
            "shell_execute",
            truncated,
            """{"command":"rm -rf /tmp/example""",
            listOf(shell),
        )
        assertTrue(truncationRepairs.isEmpty())
        assertFalse(truncated.has("command"))

        val typo = JSONObject("""{"comand":"echo safe"}""")
        val typoRepairs = ToolJsonRepair.repair("shell_execute", typo, null, listOf(shell))
        assertTrue(typoRepairs.isEmpty())
        assertFalse(typo.has("command"))
        assertTrue(typo.has("comand"))
    }
}
