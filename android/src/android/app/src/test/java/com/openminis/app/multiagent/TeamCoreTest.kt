package com.openminis.app.multiagent

import com.openminis.app.multiagent.model.AgentTeamConfig
import com.openminis.app.multiagent.model.MessageKind
import com.openminis.app.multiagent.model.OrchestrationMode
import com.openminis.app.multiagent.model.TeamEnvelope
import com.openminis.app.multiagent.model.clamped
import com.openminis.app.multiagent.orchestration.TeamOutputParser
import com.openminis.app.multiagent.orchestration.TeamSafety
import com.openminis.app.multiagent.orchestration.defaultRetryDelayMs
import com.openminis.app.data.model.LLMError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TeamCoreTest {
    private val config = AgentTeamConfig("team", "team", captainBotId = "a", memberBotIds = listOf("a", "b"), maxRounds = 2, maxHopsPerTurn = 2)

    @Test fun `invalid json falls back without crash and extracts mentions`() {
        val envelope = TeamOutputParser.parse("@researcher check this result")
        assertEquals(MessageKind.HANDOFF, envelope.kind)
        assertEquals(listOf("@researcher"), envelope.mentions)
    }

    @Test fun `valid envelope preserves approval and updates`() {
        val envelope = TeamOutputParser.parse("""{"kind":"CRITIQUE","summary":"risk","message":"fix","needs_human_approval":true,"blackboard_updates":[{"category":"FACT","key":"x","value":"y"}]}""")
        assertEquals(MessageKind.CRITIQUE, envelope.kind)
        assertTrue(envelope.needsHumanApproval)
        assertEquals(1, envelope.blackboardUpdates.size)
    }

    @Test fun `safety blocks destructive tools and repeated output`() {
        val safety = TeamSafety(config)
        assertTrue(safety.beforeTool("delete", destructive = true).awaitingApproval)
        val response = TeamEnvelope(MessageKind.DRAFT, "same", "same")
        assertTrue(safety.recordEnvelope("a", response).allowed)
        assertTrue(safety.recordEnvelope("a", response).allowed)
        assertFalse(safety.recordEnvelope("a", response).allowed)
    }

    @Test fun `safety enforces hop limit`() {
        val safety = TeamSafety(config)
        assertTrue(safety.beforeHop().allowed)
        assertTrue(safety.beforeHop().allowed)
        assertFalse(safety.beforeHop().allowed)
    }

    @Test fun `safety enforces rounds and runtime resource defaults are compatible`() {
        assertTrue(TeamSafety(config).beforeRound(2).allowed)
        assertFalse(TeamSafety(config).beforeRound(3).allowed)
        assertEquals(24, config.maxApiCallsPerRun)
        assertEquals(12, config.maxRetriesPerRun)
        assertEquals(900, config.maxDurationSec)
        assertEquals(1, config.copy(maxApiCallsPerRun = -3, maxRetriesPerRun = -1, maxDurationSec = 0).clamped().maxApiCallsPerRun)
        assertEquals(0, config.copy(maxApiCallsPerRun = -3, maxRetriesPerRun = -1, maxDurationSec = 0).clamped().maxRetriesPerRun)
        assertEquals(1, config.copy(maxApiCallsPerRun = -3, maxRetriesPerRun = -1, maxDurationSec = 0).clamped().maxDurationSec)
    }

    @Test fun `team retry delay is exponential jittered and honors retry after`() {
        assertTrue(defaultRetryDelayMs(1, null) in 250L..312L)
        assertTrue(defaultRetryDelayMs(2, null) in 500L..625L)
        assertTrue(defaultRetryDelayMs(1, 3) in 3_000L..3_750L)
        assertTrue(LLMError.NetworkError(java.net.ConnectException()).isSafeToRetryTeamRun)
        assertFalse(LLMError.NetworkError(java.net.SocketTimeoutException()).isSafeToRetryTeamRun)
        assertFalse(LLMError.InvalidApiKey().isSafeToRetryTeamRun)
    }

    @Test fun `all orchestration modes are represented in the model contract`() {
        assertEquals(4, OrchestrationMode.values().size)
        assertTrue(OrchestrationMode.values().contains(OrchestrationMode.DEBATE_4PHASE))
        assertTrue(OrchestrationMode.values().contains(OrchestrationMode.GROUP_CHAT_MENTION))
        assertTrue(OrchestrationMode.values().contains(OrchestrationMode.ORCHESTRATOR_WORKER))
        assertTrue(OrchestrationMode.values().contains(OrchestrationMode.PIPELINE_SEQUENTIAL))
    }
}
