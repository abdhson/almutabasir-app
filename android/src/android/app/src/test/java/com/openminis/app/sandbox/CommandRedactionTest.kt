package com.openminis.app.sandbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ShellExecutor used to log the command text on three paths. Those logs are the
 * highest-volume source of secrets on the device: pasted `curl` calls, exported
 * API keys, clone URLs with embedded tokens. These tests pin what may survive.
 */
class CommandRedactionTest {

    private val secrets = listOf(
        "sk-live-9f8e7d6c5b4a",
        "hunter2",
        "ghp_1234567890abcdef",
        "AKIAIOSFODNN7EXAMPLE",
    )

    @Test
    fun `credentials never appear in the summary`() {
        val commands = listOf(
            "export OPENAI_API_KEY=sk-live-9f8e7d6c5b4a && ./run.sh",
            "curl -H 'Authorization: Bearer hunter2' https://example.test",
            "git clone https://abdhson:ghp_1234567890abcdef@github.com/x/y.git",
            "aws s3 ls --access-key AKIAIOSFODNN7EXAMPLE",
        )
        for (command in commands) {
            val summary = CommandRedaction.summary(command)
            for (secret in secrets) {
                assertFalse("$secret leaked into: $summary", summary.contains(secret))
            }
            assertFalse("the raw command leaked into: $summary", summary.contains(command))
        }
    }

    @Test
    fun `the summary keeps the diagnostics that make a log line useful`() {
        val command = "python3 -c 'print(1)'"
        val summary = CommandRedaction.summary(command)

        assertTrue(summary, summary.contains("length=${command.length}"))
        assertTrue(summary, summary.contains("program=python3"))
        assertTrue(summary, summary.contains("sha256="))
        assertTrue(summary, summary.contains("sensitive=no"))
    }

    @Test
    fun `the same command has a stable digest and different commands do not`() {
        assertEquals(CommandRedaction.summary("ls -la"), CommandRedaction.summary("ls -la"))
        assertNotEquals(CommandRedaction.summary("ls -la"), CommandRedaction.summary("ls -l"))
    }

    @Test
    fun `credential-shaped commands are flagged`() {
        assertTrue(CommandRedaction.looksSensitive("curl -H 'Authorization: Bearer x'"))
        assertTrue(CommandRedaction.looksSensitive("export OPENAI_API_KEY=x"))
        assertTrue(CommandRedaction.looksSensitive("mysql --password=x"))
        assertTrue(CommandRedaction.looksSensitive("echo \$GITHUB_TOKEN"))
        assertFalse(CommandRedaction.looksSensitive("ls -la /var/minis"))
        assertFalse(CommandRedaction.looksSensitive("python3 script.py"))
    }

    /**
     * The first word is only reported when it cannot be a value. `TOKEN=abc` as
     * argv0 is an assignment, and a path or URL can carry credentials.
     */
    @Test
    fun `a value in argv0 is never reported as a program`() {
        assertTrue(CommandRedaction.summary("TOKEN=abc123 ./run").contains("program=?"))
        assertTrue(CommandRedaction.summary("/usr/bin/python3 script.py").contains("program=?"))
        assertTrue(CommandRedaction.summary("https://user:pass@host/x").contains("program=?"))
        assertTrue(CommandRedaction.summary("").contains("length=0"))
    }
}
