package com.openminis.app.multiagent

import com.openminis.app.data.model.LLMError
import com.openminis.app.data.model.LLMMessage
import com.openminis.app.data.model.LLMModel
import com.openminis.app.data.model.LLMResponse
import com.openminis.app.data.model.ThinkingLevel
import com.openminis.app.multiagent.model.AgentInvocation
import com.openminis.app.multiagent.orchestration.LlmAgentInvoker
import com.openminis.app.multiagent.orchestration.RunPolicy
import com.openminis.app.provider.LLMProvider
import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.data.model.LLMStreamChunk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class LlmAgentInvokerRetryTest {
    @Test fun `temporary failure retries once and forwards Retry-After to delay policy`() = runBlocking {
        val calls = AtomicInteger()
        val observed = mutableListOf<Pair<Int, Int?>>()
        val gates = mutableListOf<Pair<Int, Boolean>>()
        val provider = FakeProvider { if (calls.incrementAndGet() == 1) throw LLMError.TransientError("server busy", retryAfterS = 2) else response("ok") }
        val invoker = LlmAgentInvoker(mapOf("primary" to provider), "primary", runPolicy = RunPolicy(maxAttempts = 3), retryDelayMs = { attempt, hint -> observed += attempt to hint; 0L })
        assertEquals("ok", invoker.invoke(request().copy(onAttemptStart = { attempt, retry -> gates += attempt to retry })).rawText)
        assertEquals(2, calls.get())
        assertEquals(listOf(2 to 2), observed)
        assertEquals(listOf(1 to false, 2 to true), gates)
    }

    @Test fun `typed rate limit and transient server failures stop at the configured attempt cap`() = runBlocking {
        for (failure in listOf(LLMError.RateLimited(retryAfterS = 1), LLMError.TransientError("HTTP 500"))) {
            val calls = AtomicInteger()
            val invoker = LlmAgentInvoker(
                mapOf("primary" to FakeProvider { calls.incrementAndGet(); throw failure }),
                "primary", runPolicy = RunPolicy(maxAttempts = 3), retryDelayMs = { _, _ -> 0L },
            )
            val result = runCatching { invoker.invoke(request()) }
            assertTrue(result.exceptionOrNull() is LLMError)
            assertEquals(3, calls.get())
        }
    }

    @Test fun `auth error is not retried and fallback remains one separately counted attempt`() = runBlocking {
        val primaryCalls = AtomicInteger()
        val fallbackCalls = AtomicInteger()
        val invoker = LlmAgentInvoker(
            mapOf("primary" to FakeProvider { primaryCalls.incrementAndGet(); throw LLMError.InvalidApiKey() }, "fallback" to FakeProvider { fallbackCalls.incrementAndGet(); response("fallback") }),
            "primary", runPolicy = RunPolicy(maxAttempts = 3), retryDelayMs = { _, _ -> error("auth must not backoff") },
        )
        assertEquals("fallback", invoker.invoke(request(fallback = "fallback")).rawText)
        assertEquals(1, primaryCalls.get())
        assertEquals(1, fallbackCalls.get())
    }

    @Test fun `timeout after dispatch is ambiguous and never retries or falls back`() = runBlocking {
        val primaryCalls = AtomicInteger()
        val fallbackCalls = AtomicInteger()
        val invoker = LlmAgentInvoker(
            mapOf("primary" to FakeProvider { primaryCalls.incrementAndGet(); delay(200); response("late") }, "fallback" to FakeProvider { fallbackCalls.incrementAndGet(); response("wrong") }),
            "primary", runPolicy = RunPolicy(timeoutMs = 20, maxAttempts = 3),
        )
        val error = runCatching { invoker.invoke(request(timeoutMs = 20, fallback = "fallback")) }.exceptionOrNull()
        assertTrue(error is LLMError.AmbiguousTimeout)
        assertEquals(1, primaryCalls.get())
        assertEquals(0, fallbackCalls.get())
    }

    @Test fun `fallback shares the total attempt cap after repeated rate limit`() = runBlocking {
        val primaryCalls = AtomicInteger()
        val fallbackCalls = AtomicInteger()
        val gates = mutableListOf<Pair<Int, Boolean>>()
        val invoker = LlmAgentInvoker(
            mapOf("primary" to FakeProvider { if (primaryCalls.incrementAndGet() <= 2) throw LLMError.RateLimited(retryAfterS = 1) else response("unexpected") }, "fallback" to FakeProvider { fallbackCalls.incrementAndGet(); response("ok") }),
            "primary", runPolicy = RunPolicy(maxAttempts = 3), retryDelayMs = { _, _ -> 0L },
        )
        assertEquals("ok", invoker.invoke(request(fallback = "fallback").copy(onAttemptStart = { attempt, retry -> gates += attempt to retry })).rawText)
        assertEquals(2, primaryCalls.get())
        assertEquals(1, fallbackCalls.get())
        assertEquals(listOf(1 to false, 2 to true, 3 to false), gates)
    }

    @Test fun `cancellation during backoff exits immediately without another provider call`() = runBlocking {
        val calls = AtomicInteger()
        val invoker = LlmAgentInvoker(
            mapOf("primary" to FakeProvider { calls.incrementAndGet(); throw LLMError.TransientError("busy") }),
            "primary", runPolicy = RunPolicy(maxAttempts = 3), retryDelayMs = { _, _ -> 30_000L },
        )
        val job = async { invoker.invoke(request()) }
        while (calls.get() == 0) delay(1)
        job.cancel()
        val error = runCatching { job.await() }.exceptionOrNull()
        assertTrue(error is CancellationException)
        assertEquals(1, calls.get())
    }

    private fun request(timeoutMs: Long = 1_000, fallback: String? = null) = AgentInvocation(
        botId = "captain", systemPrompt = "role", userPrompt = "hello", allowedToolIds = emptySet(),
        timeoutMs = timeoutMs, modelId = "primary", fallbackModelId = fallback, streaming = false,
    )

    private fun response(text: String) = LLMResponse(text, null, null)

    private class FakeProvider(private val action: suspend () -> LLMResponse) : LLMProvider {
        override val name: String = "fake"
        override var model: LLMModel = LLMModel("fake", "Fake", "fake")
        override suspend fun sendMessageClamped(
            messages: List<LLMMessage>, systemPrompt: String?, maxTokens: Int, temperature: Double?,
            imageParts: List<LLMMessage.ImagePart>, tools: List<AgentToolDefinition>, thinkingLevel: ThinkingLevel,
        ): LLMResponse = action()
        override fun streamMessageClamped(
            messages: List<LLMMessage>, systemPrompt: String?, maxTokens: Int, temperature: Double?,
            imageParts: List<LLMMessage.ImagePart>, tools: List<AgentToolDefinition>, thinkingLevel: ThinkingLevel,
        ): Flow<LLMStreamChunk> = emptyFlow()
    }
}
