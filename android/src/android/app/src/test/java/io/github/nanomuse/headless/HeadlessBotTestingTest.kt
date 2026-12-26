package io.github.nanomuse.headless

import com.openminis.app.multiagent.db.*
import com.openminis.app.multiagent.model.*
import com.openminis.app.multiagent.model.AgentInvocationResult
import com.openminis.app.multiagent.orchestration.AgentInvoker
import com.openminis.app.multiagent.orchestration.TeamAgentIdentity
import com.openminis.app.multiagent.orchestration.TeamOrchestrator
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.sync.Mutex
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.lang.reflect.Proxy

/** JVM-only headless contract tests. Production orchestration is not reimplemented here. */
class HeadlessBotTestingTest {
    private data class Step(
        val bot: String,
        val status: String,
        val input: String,
        val output: String,
        val durationMs: Long,
        val model: String?,
    )

    private data class Scenario(
        val name: String,
        val mode: String,
        val provider: String,
        val model: String,
        val bots: Map<String, String>,
        val messages: List<String>,
        val transitions: List<String>,
        val rounds: Int,
        val calls: Int,
        val steps: List<Step>,
        val persistedMessages: Int,
        val restored: Boolean,
        val deduplicated: Boolean,
        val error: String? = null,
    )

    @Test
    fun fastHeadlessTeamProducesSanitizedReport() = runBlocking {
        val scenarios = mutableListOf<Scenario>()
        scenarios += runFastAll()
        scenarios += runFailure()
        scenarios += runCancellation()
        writeReport("FAST", scenarios)
        assertTrue(scenarios.first().bots.values.all { it == "PASS" })
        assertTrue(scenarios.first().restored)
        assertTrue(scenarios.first().deduplicated)
    }

    @Test
    fun liveHeadlessTeamUsesRealProviderOnlyWhenExplicitlyEnabled() = runBlocking {
        assumeTrue("LIVE is opt-in", System.getenv("HEADLESS_LIVE_ENABLED") == "true")
        val primaryKey = System.getenv("HEADLESS_LIVE_GEMINI_KEY").orEmpty()
        val fallbackKey = System.getenv("HEADLESS_LIVE_FALLBACK_KEY").orEmpty()
        val testApiKey = System.getenv("HEADLESS_LIVE_TEST_API_KEY").orEmpty()
        val testApiBaseUrl = System.getenv("HEADLESS_LIVE_TEST_API_BASE_URL").orEmpty()
        val naraderouterKey = System.getenv("HEADLESS_LIVE_NARADEROUTER_API_KEY").orEmpty()
        val fallbackModel = System.getenv("HEADLESS_LIVE_FALLBACK_MODEL").orEmpty()
            .takeIf { it.endsWith("free", ignoreCase = true) }
            ?: "meta-llama/llama-3.3-8b-instruct:free"
        val scenarios = mutableListOf<Scenario>()
        val provider = LiveProvider(primaryKey, fallbackKey, fallbackModel, testApiKey, testApiBaseUrl, naraderouterKey)
        var failure: Throwable? = null
        try {
            provider.discoverModel()
            scenarios += runLiveScenario(provider, "مهمة قصيرة: لخّص دور الفريق في جملة واحدة.", "live-short")
            scenarios += runLiveScenario(provider, "مهمة معقدة: صمّم معمارية Android Offline-First باستخدام Compose وRoom وWorkManager، واذكر مخاطر التزامن وidempotency ومراجعة أمنية مختصرة.", "live-complex")
        } catch (error: Throwable) {
            failure = error
            scenarios += Scenario("live-runner", "LIVE", provider.lastProvider, provider.lastModel, emptyMap(), emptyList(), emptyList(), 0, 0, emptyList(), 0, false, true, safe(error.message ?: error.javaClass.simpleName))
        } finally {
            writeReport("LIVE", scenarios, mapOf("modelDiscovery" to provider.discoverySummary()))
        }
        failure?.let { throw AssertionError(safe(it.message ?: it.javaClass.simpleName), it) }
        assertTrue(scenarios.all { it.bots.values.any { status -> status == "PASS" } })
        assertTrue(scenarios.last().restored)
    }

    private suspend fun runFastAll(): Scenario {
        val store = HeadlessDao()
        val calls = CopyOnWriteArrayList<AgentInvocation>()
        val steps = CopyOnWriteArrayList<Step>()
        val roles = listOf("captain", "researcher", "coder", "critic", "writer")
        val config = config(roles)
        val orchestrator = TeamOrchestrator(store.dao)
        try {
            orchestrator.runTurn(config, "fast-session", "@all نفّذ خطة Offline-first مع مراجعة idempotency", emptyMap(), AgentInvoker { request ->
                val started = System.nanoTime()
                calls += request
                val answer = when (request.botId) {
                    "captain" -> "خطة captain محفوظة؛ @researcher افحص المخاطر."
                    "researcher" -> "بحث researcher: outbox وCAS يمنعان فقد التحديثات؛ @coder نفّذ."
                    "coder" -> "تنفيذ coder: repository محلي ومفتاح idempotency ثابت؛ @critic راجع."
                    "critic" -> "مراجعة critic: اختبر retry والتعارض؛ @writer لخّص."
                    else -> "خلاصة writer: local-first، outbox، CAS، واختبارات restart."
                }
                steps += Step(request.botId, "PASS", request.userPrompt, answer, (System.nanoTime() - started) / 1_000_000, "fake-deterministic")
                AgentInvocationResult("{\"kind\":\"FINAL\",\"summary\":\"$answer\",\"message\":\"$answer\",\"done\":true,\"mentions\":[]}", 10, 8, "fake-deterministic", 1)
            }, identitiesByBot = identities(roles)).toList()
            assertEquals(roles, calls.map { it.botId })
            assertEquals("COMPLETED", store.session.value!!.status)
            val before = store.messages.count { it.senderType == "AGENT" }
            orchestrator.close()
            val restored = TeamOrchestrator(store.dao)
            try {
                restored.runTurn(config.copy(memberBotIds = listOf("captain")), "fast-session", "تابع من السجل", emptyMap(), AgentInvoker {
                    assertTrue(it.systemPrompt.contains("خطة captain"))
                    AgentInvocationResult("{\"kind\":\"FINAL\",\"summary\":\"تمت الاستعادة\",\"message\":\"تمت الاستعادة\",\"done\":true,\"mentions\":[]}", 5, 4, "fake-deterministic", 1)
                }, identitiesByBot = identities(roles)).toList()
                val after = store.messages.count { it.senderType == "AGENT" }
                assertTrue(after > before)
                assertEquals(store.messages.size, store.messages.map { it.id }.toSet().size)
                return Scenario("fast-all-and-restore", "FAST", "FakeProvider", "fake-deterministic", roles.associateWith { "PASS" }, store.messages.map { it.content }, calls.zipWithNext().map { "${it.first.botId}->${it.second.botId}" }, store.session.value!!.currentRound, calls.size, steps.toList(), store.messages.size, true, true)
            } finally { restored.close() }
        } finally { orchestrator.close() }
    }

    private suspend fun runFailure(): Scenario {
        val store = HeadlessDao()
        val orchestrator = TeamOrchestrator(store.dao)
        val calls = AtomicInteger()
        try {
            orchestrator.runTurn(config(listOf("captain", "researcher")), "failure-session", "@all اختبر فشل المزود", emptyMap(), AgentInvoker {
                calls.incrementAndGet()
                if (it.botId == "researcher") error("HTTP 429 provider quota")
                AgentInvocationResult("{\"kind\":\"FINAL\",\"summary\":\"تمهيد محفوظ\",\"message\":\"تمهيد محفوظ\",\"done\":true,\"mentions\":[]}", 3, 2, "fake-deterministic", 1)
            }, identitiesByBot = identities(listOf("captain", "researcher"))).toList()
            assertEquals("FAILED", store.session.value!!.status)
            return Scenario("fast-provider-failure", "FAST", "FakeProvider", "fake-deterministic", mapOf("captain" to "PASS", "researcher" to "FAILED"), store.messages.map { it.content }, emptyList(), store.session.value!!.currentRound, calls.get(), emptyList(), store.messages.size, false, true, "HTTP 429 provider quota")
        } finally { orchestrator.close() }
    }

    private suspend fun runCancellation(): Scenario {
        val store = HeadlessDao()
        val orchestrator = TeamOrchestrator(store.dao)
        val started = CompletableDeferred<Unit>()
        val run = CoroutineScope(Dispatchers.Default).launch {
            runCatching {
                orchestrator.runTurn(config(listOf("captain")), "cancel-session", "مهمة قابلة للإلغاء", emptyMap(), AgentInvoker {
                    started.complete(Unit)
                    awaitCancellation()
                }, identitiesByBot = identities(listOf("captain"))).toList()
            }
        }
        try {
            withTimeout(5_000) { started.await() }
            orchestrator.cancel("cancel-session")
            withTimeout(5_000) { run.join() }
            assertEquals("CANCELLED", store.session.value!!.status)
            return Scenario("fast-cancellation", "FAST", "FakeProvider", "fake-deterministic", mapOf("captain" to "CANCELLED"), store.messages.map { it.content }, emptyList(), store.session.value!!.currentRound, 1, emptyList(), store.messages.size, false, true, "CancellationException")
        } finally { orchestrator.close(); run.cancel() }
    }

    private suspend fun runLiveScenario(provider: LiveProvider, prompt: String, name: String): Scenario {
        val store = HeadlessDao()
        val roles = listOf("captain", "researcher", "coder", "critic", "writer")
        val calls = CopyOnWriteArrayList<AgentInvocation>()
        val steps = CopyOnWriteArrayList<Step>()
        val orchestrator = TeamOrchestrator(store.dao)
        var failure: String? = null
        try {
            val invoker = AgentInvoker { request ->
                calls += request
                val started = System.nanoTime()
                try {
                    val result = provider.invoke(request)
                    steps += Step(request.botId, "PASS", request.userPrompt, result.rawText, (System.nanoTime() - started) / 1_000_000, result.modelUsed)
                    result
                } catch (error: Exception) {
                    val message = safe(error.message ?: error.javaClass.simpleName)
                    failure = message
                    steps += Step(request.botId, "FAILED", request.userPrompt, message, (System.nanoTime() - started) / 1_000_000, provider.lastModel)
                    throw error
                }
            }
            orchestrator.runTurn(config(roles), "live-$name", "@all $prompt", emptyMap(), invoker, identitiesByBot = identities(roles), modelIdsByBot = roles.associateWith { "gemini-3.1-flash-lite" }, fallbackModelId = provider.fallbackModel).toList()
            if (store.session.value!!.status != "COMPLETED") failure = failure ?: "initial status ${store.session.value!!.status}"
            val before = store.messages.size
            orchestrator.close()
            val restored = TeamOrchestrator(store.dao)
            try {
                restored.runTurn(config(listOf("captain")), "live-$name", "استعد الجلسة واكتب نقطة تحقق واحدة", emptyMap(), invoker, identitiesByBot = identities(roles), modelIdsByBot = mapOf("captain" to provider.lastModel), fallbackModelId = provider.fallbackModel).toList()
                val restoredOk = store.session.value!!.status == "COMPLETED"
                if (!restoredOk) failure = failure ?: "restore status ${store.session.value!!.status}"
                val statuses = roles.associateWith { role -> steps.firstOrNull { it.bot == role }?.status ?: "NOT_RUN" }
                return Scenario(name, "LIVE", provider.lastProvider, provider.lastModel, statuses, store.messages.map { it.content }, calls.zipWithNext().map { "${it.first.botId}->${it.second.botId}" }, store.session.value!!.currentRound, calls.size, steps.toList(), store.messages.size, restoredOk && store.messages.size > before, store.messages.map { it.id }.distinct().size == store.messages.size, failure)
            } finally { restored.close() }
        } catch (error: Throwable) {
            failure = failure ?: safe(error.message ?: error.javaClass.simpleName)
            val statuses = roles.associateWith { role -> steps.firstOrNull { it.bot == role }?.status ?: "NOT_RUN" }
            return Scenario(name, "LIVE", provider.lastProvider, provider.lastModel, statuses, store.messages.map { it.content }, calls.zipWithNext().map { "${it.first.botId}->${it.second.botId}" }, store.session.value?.currentRound ?: 0, calls.size, steps.toList(), store.messages.size, false, store.messages.map { it.id }.distinct().size == store.messages.size, failure)
        } finally { orchestrator.close() }
    }

    private fun config(roles: List<String>) = AgentTeamConfig("headless", "Headless", orchestrationMode = OrchestrationMode.GROUP_CHAT_MENTION, captainBotId = roles.first(), memberBotIds = roles, maxRounds = 1, maxHopsPerTurn = 6, maxDurationSec = 300)
    private fun identities(roles: List<String>) = roles.associateWith { TeamAgentIdentity(it, "@$it", "دور $it") }
    private fun writeReport(mode: String, scenarios: List<Scenario>, metadata: Map<String, String> = emptyMap()) {
        val dir = File(System.getenv("HEADLESS_REPORT_DIR") ?: "build/reports/headless-bot").apply { mkdirs() }
        val json = JSONObject().put("mode", mode).put("generatedBy", "TeamOrchestrator JVM headless runner").put("metadata", JSONObject(metadata)).put("scenarios", JSONArray(scenarios.map { scenarioJson(it) }))
        File(dir, "headless-bot-report.json").writeText(json.toString(2))
        val metadataSummary = metadata.entries.joinToString("; ") { "${it.key}=${it.value}" }
        val html = buildString {
            append("<!doctype html><meta charset=\"utf-8\"><title>Headless Bot Report</title><h1>Headless Bot Report — ${safe(mode)}</h1><p>Metadata: ${safe(metadataSummary)}</p>")
            scenarios.forEach { s -> append("<section><h2>${safe(s.name)} (${safe(s.mode)})</h2><p>Provider: ${safe(s.provider)} · Model: ${safe(s.model)} · Calls: ${s.calls} · Rounds: ${s.rounds}</p><p>Restore: ${s.restored} · Dedup: ${s.deduplicated}</p><ul>") ; s.steps.forEach { append("<li>${safe(it.bot)} — ${safe(it.status)} — ${it.durationMs}ms — ${safe(it.output)}</li>") }; append("</ul></section>") }
        }
        File(dir, "headless-bot-report.html").writeText(html)
    }

    private fun scenarioJson(s: Scenario) = JSONObject().apply {
        put("name", safe(s.name)); put("mode", safe(s.mode)); put("provider", safe(s.provider)); put("model", safe(s.model)); put("botStatus", JSONObject(s.bots.mapValues { safe(it.value) })); put("messages", JSONArray(s.messages.map(::safe))); put("transitions", JSONArray(s.transitions.map(::safe))); put("rounds", s.rounds); put("modelCalls", s.calls); put("steps", JSONArray(s.steps.map { JSONObject().put("bot", safe(it.bot)).put("status", safe(it.status)).put("input", safe(it.input)).put("output", safe(it.output)).put("durationMs", it.durationMs).put("model", safe(it.model)) })); put("persistedMessages", s.persistedMessages); put("restored", s.restored); put("deduplicated", s.deduplicated); put("error", safe(s.error))
    }

    private fun safe(value: String?): String = value.orEmpty()
        .replace(Regex("(?i)AIza[0-9A-Za-z_-]+"), "[REDACTED_KEY]")
        .replace(Regex("(?i)sk-[0-9A-Za-z_-]+"), "[REDACTED_KEY]")
        .replace(Regex("(?i)Bearer\\s+[^\\s]+"), "Bearer [REDACTED]")
        .replace(Regex("(?i)(authorization|x-goog-api-key|api[_-]?key|password|secret|token)\\s*[:=]\\s*[^\\s,}]+"), "$1=[REDACTED]")
        .replace(Regex("(?i)[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}"), "[REDACTED_EMAIL]")
}

private class LiveProvider(
    private val primaryKey: String,
    private val fallbackKey: String,
    val fallbackModel: String,
    private val testApiKey: String,
    private val testApiBaseUrl: String,
    private val naraderouterKey: String,
) {
    var lastProvider: String = "Google Gemini"
    var lastModel: String = "gemini-3.1-flash-lite"
    private var discovery: String = "not-run"
    private var selectedModel: String = fallbackModel
    fun discoverySummary(): String = discovery
    suspend fun discoverModel() = withContext(Dispatchers.IO) {
        if (primaryKey.isNotBlank()) { selectedModel = "gemini-3.1-flash-lite"; discovery = "primary Gemini key configured; model=gemini-3.1-flash-lite"; return@withContext }
        if (testApiKey.isBlank() || testApiBaseUrl.isBlank()) { discovery = "models unavailable: missing OpenAI-compatible key or base URL; fallback=$fallbackModel"; return@withContext }
        try {
            val models = JSONObject(httpGet("${apiBase(testApiBaseUrl)}/models", testApiKey)).optJSONArray("data")
                ?.let { array -> (0 until array.length()).mapNotNull { array.optJSONObject(it)?.optString("id")?.takeIf(String::isNotBlank) } }
                .orEmpty()
            val preferred = models.firstOrNull { it == "gemini-3.1-flash-lite" || it.endsWith("/gemini-3.1-flash-lite") }
            val free = models.filter { it.contains("free", ignoreCase = true) }.take(3)
            val candidates = listOfNotNull(preferred) + free.filterNot { it == preferred }
            var pingError = "no free model candidate"
            for (candidate in candidates) {
                try { pingModel(candidate); selectedModel = candidate; discovery = "models=${models.size}; selected=$candidate"; return@withContext }
                catch (error: Exception) { pingError = "$candidate: ${sanitizeLiveText(error.message ?: error.javaClass.simpleName)}" }
            }
            selectedModel = fallbackModel
            discovery = "models=${models.size}; no candidate passed ping; last=$pingError; fallback=$fallbackModel"
        } catch (error: Exception) {
            selectedModel = fallbackModel
            discovery = "models request failed: ${sanitizeLiveText(error.message ?: error.javaClass.simpleName)}; fallback=$fallbackModel"
        }
    }
    suspend fun invoke(request: AgentInvocation): AgentInvocationResult = withContext(Dispatchers.IO) {
        var firstFailure: Exception? = null
        if (primaryKey.isNotBlank()) {
            try { return@withContext callGemini(request, primaryKey) } catch (error: Exception) { firstFailure = error }
        }
        val candidates = buildList {
            if (naraderouterKey.isNotBlank()) add("OpenRouter fallback" to (naraderouterKey to "https://openrouter.ai/api/v1"))
            if (fallbackKey.isNotBlank()) add("Configured fallback" to (fallbackKey to "https://openrouter.ai/api/v1"))
            if (testApiKey.isNotBlank() && testApiBaseUrl.isNotBlank()) add("OpenAI-compatible fallback" to (testApiKey to testApiBaseUrl))
        }
        for ((providerName, credentials) in candidates) {
            try {
                lastProvider = providerName
                return@withContext callOpenAiCompatible(request, credentials.first, credentials.second, selectedModel)
            } catch (error: Exception) {
                if (firstFailure == null) firstFailure = error
            }
        }
        throw (firstFailure ?: error("No LIVE API provider is configured"))
    }
    private fun callGemini(r: AgentInvocation, key: String): AgentInvocationResult {
        lastModel = "gemini-3.1-flash-lite"
        val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", r.systemPrompt + "\\n\\n" + r.userPrompt))))).put("generationConfig", JSONObject().put("maxOutputTokens", r.maxTokens)).toString()
        val response = http("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.1-flash-lite:generateContent?key=$key", body, null)
        val text = JSONObject(response).optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")?.optJSONObject(0)?.optString("text").orEmpty()
        require(text.isNotBlank()) { "Gemini returned no text" }
        return AgentInvocationResult("{\"kind\":\"FINAL\",\"summary\":${JSONObject.quote(text)},\"message\":${JSONObject.quote(text)},\"done\":true,\"mentions\":[]}", 1, text.length, lastModel, 1)
    }
    private fun callOpenAiCompatible(r: AgentInvocation, key: String, baseUrl: String, model: String): AgentInvocationResult {
        lastModel = model
        val body = JSONObject().put("model", model).put("messages", JSONArray().put(JSONObject().put("role", "system").put("content", r.systemPrompt)).put(JSONObject().put("role", "user").put("content", r.userPrompt))).put("max_tokens", r.maxTokens).toString()
        val endpoint = "${apiBase(baseUrl)}/chat/completions"
        val response = http(endpoint, body, key)
        val text = JSONObject(response).optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content").orEmpty()
        require(text.isNotBlank()) { "Fallback returned no text" }
        return AgentInvocationResult("{\"kind\":\"FINAL\",\"summary\":${JSONObject.quote(text)},\"message\":${JSONObject.quote(text)},\"done\":true,\"mentions\":[]}", 1, text.length, model, 1)
    }
    private fun http(url: String, body: String, bearer: String?): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = "POST"; connection.connectTimeout = 30_000; connection.readTimeout = 90_000; connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        if (bearer != null) connection.setRequestProperty("Authorization", "Bearer $bearer")
        connection.outputStream.use { it.write(body.toByteArray()) }
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) error("HTTP $code provider response")
        return text
    }
    private fun pingModel(model: String) {
        val body = JSONObject().put("model", model).put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "ping"))).put("max_tokens", 8).toString()
        val response = http("${apiBase(testApiBaseUrl)}/chat/completions", body, testApiKey)
        require(JSONObject(response).optJSONArray("choices")?.length() ?: 0 > 0) { "model $model returned no choices" }
    }
    private fun httpGet(url: String, bearer: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = "GET"; connection.connectTimeout = 15_000; connection.readTimeout = 30_000
        connection.setRequestProperty("Authorization", "Bearer $bearer")
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) error("HTTP $code models response")
        return text
    }
    private fun apiBase(raw: String): String = raw.trimEnd('/').removeSuffix("/chat/completions").replace(Regex("/v1/v1$"), "/v1")
}

private fun sanitizeLiveText(value: String): String = value
    .replace(Regex("(?i)AIza[0-9A-Za-z_-]+"), "[REDACTED_KEY]")
    .replace(Regex("(?i)sk-[0-9A-Za-z_-]+"), "[REDACTED_KEY]")
    .replace(Regex("(?i)Bearer\\s+[^\\s]+"), "Bearer [REDACTED]")
    .replace(Regex("(?i)(authorization|x-goog-api-key|api[_-]?key|password|secret|token)\\s*[:=]\\s*[^\\s,}]+"), "$1=[REDACTED]")
    .replace(Regex("(?i)[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}"), "[REDACTED_EMAIL]")

private class HeadlessDao {
    val session = MutableStateFlow<TeamSessionEntity?>(TeamSessionEntity("session", "team", "جلسة", "IDLE", null, 0, 0, 0.0, 0, 0, 0, 0))
    val messages = CopyOnWriteArrayList<TeamMessageEntity>(); val traces = CopyOnWriteArrayList<RunTraceEntity>(); val blackboard = CopyOnWriteArrayList<BlackboardEntryEntity>(); private val lock = Mutex()
    val dao: AgentTeamDao = Proxy.newProxyInstance(AgentTeamDao::class.java.classLoader, arrayOf(AgentTeamDao::class.java)) { _, method, args ->
        synchronized(this) {
            val a = args.orEmpty()
            when (method.name) {
                "getSession" -> session.value; "observeSession" -> session; "observeMessages" -> MutableStateFlow(messages.toList()); "observeBlackboard", "observeSubtasks", "observeRunTraces" -> MutableStateFlow(emptyList<Any>()); "messages", "visibleMessages" -> messages.toList(); "blackboard" -> blackboard.toList()
                "insertMessage" -> { messages += a[0] as TeamMessageEntity; Unit }; "insertRunTrace" -> { traces += a[0] as RunTraceEntity; Unit }
                "insertMessageForTurn" -> if (session.value!!.activeTurnId == a[1]) { messages += a[2] as TeamMessageEntity; 1 } else 0
                "insertRunTraceForTurn" -> if (session.value!!.activeTurnId == a[1]) { traces += a[2] as RunTraceEntity; 1 } else 0
                "persistAgentResponseForTurn" -> if (session.value!!.activeTurnId == a[1]) { traces += a[2] as RunTraceEntity; messages += a[3] as TeamMessageEntity; blackboard += a[4] as List<BlackboardEntryEntity>; 1 } else 0
                "claimSessionTurn" -> { val old = session.value!!; if (old.status in setOf("IDLE", "COMPLETED", "FAILED", "CANCELLED") && old.activeTurnId == null) { session.value = old.copy(status = "RUNNING", activeTurnId = a[1] as String, updatedAt = a[2] as Long); 1 } else 0 }
                "updateSessionStateForTurn" -> if (session.value!!.activeTurnId == a[1]) { session.value = session.value!!.copy(status = a[2] as String, currentRound = a[3] as Int, currentHop = a[4] as Int, updatedAt = a[5] as Long); 1 } else 0
                "heartbeatSessionTurn" -> if (session.value!!.activeTurnId == a[1]) { session.value = session.value!!.copy(updatedAt = a[2] as Long); 1 } else 0
                "finishSessionTurn" -> if (session.value!!.activeTurnId == a[1]) { session.value = session.value!!.copy(activeTurnId = null, status = a[2] as String, currentRound = a[3] as Int, currentHop = a[4] as Int, updatedAt = a[5] as Long); 1 } else 0
                "incrementTokenTotalsForTurn" -> if (session.value!!.activeTurnId == a[1]) { session.value = session.value!!.copy(totalInputTokens = session.value!!.totalInputTokens + a[2] as Int, totalOutputTokens = session.value!!.totalOutputTokens + a[3] as Int); 1 } else 0
                "upsertBlackboard" -> { blackboard.removeIf { it.id == (a[0] as BlackboardEntryEntity).id }; blackboard += a[0] as BlackboardEntryEntity; Unit }
                "toString" -> "HeadlessDao"; "hashCode" -> System.identityHashCode(this); else -> Unit
            }
        }
    } as AgentTeamDao
}
