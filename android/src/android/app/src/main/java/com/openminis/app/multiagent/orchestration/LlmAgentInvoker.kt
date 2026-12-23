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
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/** Production adapter; tool definitions are filtered before every provider call. */
class LlmAgentInvoker(
    private val providersByModel: Map<String, LLMProvider>,
    private val defaultModelId: String,
    private val toolsById: Map<String, AgentToolDefinition> = AgentTools.makeAgentTools().associateBy { it.name },
    private val maxAttempts: Int = 3,
    private val onChunk: suspend (String, LLMStreamChunk) -> Unit = { _, _ -> },
    private val onEvent: suspend (String, RunEvent) -> Unit = { _, _ -> },
    private val runPolicy: RunPolicy = RunPolicy(maxAttempts = maxAttempts),
) : AgentInvoker {
    override suspend fun invoke(request: AgentInvocation): AgentInvocationResult {
        val primaryId = request.modelId ?: defaultModelId
        val fallbackId = request.fallbackModelId
        var lastError: Throwable? = null
        var selectedId = primaryId
        var attempt = 0
        while (attempt < runPolicy.maxAttempts) {
            val currentAttempt = attempt + 1
            onEvent(request.botId, RunEvent.Started(request.botId, currentAttempt))
            try {
                val result = withTimeout(request.timeoutMs.coerceAtMost(runPolicy.timeoutMs)) {
                    invokeOnce(request, selectedId)
                }
                onEvent(request.botId, RunEvent.Completed(request.botId, result.latencyMs))
                return result
            } catch (error: TimeoutCancellationException) {
                lastError = error
                onEvent(request.botId, RunEvent.Failed(request.botId, "انتهت مهلة المحاولة", timedOut = true))
                if (++attempt >= runPolicy.maxAttempts) break
                delay((250L * (1L shl (attempt - 1))).coerceAtMost(4_000L))
            } catch (error: Throwable) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                lastError = error
                onEvent(request.botId, RunEvent.Failed(request.botId, error.message ?: "فشل الاستدعاء"))
                val llmError = error as? LLMError
                val fallbackAllowed = llmError?.isFallbackable == true && fallbackId != null && selectedId != fallbackId
                if (fallbackAllowed) {
                    val nextModel = fallbackId
                    if (nextModel == null) break
                    selectedId = nextModel
                    attempt = 0
                    continue
                }
                if (llmError?.isRetryable != true || ++attempt >= runPolicy.maxAttempts) break
                delay((250L * (1L shl (attempt - 1))).coerceAtMost(4_000L))
            }
        }
        throw lastError ?: IllegalStateException("Agent invocation failed")
    }

    private suspend fun invokeOnce(request: AgentInvocation, modelId: String): AgentInvocationResult {
        val provider = providersByModel[modelId] ?: error("No provider configured for model $modelId")
        val resolvedTools = TeamToolAllowList.resolve(request.allowedToolIds, toolsById.keys)
        val tools = resolvedTools.localToolIds.mapNotNull { toolsById[it] }
        val messages = listOf(LLMMessage(LLMMessage.Role.USER, request.userPrompt))
        val started = System.currentTimeMillis()
        // LLMResponse has no tool-call field. Use the streaming protocol whenever
        // tools are present so tool_use cannot become a false text-only success.
        if (!request.streaming && tools.isEmpty()) {
            val response = provider.sendMessage(messages, request.systemPrompt, request.maxTokens, tools = tools)
            return AgentInvocationResult(response.text, response.usage?.inputTokens ?: 0, response.usage?.outputTokens ?: 0, modelId, System.currentTimeMillis() - started)
        }
        val text = StringBuilder()
        var inputTokens = 0
        var outputTokens = 0
        val calls = mutableListOf<ToolCallRequest>()
        provider.streamMessage(messages, request.systemPrompt, request.maxTokens, tools = tools).collect { chunk ->
            onChunk(request.botId, chunk)
            when (chunk) {
                is LLMStreamChunk.Text -> {
                    text.append(chunk.text)
                    onEvent(request.botId, RunEvent.Delta(request.botId, chunk.text))
                }
                is LLMStreamChunk.Usage -> { inputTokens = chunk.usage.inputTokens; outputTokens = chunk.usage.outputTokens }
                is LLMStreamChunk.ToolCallComplete -> calls += ToolCallRequest(chunk.id, chunk.name, chunk.args.toString())
                else -> Unit
            }
        }
        return AgentInvocationResult(text.toString(), inputTokens, outputTokens, modelId, System.currentTimeMillis() - started, calls)
    }
}

data class TeamToolAllowList(val localToolIds: Set<String>, val externalMcpIds: Set<String>) {
    companion object {
        fun resolve(requestedIds: Set<String>, localToolIds: Set<String>): TeamToolAllowList {
            val local = requestedIds.intersect(localToolIds)
            return TeamToolAllowList(local, requestedIds - local)
        }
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

    companion object {
        /** أدوات محلية قد تغيّر البيانات أو تنفّذ أثراً خارجياً. */
        val DEFAULT_DESTRUCTIVE_TOOL_IDS: Set<String> = setOf(
            "shell_execute",
            "file_write",
            "file_edit",
            "browser_use",
            "memory_write",
        )
    }
}
