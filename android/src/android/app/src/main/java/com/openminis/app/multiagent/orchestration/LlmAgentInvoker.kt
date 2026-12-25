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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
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
    private val retryDelayMs: (attempt: Int, retryAfterSeconds: Int?) -> Long = ::defaultRetryDelayMs,
    maxConcurrentRequestsPerProvider: Int = DEFAULT_PROVIDER_CONCURRENCY,
) : AgentInvoker {
    private val providerConcurrency = ProviderConcurrencyLimiter(maxConcurrentRequestsPerProvider)

    override suspend fun invoke(request: AgentInvocation): AgentInvocationResult {
        val fallbackId = request.fallbackModelId
        var selectedId = request.modelId ?: defaultModelId
        var totalAttempts = 0
        var consecutiveRateLimits = 0
        var isRetryAttempt = false
        while (totalAttempts < runPolicy.maxAttempts) {
            totalAttempts += 1
            val attemptModelId = selectedId
            request.onAttemptStart(totalAttempts, isRetryAttempt)
            isRetryAttempt = false
            onEvent(request.botId, RunEvent.Started(request.botId, totalAttempts))
            request.onAttemptTrace(totalAttempts, attemptModelId, "attempt_started", null)
            try {
                val result = withTimeout(request.timeoutMs.coerceAtMost(runPolicy.timeoutMs)) {
                    invokeOnce(request, attemptModelId, totalAttempts)
                }
                onEvent(request.botId, RunEvent.Completed(request.botId, result.latencyMs))
                request.onAttemptTrace(totalAttempts, attemptModelId, "attempt_completed", null)
                return result
            } catch (error: TimeoutCancellationException) {
                // A provider deadline is ambiguous: the request may already have been sent.
                // Do not retry or silently fall back. Caller cancellation remains cancellation.
                currentCoroutineContext().ensureActive()
                onEvent(request.botId, RunEvent.Failed(request.botId, "انتهت مهلة المحاولة", timedOut = true))
                val ambiguous = LLMError.AmbiguousTimeout(error)
                request.onAttemptTrace(totalAttempts, attemptModelId, "attempt_ambiguous_timeout", ambiguous.message)
                throw ambiguous
            } catch (error: Throwable) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                onEvent(request.botId, RunEvent.Failed(request.botId, error.message ?: "فشل الاستدعاء"))
                val llmError = error as? LLMError
                request.onAttemptTrace(totalAttempts, attemptModelId, "attempt_failed", error.message ?: error.javaClass.simpleName)

                val fallbackAllowed = llmError?.isFallbackable == true &&
                    llmError !is LLMError.AmbiguousTimeout && fallbackId != null && attemptModelId != fallbackId
                val retryable = llmError?.isSafeToRetryTeamRun == true
                val switchToFallback = fallbackAllowed &&
                    (!retryable || (llmError is LLMError.RateLimited && consecutiveRateLimits > 0))
                if (switchToFallback && totalAttempts < runPolicy.maxAttempts) {
                    selectedId = requireNotNull(fallbackId)
                    request.onAttemptTrace(totalAttempts, attemptModelId, "fallback_selected", llmError?.fallbackReason)
                    continue
                }
                if (retryable && totalAttempts < runPolicy.maxAttempts) {
                    if (llmError is LLMError.RateLimited) consecutiveRateLimits += 1
                    // The delay policy receives the ordinal of the attempt about to start.
                    delay(retryDelayMs(totalAttempts + 1, retryAfterSeconds(llmError)))
                    isRetryAttempt = true
                    continue
                }
                throw error
            }
        }
        throw IllegalStateException("Agent invocation exhausted its total attempt budget")
    }

    private fun retryAfterSeconds(error: LLMError?): Int? = when (error) {
        is LLMError.RateLimited -> error.retryAfterS
        is LLMError.TransientError -> error.retryAfterS
        else -> null
    }

    private suspend fun invokeOnce(request: AgentInvocation, modelId: String, attempt: Int): AgentInvocationResult {
        val provider = providersByModel[modelId] ?: error("No provider configured for model $modelId")
        val resolvedTools = TeamToolAllowList.resolve(request.allowedToolIds, toolsById.keys)
        val tools = resolvedTools.localToolIds.mapNotNull { toolsById[it] }
        val messages = listOf(LLMMessage(LLMMessage.Role.USER, request.userPrompt))
        val started = System.currentTimeMillis()
        // LLMResponse has no tool-call field. Use the streaming protocol whenever
        // tools are present so tool_use cannot become a false text-only success.
        if (!request.streaming && tools.isEmpty()) {
            val response = providerConcurrency.withPermit(provider.concurrencyKey) {
                provider.sendMessage(messages, request.systemPrompt, request.maxTokens, tools = tools)
            }
            return AgentInvocationResult(response.text, response.usage?.inputTokens ?: 0, response.usage?.outputTokens ?: 0, modelId, System.currentTimeMillis() - started)
        }
        val text = StringBuilder()
        var inputTokens = 0
        var outputTokens = 0
        val calls = mutableListOf<ToolCallRequest>()
        providerConcurrency.withPermit(provider.concurrencyKey) {
            provider.streamMessage(messages, request.systemPrompt, request.maxTokens, tools = tools).collect { chunk ->
                onChunk(request.botId, chunk)
                when (chunk) {
                    is LLMStreamChunk.Text -> {
                        text.append(chunk.text)
                        onEvent(request.botId, RunEvent.Delta(request.botId, chunk.text))
                    }
                    is LLMStreamChunk.Usage -> {
                        inputTokens = chunk.usage.inputTokens
                        outputTokens = chunk.usage.outputTokens
                        request.onUsage(attempt, inputTokens, outputTokens)
                    }
                    is LLMStreamChunk.ToolCallComplete -> calls += ToolCallRequest(chunk.id, chunk.name, chunk.args.toString())
                    else -> Unit
                }
            }
        }
        return AgentInvocationResult(text.toString(), inputTokens, outputTokens, modelId, System.currentTimeMillis() - started, calls)
    }
}

internal const val DEFAULT_PROVIDER_CONCURRENCY = 2

/** Identity-based gates make aliases of the same provider share one permit pool. */
internal class ProviderConcurrencyLimiter(private val permitsPerProvider: Int) {
    init { require(permitsPerProvider > 0) }

    private val gates = mutableMapOf<String, Semaphore>()

    private fun gate(providerKey: String): Semaphore = synchronized(gates) {
        gates.getOrPut(providerKey.trim().lowercase()) { Semaphore(permitsPerProvider) }
    }

    suspend fun <T> withPermit(providerKey: String, block: suspend () -> T): T = gate(providerKey).withPermit { block() }
}

internal const val MAX_TEAM_RETRY_DELAY_MS = 30_000L

internal fun defaultRetryDelayMs(attempt: Int, retryAfterSeconds: Int?): Long {
    // Attempt 2 is the first retry, so it keeps the 250 ms initial backoff.
    val exponential = (250L * (1L shl (attempt - 2).coerceIn(0, 4))).coerceAtMost(4_000L)
    val serverDelay = retryAfterSeconds?.coerceIn(0, (MAX_TEAM_RETRY_DELAY_MS / 1_000L).toInt())?.times(1_000L) ?: 0L
    val base = maxOf(exponential, serverDelay)
    val jitter = if (base == 0L) 0L else kotlin.random.Random.nextLong(0L, (base / 4L).coerceAtLeast(1L) + 1L)
    return (base + jitter).coerceAtMost(MAX_TEAM_RETRY_DELAY_MS)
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
