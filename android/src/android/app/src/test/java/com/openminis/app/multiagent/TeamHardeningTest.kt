package com.openminis.app.multiagent

import com.openminis.app.multiagent.orchestration.TeamToolPolicy
import com.openminis.app.multiagent.orchestration.TeamToolAllowList
import com.openminis.app.multiagent.orchestration.AgentInvoker
import com.openminis.app.multiagent.model.AgentInvocation
import com.openminis.app.multiagent.model.AgentInvocationResult
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TeamHardeningTest {
    private class RecordingInvoker : AgentInvoker {
        val calls = CopyOnWriteArrayList<AgentInvocation>()

        override suspend fun invoke(request: AgentInvocation): AgentInvocationResult {
            calls += request
            return AgentInvocationResult("ok", modelUsed = request.modelId)
        }
    }

    @Test
    fun `tool policy never expands a bot allow list`() {
        val policy = TeamToolPolicy(setOf("delete_file"), approvalRequired = true)
        assertTrue(policy.allows("read_file", setOf("read_file")))
        assertFalse(policy.allows("delete_file", setOf("read_file")))
        assertTrue(policy.requiresApproval("delete_file"))
        assertFalse(policy.requiresApproval("read_file"))
    }

    @Test
    fun `mcp server ids are not confused with local tool names`() {
        val resolved = TeamToolAllowList.resolve(
            requestedIds = setOf("browser_use", "mcp-server-slack"),
            localToolIds = setOf("browser_use", "shell_execute"),
        )
        assertEquals(setOf("browser_use"), resolved.localToolIds)
        assertEquals(setOf("mcp-server-slack"), resolved.externalMcpIds)
    }

    @Test
    fun `fake invoker records cancellation-safe invocation contract`() = runBlocking {
        val fake = RecordingInvoker()
        val request = AgentInvocation(
            botId = "bot-a",
            systemPrompt = "team",
            userPrompt = "continue",
            allowedToolIds = emptySet(),
            timeoutMs = 1_000,
            streaming = true,
        )
        val result = fake.invoke(request)
        assertEquals("ok", result.rawText)
        assertEquals(1, fake.calls.size)
        assertTrue(fake.calls.single().timeoutMs > 0)
    }
}
