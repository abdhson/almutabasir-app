package com.openminis.app.multiagent

import com.openminis.app.data.model.LLMError
import com.openminis.app.data.model.LLMMessage
import com.openminis.app.data.model.LLMModel
import com.openminis.app.data.model.LLMResponse
import com.openminis.app.data.model.ThinkingLevel
import com.openminis.app.multiagent.model.AgentInvocation
import com.openminis.app.multiagent.orchestration.LlmAgentInvoker
import com.openminis.app.multiagent.orchestration.MAX_TEAM_RETRY_DELAY_MS
import com.openminis.app.multiagent.orchestration.RunPolicy
import com.openminis.app.multiagent.orchestration.defaultRetryDelayMs
import com.openminis.app.provider.LLMProvider
import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.data.model.LLMStreamChunk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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

    @Test fun `shared provider gate never exceeds two concurrent requests`() = runBlocking {
        val active = AtomicInteger()
        val maximum = AtomicInteger()
        val firstTwoStarted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val provider = FakeProvider {
            val now = active.incrementAndGet()
            maximum.updateAndGet { old -> maxOf(old, now) }
            if (now == 2) firstTwoStarted.complete(Unit)
            release.await()
            active.decrementAndGet()
            response("ok")
        }
        val invoker = LlmAgentInvoker(
            mapOf("primary" to provider), "primary", runPolicy = RunPolicy(maxAttempts = 1),
        )
        val jobs = (1..4).map { index -> async { invoker.invoke(request().copy(botId = "bot-$index")) } }
        withTimeout(5_000) { firstTwoStarted.await() }
        assertEquals(2, active.get())
        release.complete(Unit)
        jobs.forEach { it.await() }
        assertEquals(2, maximum.get())
    }

    @Test fun `different model provider instances share the same endpoint gate`() = runBlocking {
        val active = AtomicInteger()
        val maximum = AtomicInteger()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        fun provider() = FakeProvider(concurrencyKey = "https://relay.example/v1") {
            val now = active.incrementAndGet()
            maximum.updateAndGet { old -> maxOf(old, now) }
            if (now == 2) started.complete(Unit)
            release.await()
            active.decrementAndGet()
            response("ok")
        }
        val invoker = LlmAgentInvoker(
            mapOf("model-a" to provider(), "model-b" to provider()), "model-a",
            runPolicy = RunPolicy(maxAttempts = 1),
        )
        val jobs = (1..4).map { index -> async {
            invoker.invoke(request().copy(botId = "bot-$index", modelId = if (index % 2 == 0) "model-b" else "model-a"))
        } }
        withTimeout(5_000) { started.await() }
        assertEquals(2, active.get())
        release.complete(Unit)
        jobs.forEach { it.await() }
        assertEquals(2, maximum.get())
    }

    @Test fun `extreme Retry-After is capped even after positive jitter`() {
        repeat(100) {
            assertEquals(MAX_TEAM_RETRY_DELAY_MS, defaultRetryDelayMs(2, 999_999))
        }
    }

    @Test fun `negative Retry-After falls back to bounded exponential delay`() {
        repeat(100) {
            val delay = defaultRetryDelayMs(2, -99)
            assertTrue(delay in 250L..313L)
        }
    }

    @Test fun `zero Retry-After does not create a negative or zero first retry delay`() {
        repeat(100) {
            assertTrue(defaultRetryDelayMs(2, 0) in 250L..313L)
        }
    }

    @Test fun `server Retry-After is respected while jitter remains below the hard cap`() {
        repeat(100) {
            val delay = defaultRetryDelayMs(2, 10)
            assertTrue(delay in 10_000L..12_500L)
        }
    }

    @Test fun `unhinted exponential schedule stays within 30 second watchdog allowance`() {
        for (attempt in 2..100) {
            val delay = defaultRetryDelayMs(attempt, null)
            assertTrue("attempt=$attempt delay=$delay", delay in 250L..5_001L)
            assertTrue(delay <= MAX_TEAM_RETRY_DELAY_MS)
        }
    }

    @Test fun `Retry-After at the hard cap never adds time beyond watchdog reservation`() {
        repeat(100) {
            assertTrue(defaultRetryDelayMs(3, 30) <= MAX_TEAM_RETRY_DELAY_MS)
        }
    }

    @Test fun `large attempt ordinal cannot overflow exponential shift`() {
        repeat(100) {
            val delay = defaultRetryDelayMs(Int.MAX_VALUE, null)
            assertTrue(delay in 4_000L..5_001L)
        }
    }

    private fun request(timeoutMs: Long = 1_000, fallback: String? = null) = AgentInvocation(
        botId = "captain", systemPrompt = "role", userPrompt = "hello", allowedToolIds = emptySet(),
        timeoutMs = timeoutMs, modelId = "primary", fallbackModelId = fallback, streaming = false,
    )

    private fun response(text: String) = LLMResponse(text, null, null)

    private class FakeProvider(
        override val concurrencyKey: String = "fake",
        private val action: suspend () -> LLMResponse,
    ) : LLMProvider {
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
