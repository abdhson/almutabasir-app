package com.openminis.app.sandbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExecutionCoordinatorOutcomeTest {

    @Test
    fun `timeout is explicit and is not inferred from exit code 124`() {
        val timedOut = PersistentShellCommandResult(
            output = "partial output",
            exitCode = 124,
            timedOut = true,
        )
        val ordinaryExit124 = PersistentShellCommandResult(
            output = "ordinary output",
            exitCode = 124,
            timedOut = false,
        )

        assertTrue(timedOut.timedOut)
        assertFalse(ordinaryExit124.timedOut)
        assertEquals(
            "partial output\n$COMMAND_TIMEOUT_PARTIAL_SUFFIX",
            formatCommandOutcome(timedOut.output, timedOut.exitCode, timedOut.timedOut),
        )
        assertEquals(
            "ordinary output\n(exit code: 124)",
            formatCommandOutcome(ordinaryExit124.output, ordinaryExit124.exitCode, ordinaryExit124.timedOut),
        )
    }

    @Test
    fun `timeout with no captured output still clearly warns execution was partial`() {
        assertEquals(
            COMMAND_TIMEOUT_PARTIAL_SUFFIX,
            formatCommandOutcome(output = "", exitCode = 124, timedOut = true),
        )
    }

    @Test
    fun `existing exit code 124 suffix is not appended again`() {
        val output = "ordinary output\n(exit code: 124)"
        assertEquals(output, ensureExitCodeSuffixOnce(output, exitCode = 124, timedOut = false))
        assertEquals("ordinary output (exit code 124)", ensureExitCodeSuffixOnce("ordinary output", 124, false))
    }
}
