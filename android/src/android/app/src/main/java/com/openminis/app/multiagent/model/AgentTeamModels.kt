package com.openminis.app.multiagent.model

import java.util.UUID

enum class OrchestrationMode { DEBATE_4PHASE, GROUP_CHAT_MENTION, ORCHESTRATOR_WORKER, PIPELINE_SEQUENTIAL }
enum class TeamSessionStatus { IDLE, RUNNING, AWAITING_APPROVAL, PAUSED, COMPLETED, FAILED, CANCELLED, INTERRUPTED }
enum class SenderType { USER, AGENT, SYSTEM, ORCHESTRATOR }
enum class MessageKind { USER_PROMPT, PLAN, DRAFT, RESEARCH, CLAIM, CRITIQUE, HANDOFF, TOOL_REQUEST, TOOL_RESULT, SYNTHESIS, FINAL, ERROR, STATUS, DONE }
enum class TeamMessageStatus { PENDING, STREAMING, SENT, APPROVED, REJECTED, FAILED }
enum class BlackboardCategory { GOAL, CONSTRAINT, FACT, TASK, DECISION, ARTIFACT, OPEN_QUESTION, ERROR }
enum class SubTaskStatus { PENDING, RUNNING, DONE, FAILED, RETRYING, SKIPPED }
enum class MemoryScope { PRIVATE, TEAM_SHARED, BOTH }
enum class RoleTag { COORDINATOR, RESEARCHER, ENGINEER, CRITIC, GENERAL }

data class AgentTeamConfig(
    val id: String = UUID.randomUUID().toString(), val name: String, val description: String = "",
    val orchestrationMode: OrchestrationMode = OrchestrationMode.DEBATE_4PHASE,
    val captainBotId: String, val memberBotIds: List<String>, val autoSendEnabled: Boolean = true,
    val requireApprovalForDestructiveTools: Boolean = true, val maxRounds: Int = 3,
    val maxHopsPerTurn: Int = 6, val maxTokensPerRun: Int = 40_000, val maxCostUsdPerRun: Double? = null,
    val perAgentTimeoutSec: Int = 60, val showInternalDeliberationByDefault: Boolean = false,
    val maxApiCallsPerRun: Int = 24, val maxRetriesPerRun: Int = 12, val maxDurationSec: Int = 900,
    val createdAt: Long = System.currentTimeMillis(), val updatedAt: Long = System.currentTimeMillis(),
) {
    init {
        // Persisted teams still require 2..6 members in AgentTeamEditorSheet.
        // Unified chat may create an ephemeral one-member config for an isolated
        // bot target, so the runtime model must accept that narrowed execution.
        require(memberBotIds.size in 1..6) { "A team run must contain 1 to 6 bots" }
        require(captainBotId in memberBotIds) { "Captain must be a team member" }
        require(maxRounds in 1..10 && maxHopsPerTurn in 1..20)
        require(maxTokensPerRun > 0 && perAgentTimeoutSec > 0)
    }
}

data class TeamEnvelope(
    val kind: MessageKind, val summary: String, val message: String,
    val mentions: List<String> = emptyList(), val blackboardUpdates: List<BlackboardUpdate> = emptyList(),
    val needsHumanApproval: Boolean = false, val confidence: Double = 0.0, val done: Boolean = false,
)
data class BlackboardUpdate(val category: BlackboardCategory, val key: String, val value: String)

data class AgentRunTrace(
    val sessionId: String, val turnId: String, val actorBotId: String, val targetBotIds: List<String>,
    val event: String, val startedAt: Long, val durationMs: Long, val inputTokens: Int = 0,
    val outputTokens: Int = 0, val error: String? = null, val metadataJson: String? = null,
)

data class AgentInvocation(
    val botId: String, val systemPrompt: String, val userPrompt: String, val allowedToolIds: Set<String>,
    val timeoutMs: Long, val modelId: String? = null, val fallbackModelId: String? = null,
    val maxTokens: Int = 1_536, val streaming: Boolean = true,
    val onAttemptStart: suspend (attempt: Int, isRetry: Boolean) -> Unit = { _, _ -> },
    val onAttemptTrace: suspend (Int, String, String, String?) -> Unit = { _, _, _, _ -> },
    val onUsage: suspend (attempt: Int, inputTokens: Int, outputTokens: Int) -> Unit = { _, _, _ -> },
)

data class TeamSubTaskSpec(
    val id: String = UUID.randomUUID().toString(), val assignedBotId: String, val title: String,
    val instructions: String, val dependsOnTaskIds: List<String> = emptyList(), val maxRetries: Int = 2,
)

data class ToolCallRequest(val id: String, val toolId: String, val argumentsJson: String)

data class AgentInvocationResult(
    val rawText: String, val inputTokens: Int = 0, val outputTokens: Int = 0,
    val modelUsed: String? = null, val latencyMs: Long = 0L, val toolCalls: List<ToolCallRequest> = emptyList(),
)

fun AgentTeamConfig.clamped(): AgentTeamConfig = copy(
    maxRounds = maxRounds.coerceIn(1, 10), maxHopsPerTurn = maxHopsPerTurn.coerceIn(1, 20),
    maxTokensPerRun = maxTokensPerRun.coerceAtLeast(1), perAgentTimeoutSec = perAgentTimeoutSec.coerceAtLeast(1),
    maxApiCallsPerRun = maxApiCallsPerRun.coerceIn(1, 100), maxRetriesPerRun = maxRetriesPerRun.coerceIn(0, 50),
    maxDurationSec = maxDurationSec.coerceIn(1, 3_600),
)
