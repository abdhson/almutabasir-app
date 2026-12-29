package com.openminis.app.ui.chat

import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.data.model.AgentToolParam
import com.openminis.app.provider.ToolJsonRepair
import org.json.JSONObject
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-preflight-empty-string-allowed] Tests for `preflightValidateToolCall`.
 *
 * Mirrors iOS MinisTests/ToolPreflightTests.swift. The function is pure and
 * lives in ChatViewModel's companion precisely so these can run without
 * constructing a ChatViewModel.
 */
class ToolPreflightTest {

    private fun param(desc: String) = AgentToolParam(type = "string", description = desc)

    private val fileEdit = AgentToolDefinition(
        name = "file_edit",
        description = "Edit a file",
        parameters = mapOf(
            "path" to param("File path"),
            "old_string" to param("Text to replace"),
            "new_string" to param("The replacement text. Use empty string to delete old_string."),
        ),
        required = listOf("path", "old_string", "new_string"),
    )

    private val shellExecute = AgentToolDefinition(
        name = "shell_execute",
        description = "Run a shell command",
        parameters = mapOf(
            "command" to param("Command"),
            "timeout" to AgentToolParam("integer", "Timeout seconds"),
            "delay" to AgentToolParam("integer", "Delay seconds"),
        ),
        required = listOf("command"),
    )

    private val withToolTitle = AgentToolDefinition(
        name = "titled_tool",
        description = "Tool whose only required field is non-blocking",
        parameters = mapOf("tool_title" to param("Title")),
        required = listOf("tool_title"),
    )

    private val integerTool = AgentToolDefinition(
        name = "integer_tool",
        description = "Takes integer parameters",
        parameters = mapOf(
            "count" to AgentToolParam("integer", "Number of items"),
            "max_length" to AgentToolParam("integer", "Maximum length"),
            "timeout" to AgentToolParam("integer", "Timeout seconds"),
        ),
        required = listOf("count"),
    )

    private val booleanTool = AgentToolDefinition(
        name = "boolean_tool",
        description = "Takes a strict boolean",
        parameters = mapOf("enabled" to AgentToolParam("boolean", "Enabled")),
        required = listOf("enabled"),
    )

    private val tools = listOf(fileEdit, shellExecute, withToolTitle, integerTool, booleanTool)

    private fun validate(name: String, json: String): String? =
        ChatViewModel.preflightValidateToolCallImpl(name, JSONObject(json), tools)

    // ── The reported bug: empty new_string is the documented delete form ──

    @Test
    fun `file_edit with empty new_string is allowed`() {
        assertNull(
            validate("file_edit", """{"path":"/a.txt","old_string":"gone","new_string":""}"""),
        )
    }

    @Test
    fun `file_edit with whitespace-only new_string is allowed`() {
        // Replacing a block with a newline or spaces is a valid edit, not
        // stream corruption. The old .trim().isEmpty() rejected both.
        assertNull(
            validate("file_edit", """{"path":"/a.txt","old_string":"x","new_string":"\n"}"""),
        )
        assertNull(
            validate("file_edit", """{"path":"/a.txt","old_string":"x","new_string":"  "}"""),
        )
        assertNull(
            validate("file_edit", """{"path":"/a.txt","old_string":"x","new_string":"\t"}"""),
        )
    }

    @Test
    fun `file_edit with whitespace-only old_string is allowed`() {
        // old_string:"  " matches consecutive spaces — also a legitimate edit,
        // and it is NOT on the empty-string whitelist, proving the trim removal
        // is what permits it rather than the whitelist.
        assertNull(
            validate("file_edit", """{"path":"/a.txt","old_string":"  ","new_string":"y"}"""),
        )
    }

    @Test
    fun `file_edit missing new_string entirely is still blocked`() {
        val err = validate("file_edit", """{"path":"/a.txt","old_string":"x"}""")
        assertNotNull(err)
        assertTrue("got: $err", err!!.contains("new_string"))
    }

    // ── The whitelist is per-(tool, field), not blanket ──

    @Test
    fun `file_edit with empty old_string is still blocked`() {
        // Only new_string is whitelisted; an empty old_string matches nothing
        // and is a real error.
        val err = validate("file_edit", """{"path":"/a.txt","old_string":"","new_string":"y"}""")
        assertNotNull(err)
        assertTrue("got: $err", err!!.contains("old_string"))
    }

    @Test
    fun `file_edit with empty path is still blocked`() {
        val err = validate("file_edit", """{"path":"","old_string":"x","new_string":"y"}""")
        assertNotNull(err)
        assertTrue("got: $err", err!!.contains("path"))
    }

    @Test
    fun `shell_execute with empty command is still blocked`() {
        val err = validate("shell_execute", """{"command":""}""")
        assertNotNull(err)
        assertTrue("got: $err", err!!.contains("non-empty 'command'"))
        assertTrue("got: $err", err.contains("{\"command\": \"...\"}"))
    }

    @Test
    fun `shell_execute missing command names only received keys and never echoes values`() {
        val err = validate("shell_execute", """{"apiKey":"secret-value","tool_title":"Terminal"}""")
        assertNotNull(err)
        assertTrue("got: $err", err!!.contains("requires") && err.contains("'command'"))
        assertTrue("got: $err", err.contains("Keys received: apiKey, tool_title"))
        assertTrue("got: $err", err.contains("{\"command\": \"...\"}"))
        assertTrue("secret value leaked: $err", !err.contains("secret-value") && !err.contains("Terminal"))
    }

    @Test
    fun `shell_execute whitespace-only command is rejected without disclosing other arguments`() {
        val err = validate("shell_execute", """{"command":"   ","token":"hidden-token"}""")
        assertNotNull(err)
        assertTrue("got: $err", err!!.contains("Keys received: command, token"))
        assertTrue("secret value leaked: $err", !err.contains("hidden-token"))
    }

    @Test
    fun `malformed truncated tool JSON is rejected as empty and cannot provide a command`() {
        val truncated = """{"command":"pwd && ls"""
        val parsed = runCatching { JSONObject(truncated) }.getOrElse { JSONObject() }
        val err = ChatViewModel.preflightValidateToolCallImpl("shell_execute", parsed, tools)
        assertNotNull(err)
        assertTrue("got: $err", err!!.contains("Keys received: (none)"))
        assertTrue("truncated command must not be inferred or echoed", !err.contains("pwd") && !err.contains("ls"))
    }

    @Test
    fun `only a completed current-turn call can use a tool input snapshot`() {
        val previousTurnInputs = mapOf("call-old" to """{"command":"pwd"}""")
        assertTrue(!ChatViewModel.hasCompleteToolInput("call-old", emptySet(), previousTurnInputs))
        assertTrue(!ChatViewModel.hasCompleteToolInput("call-new", setOf("call-new"), previousTurnInputs))
        assertTrue(ChatViewModel.hasCompleteToolInput(
            "call-new", setOf("call-new"), previousTurnInputs + ("call-new" to "{}"),
        ))
    }

    @Test
    fun `the whitelist helper is scoped to the exact tool and field`() {
        assertTrue(ChatViewModel.preflightEmptyStringAllowed("file_edit", "new_string"))
        assertTrue(!ChatViewModel.preflightEmptyStringAllowed("file_edit", "old_string"))
        // Another tool must not inherit file_edit's allowance.
        assertTrue(!ChatViewModel.preflightEmptyStringAllowed("file_write", "new_string"))
        assertTrue(!ChatViewModel.preflightEmptyStringAllowed("shell_execute", "command"))
    }

    // ── JSON null counts as missing ──

    @Test
    fun `an explicit JSON null is treated as missing`() {
        // org.json reports has()==true for {"x":null} and opt() returns
        // JSONObject.NULL — not a String — so a null used to slip through both
        // checks and reach the tool as a non-String value.
        val err = validate("file_edit", """{"path":"/a.txt","old_string":"x","new_string":null}""")
        assertNotNull(err)
        assertTrue("got: $err", err!!.contains("new_string"))
    }

    @Test
    fun `a JSON null is missing even for a whitelisted field`() {
        // The whitelist permits "" as CONTENT; it does not make the field
        // optional.
        val err = validate("shell_execute", """{"command":null}""")
        assertNotNull(err)
        assertTrue("got: $err", err!!.contains("command"))
    }

    // ── Unchanged behaviour ──

    @Test
    fun `a well-formed call passes`() {
        assertNull(
            validate("file_edit", """{"path":"/a.txt","old_string":"x","new_string":"y"}"""),
        )
        assertNull(validate("shell_execute", """{"command":"ls"}"""))
    }

    @Test
    fun `empty args on a tool that requires fields is blocked`() {
        val err = validate("shell_execute", "{}")
        assertNotNull(err)
        assertTrue("got: $err", err!!.contains("Keys received: (none)"))
    }

    @Test
    fun `empty args are fine when every required field is non-blocking`() {
        // tool_title is skipped entirely, so nothing is actually enforced.
        assertNull(validate("titled_tool", "{}"))
    }

    @Test
    fun `a missing tool_title never blocks`() {
        assertNull(validate("titled_tool", """{"other":"value"}"""))
    }

    @Test
    fun `an unknown tool stays silent`() {
        // Dispatch already returns "Unknown tool: …"; preflight must not
        // double-fail.
        assertNull(validate("not_a_real_tool", "{}"))
        assertNull(validate("not_a_real_tool", """{"anything":""}"""))
    }

    @Test
    fun `multiple missing fields are all reported`() {
        val err = validate("file_edit", """{"path":"/a.txt"}""")
        assertNotNull(err)
        assertTrue("got: $err", err!!.contains("old_string"))
        assertTrue("got: $err", err.contains("new_string"))
    }

    @Test
    fun `non-string values are not subjected to the emptiness check`() {
        val numeric = AgentToolDefinition(
            name = "numeric_tool",
            description = "Takes a number",
            parameters = mapOf("count" to AgentToolParam("integer", "How many")),
            required = listOf("count"),
        )
        assertNull(
            ChatViewModel.preflightValidateToolCallImpl(
                "numeric_tool", JSONObject("""{"count":0}"""), listOf(numeric),
            ),
        )
    }

    @Test
    fun `integer schema accepts whole JSON numbers`() {
        assertNull(validate("integer_tool", """{"count":0,"max_length":2000}"""))
        // Schema integer is a mathematical value: a JSON number with a zero
        // fractional part remains an integer, unlike 2.5.
        assertNull(validate("integer_tool", """{"count":2.0}"""))
    }

    @Test
    fun `shell timeout decimal string repairs to integer and invalid string is rejected`() {
        val args = JSONObject("""{"command":"echo ok","timeout":"30"}""")
        ToolJsonRepair.repair("shell_execute", args, null, tools)
        assertTrue(args.opt("timeout") is Int)
        assertNull(ChatViewModel.preflightValidateToolCallImpl("shell_execute", args, tools))

        val error = validate("shell_execute", """{"command":"echo ok","timeout":"30s"}""")
        assertNotNull(error)
        assertTrue("got: $error", error!!.contains("timeout"))
        assertTrue("got: $error", error.contains("must be integer"))
        assertTrue("raw argument values should not be echoed", !error.contains("30s"))
    }

    @Test
    fun `strict boolean accepts only a JSON boolean and repair preserves its type`() {
        val args = JSONObject("""{"enabled":true}""")
        ToolJsonRepair.repair("boolean_tool", args, null, tools)
        assertTrue(args.opt("enabled") is Boolean)
        assertNull(ChatViewModel.preflightValidateToolCallImpl("boolean_tool", args, tools))

        val stringArgs = JSONObject("""{"enabled":"true"}""")
        ToolJsonRepair.repair("boolean_tool", stringArgs, null, tools)
        assertTrue(stringArgs.opt("enabled") is String)
        val error = ChatViewModel.preflightValidateToolCallImpl("boolean_tool", stringArgs, tools)
        assertNotNull(error)
        assertTrue("got: $error", error!!.contains("must be boolean"))
        assertTrue("raw argument values should not be echoed", !error.contains("true"))
    }

    @Test
    fun `plain and valid wrapped integer strings are repaired before preflight`() {
        val args = JSONObject(
            """{"count":"<value#abc123>\n2\n</value#abc123>","max_length":"2000","timeout":"<value#45e24f48>\n30"}""",
        )

        ToolJsonRepair.repair("integer_tool", args, null, tools)

        assertTrue(args.opt("count") is Int)
        assertTrue(args.opt("max_length") is Int)
        assertTrue(args.opt("timeout") is Int)
        assertNull(ChatViewModel.preflightValidateToolCallImpl("integer_tool", args, tools))
    }

    @Test
    fun `invalid integer wrapper is rejected with its reason code`() {
        val error = validate(
            "integer_tool",
            """{"count":"<value#abc123>2</value#def456>"}""",
        )

        assertNotNull(error)
        assertTrue("got: $error", error!!.contains("count"))
        assertTrue("got: $error", error.contains("hash_mismatch"))
    }

    @Test
    fun `integer schema rejects fractional JSON numbers with the field and cause`() {
        val err = validate("integer_tool", """{"count":2.5}""")
        assertNotNull(err)
        assertTrue("got: $err", err!!.contains("count"))
        assertTrue("got: $err", err.contains("must be integer"))
        assertTrue("got: $err", err.contains("number"))
        assertTrue("raw argument values should not be echoed", !err.contains("2.5"))
    }

    @Test
    fun `non-numeric string in an optional integer field is explicitly rejected`() {
        val err = validate("integer_tool", """{"count":1,"max_length":"many"}""")
        assertNotNull(err)
        assertTrue("got: $err", err!!.contains("max_length"))
        assertTrue("got: $err", err.contains("string"))
        assertTrue("raw argument values should not be echoed", !err.contains("many"))
    }

    @Test
    fun `preflight UI summary keeps a short human-readable reason`() {
        val reason = validate("integer_tool", """{"count":2.5}""")!!
        val summary = ChatViewModel.preflightUiSummary(reason)
        assertTrue(summary.startsWith(ChatViewModel.PREFLIGHT_UI_PREFIX))
        assertTrue(summary.contains("count"))
        assertTrue(summary.contains("must be integer"))
        assertTrue(!summary.contains("Blocked invalid tool call"))
    }
}
