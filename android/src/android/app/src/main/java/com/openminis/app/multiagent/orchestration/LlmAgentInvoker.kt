package com.openminis.app.multiagent.orchestration

import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.data.model.LLMError
import com.openminis.app.data.model.LLMMessage
import com.openminis.app.data.model.LLMStreamChunk
import com.openminis.app.provider.LLMProvider
import com.openminis.app.tools.AgentTools
import com.openminis.app.multiagent.model.AgentInvocation
import com.openminis.app.multiagent.model.AgentInvocationResult
import com.openminis.app.multiagent.model.ToolCallRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import org.json.JSONObject

/** Production adapter; tool definitions are filtered before every provider call. */
class LlmAgentInvoker(
    private val providersByModel: Map<String, LLMProvider>,
    private val defaultModelId: String,
    private val toolsById: Map<String, AgentToolDefinition> = AgentTools.makeAgentTools().associateBy { it.name },
    private val maxAttempts: Int = 3,
    private val onChunk: suspend (String, LLMStreamChunk) -> Unit = { _, _ -> },
) : AgentInvoker {
    override suspend fun invoke(request: AgentInvocation): AgentInvocationResult {
        val primaryId = request.modelId ?: defaultModelId
        val fallbackId = request.fallbackModelId
        var lastError: Throwable? = null
        var selectedId = primaryId
        var attempt = 0
        while (attempt < maxAttempts) {
            try {
                return invokeOnce(request, selectedId)
            } catch (error: Throwable) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                lastError = error
                val llmError = error as? LLMError
                val fallbackAllowed = llmError?.isFallbackable == true && fallbackId != null && selectedId != fallbackId
                if (fallbackAllowed) {
                    selectedId = fallbackId!!
                    attempt = 0
                    continue
                }
                if (llmError?.isRetryable != true || ++attempt >= maxAttempts) break
                delay((250L * (1L shl (attempt - 1))).coerceAtMost(4_000L))
            }
        }
        throw lastError ?: IllegalStateException("Agent invocation failed")
    }

    private suspend fun invokeOnce(request: AgentInvocation, modelId: String): AgentInvocationResult {
        val provider = providersByModel[modelId] ?: error("No provider configured for model $modelId")
        val unknownToolIds = request.allowedToolIds - toolsById.keys
        require(unknownToolIds.isEmpty()) {
            "Unknown team tool ids: ${unknownToolIds.sorted().joinToString(", ")}"
        }
        val tools = request.allowedToolIds.mapNotNull { toolsById[it] }
        val messages = listOf(LLMMessage(LLMMessage.Role.USER, request.userPrompt))
        val started = System.currentTimeMillis()
        if (!request.streaming) {
            val response = provider.sendMessage(messages, request.systemPrompt, request.maxTokens, tools = tools)
            val stopReason = response.stopReason.orEmpty().lowercase()
            if (stopReason == "tool_use" || stopReason == "tool_calls" || stopReason == "function_call") {
                error("Provider returned $stopReason without tool-call details; retry with streaming enabled")
            }
            return AgentInvocationResult(response.text, response.usage?.inputTokens ?: 0, response.usage?.outputTokens ?: 0, modelId, System.currentTimeMillis() - started)
        }
        val text = StringBuilder()
        var inputTokens = 0
        var outputTokens = 0
        val calls = mutableListOf<ToolCallRequest>()
        provider.streamMessage(messages, request.systemPrompt, request.maxTokens, tools = tools).collect { chunk ->
            onChunk(request.botId, chunk)
            when (chunk) {
                is LLMStreamChunk.Text -> text.append(chunk.text)
                is LLMStreamChunk.Usage -> { inputTokens = chunk.usage.inputTokens; outputTokens = chunk.usage.outputTokens }
                is LLMStreamChunk.ToolCallComplete -> calls += ToolCallRequest(chunk.id, chunk.name, chunk.args.toString())
                else -> Unit
            }
        }
        return AgentInvocationResult(text.toString(), inputTokens, outputTokens, modelId, System.currentTimeMillis() - started, calls)
    }
}

/** Explicit allow-list and approval boundary for team tool calls. */
class TeamToolPolicy(
    private val destructiveToolIds: Set<String>,
    private val approvalRequired: Boolean,
) {
    fun allows(toolId: String, allowedToolIds: Set<String>): Boolean = toolId in allowedToolIds
    fun requiresApproval(toolId: String): Boolean = approvalRequired && toolId in destructiveToolIds
    fun isDestructive(toolId: String): Boolean = toolId in destructiveToolIds
}
