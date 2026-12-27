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
    fun `mismatched hashes are rejected without calling RiskGate`() = runBlocking {
        var riskGateCalls = 0
        val result = checkShellCommandBeforeRiskGate(
            "<value#5e2c3703>echo hello</value#deadbeef>",
        ) {
            riskGateCalls++
        }

        assertTrue(result is ShellCommandGateCheck.Rejected)
        assertEquals(0, riskGateCalls)
    }

    @Test
    fun `missing embedded nested and empty wrappers are rejected without calling RiskGate`() = runBlocking {
        val invalidCommands = listOf(
            "<value#5e2c3703>echo hello",
            "echo <value#5e2c3703>inner</value#5e2c3703>",
            "<value#5e2c3703>echo <value#deadbeef>x</value#deadbeef></value#5e2c3703>",
            "<value#5e2c3703>\n  \n</value#5e2c3703>",
            "echo </value#5e2c3703>",
            "echo <value#bad",
        )

        for (command in invalidCommands) {
            var riskGateCalls = 0
            val result = checkShellCommandBeforeRiskGate(command) {
                riskGateCalls++
            }
            assertTrue("Expected rejection for: $command", result is ShellCommandGateCheck.Rejected)
            assertEquals("RiskGate must not receive: $command", 0, riskGateCalls)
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
