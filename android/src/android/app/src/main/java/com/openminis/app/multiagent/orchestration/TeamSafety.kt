package com.openminis.app.multiagent.orchestration

import com.openminis.app.multiagent.model.AgentTeamConfig
import com.openminis.app.multiagent.model.TeamEnvelope
import java.util.ArrayDeque

class TeamSafety(private val config: AgentTeamConfig) {
    data class Decision(val allowed: Boolean, val awaitingApproval: Boolean = false, val reason: String? = null)
    private val recent = ArrayDeque<String>()
    private var usedTokens = 0
    private var hops = 0

    @Synchronized
    fun shouldRetry(attempt: Int, error: Throwable): Boolean {
        val retryable = (error as? com.openminis.app.data.model.LLMError)?.isRetryable == true ||
            error.message?.contains("429") == true || Regex("\\b5\\d{2}\\b").containsMatchIn(error.message.orEmpty())
        return retryable && attempt < 3
    }

    @Synchronized
    fun retryDelayMs(attempt: Int): Long = (250L * (1L shl attempt.coerceIn(0, 4))).coerceAtMost(4_000L)

    @Synchronized
    fun beforeRound(round: Int): Decision = if (round > config.maxRounds) {
        Decision(false, reason = "maxRounds exceeded")
    } else Decision(true)

    @Synchronized
    fun beforeHop(): Decision {
        if (++hops > config.maxHopsPerTurn) return Decision(false, reason = "maxHopsPerTurn exceeded")
        return Decision(true)
    }

    @Synchronized
    fun beforeTool(toolId: String, destructive: Boolean): Decision =
        if (destructive && config.requireApprovalForDestructiveTools) {
            Decision(false, awaitingApproval = true, reason = "Human approval required for $toolId")
        } else Decision(true)

    @Synchronized
    fun recordTokens(input: Int, output: Int): Decision {
        usedTokens += (input + output).coerceAtLeast(0)
        return if (usedTokens > config.maxTokensPerRun) Decision(false, reason = "maxTokensPerRun exceeded") else Decision(true)
    }

    @Synchronized
    fun recordEnvelope(fromBotId: String, envelope: TeamEnvelope): Decision {
        val fingerprint = "$fromBotId|${envelope.kind}|${envelope.summary.trim().lowercase()}"
        recent.addLast(fingerprint)
        while (recent.size > 6) recent.removeFirst()
        val repeated = recent.count { it == fingerprint } >= 3
        return if (repeated) Decision(false, reason = "anti-loop detector stopped repeated exchange") else Decision(true)
    }

    @Synchronized
    fun resetTurn() {
        hops = 0
        usedTokens = 0
        recent.clear()
    }
}
