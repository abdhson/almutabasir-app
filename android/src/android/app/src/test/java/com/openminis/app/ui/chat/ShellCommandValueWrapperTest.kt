package com.openminis.app.ui.chat

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellCommandValueWrapperTest {
    @Test
    fun `balanced multiline wrapper is unwrapped before RiskGate`() = runBlocking {
        val commandsSeenByRiskGate = mutableListOf<String>()
        val result = checkShellCommandBeforeRiskGate(
            "<value#5e2c3703>\necho hello\n</value#5e2c3703>",
        ) { command ->
            commandsSeenByRiskGate += command
            "allowed"
        }

        assertTrue(result is ShellCommandGateCheck.Allowed)
        val allowed = result as ShellCommandGateCheck.Allowed
        assertEquals("echo hello", allowed.command)
        assertEquals("echo hello", commandsSeenByRiskGate.single())
        assertEquals("allowed", allowed.gateResult)
        assertTrue(allowed.wasUnwrapped)
    }

    @Test
    fun `balanced wrapper without newlines is unwrapped`() = runBlocking {
        val result = checkShellCommandBeforeRiskGate(
            "<value#5e2c3703>echo hello</value#5e2c3703>",
        ) { it }

        assertTrue(result is ShellCommandGateCheck.Allowed)
        val allowed = result as ShellCommandGateCheck.Allowed
        assertEquals("echo hello", allowed.command)
        assertEquals("echo hello", allowed.gateResult)
        assertTrue(allowed.wasUnwrapped)
    }

    @Test
    fun `balanced CRLF wrapper preserves blank lines quoted content and surrounding whitespace`() = runBlocking {
        val command = "printf '%s' \"hello\"\r\n\r\necho done"
        val result = checkShellCommandBeforeRiskGate(
            " \t<value#AbC123>\r\n$command\r\n</value#AbC123> \t",
        ) { it }

        assertTrue(result is ShellCommandGateCheck.Allowed)
        val allowed = result as ShellCommandGateCheck.Allowed
        assertEquals(command, allowed.command)
        assertEquals(command, allowed.gateResult)
    }

    @Test
    fun `single opening prefix is unwrapped and passed to RiskGate`() = runBlocking {
        val commandsSeenByRiskGate = mutableListOf<String>()
        val result = checkShellCommandBeforeRiskGate("<value#45e24f48>\nls -la") { command ->
            commandsSeenByRiskGate += command
            "allowed"
        }

        assertTrue(result is ShellCommandGateCheck.Allowed)
        val allowed = result as ShellCommandGateCheck.Allowed
        assertEquals("ls -la", allowed.command)
        assertEquals("ls -la", commandsSeenByRiskGate.single())
        assertEquals("allowed", allowed.gateResult)
        assertTrue(allowed.wasUnwrapped)
    }

    @Test
    fun `opening prefix with a multiline command is unwrapped and passed to RiskGate`() = runBlocking {
        val expectedCommand = "pwd\nls -la"
        val commandsSeenByRiskGate = mutableListOf<String>()
        val result = checkShellCommandBeforeRiskGate("<value#45e24f48>\n$expectedCommand") { command ->
            commandsSeenByRiskGate += command
            "allowed"
        }

        assertTrue(result is ShellCommandGateCheck.Allowed)
        val allowed = result as ShellCommandGateCheck.Allowed
        assertEquals(expectedCommand, allowed.command)
        assertEquals(expectedCommand, commandsSeenByRiskGate.single())
        assertEquals("allowed", allowed.gateResult)
        assertTrue(allowed.wasUnwrapped)
    }

    @Test
    fun `stray closing tag is rejected with a precise reason before RiskGate`() = runBlocking {
        var riskGateCalls = 0
        val result = checkShellCommandBeforeRiskGate("ls -la </value#45e24f48>") {
            riskGateCalls++
        }

        assertTrue(result is ShellCommandGateCheck.Rejected)
        assertEquals("stray_closing_tag", (result as ShellCommandGateCheck.Rejected).reasonCode)
        assertEquals(0, riskGateCalls)
    }

    @Test
    fun `mismatched hashes are rejected with a precise reason before RiskGate`() = runBlocking {
        var riskGateCalls = 0
        val result = checkShellCommandBeforeRiskGate(
            "<value#5e2c3703>echo hello</value#deadbeef>",
        ) {
            riskGateCalls++
        }

        assertTrue(result is ShellCommandGateCheck.Rejected)
        assertEquals("hash_mismatch", (result as ShellCommandGateCheck.Rejected).reasonCode)
        assertEquals(0, riskGateCalls)
    }

    @Test
    fun `embedded and nested tags are rejected before RiskGate`() = runBlocking {
        val invalidCases = listOf(
            "echo <value#5e2c3703>inner</value#5e2c3703>" to "inner_tag",
            "<value#5e2c3703>echo <value#deadbeef>x</value#deadbeef></value#5e2c3703>" to "nested_tag",
        )

        for ((command, expectedReason) in invalidCases) {
            var riskGateCalls = 0
            val result = checkShellCommandBeforeRiskGate(command) {
                riskGateCalls++
            }
            assertTrue("Expected rejection for tagged command", result is ShellCommandGateCheck.Rejected)
            assertEquals(expectedReason, (result as ShellCommandGateCheck.Rejected).reasonCode)
            assertEquals(0, riskGateCalls)
        }
    }

    @Test
    fun `empty and malformed wrappers are rejected before RiskGate`() = runBlocking {
        val invalidCommands = listOf(
            "<value#5e2c3703>\n  \n</value#5e2c3703>" to "empty_value",
            "<value#bad" to "malformed_tag",
        )

        for ((command, expectedReason) in invalidCommands) {
            var riskGateCalls = 0
            val result = checkShellCommandBeforeRiskGate(command) {
                riskGateCalls++
            }
            assertTrue("Expected rejection for tagged command", result is ShellCommandGateCheck.Rejected)
            assertEquals(expectedReason, (result as ShellCommandGateCheck.Rejected).reasonCode)
            assertEquals(0, riskGateCalls)
        }
    }

    @Test
    fun `ordinary shell command is unchanged and passed to RiskGate`() = runBlocking {
        val rawCommand = "echo hello && printf 'done\\n'"
        val commandsSeenByRiskGate = mutableListOf<String>()
        val result = checkShellCommandBeforeRiskGate(rawCommand) { command ->
            commandsSeenByRiskGate += command
            "allowed"
        }

        assertTrue(result is ShellCommandGateCheck.Allowed)
        val allowed = result as ShellCommandGateCheck.Allowed
        assertEquals(rawCommand, allowed.command)
        assertEquals(rawCommand, commandsSeenByRiskGate.single())
        assertFalse(allowed.wasUnwrapped)
    }
}
