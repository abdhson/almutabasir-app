package io.github.nanomuse.multiagent

import com.openminis.app.multiagent.db.AgentTeamDao
import com.openminis.app.multiagent.db.BlackboardEntryEntity
import com.openminis.app.multiagent.db.RunTraceEntity
import com.openminis.app.multiagent.db.TeamMessageEntity
import com.openminis.app.multiagent.db.TeamSessionEntity
import com.openminis.app.multiagent.model.AgentInvocation
import com.openminis.app.multiagent.model.AgentInvocationResult
import com.openminis.app.multiagent.model.AgentTeamConfig
import com.openminis.app.multiagent.model.OrchestrationMode
import com.openminis.app.multiagent.orchestration.AgentInvoker
import com.openminis.app.multiagent.orchestration.TeamAgentIdentity
import com.openminis.app.multiagent.orchestration.TeamContextBuilder
import com.openminis.app.multiagent.orchestration.TeamOrchestrator
import com.openminis.app.multiagent.orchestration.isSimpleTeamGreeting
import com.openminis.app.multiagent.orchestration.isSimpleTeamRosterQuestion
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercises real coroutine dispatch, parsing, persistence and controls, not source-text assertions. */
class TeamOrchestratorRuntimeTest {
    private fun config(mode: OrchestrationMode = OrchestrationMode.PIPELINE_SEQUENTIAL, budget: Int = 40_000) =
        AgentTeamConfig(name = "فريق", captainBotId = "captain", memberBotIds = listOf("captain", "worker"),
            orchestrationMode = mode, maxRounds = 3, maxHopsPerTurn = 6, maxTokensPerRun = budget)

    private fun answer(message: String = "الجواب", done: Boolean = true, mentions: String = "[]", input: Int = 10, output: Int = 5) =
        AgentInvocationResult("""{"kind":"FINAL","summary":"$message","message":"$message","done":$done,"mentions":$mentions}""", input, output)

    private suspend fun eventually(condition: () -> Boolean) = withTimeout(5_000) {
        while (!condition()) delay(5)
    }

    @Test fun `greeting normalization is whole-utterance only`() {
        listOf("مرحبا", "مَرحباً!!!", "هَلَا،", "سَلامٌ.", "شُكراً!", "شكرًا لك").forEach {
            assertTrue(it, isSimpleTeamGreeting(it))
        }
        listOf("مرحبا اشرح الجاذبية", "هلا كيف أصلح الخطأ؟", "سلام هل يعمل النموذج؟", "شكراً لكن عندي سؤال", "مرحبا 2+2", "", "ما معنى سلام؟").forEach {
            assertFalse(it, isSimpleTeamGreeting(it))
        }
    }

    @Test fun `every mode gives simple greetings one short captain response with no handoffs`() = runBlocking {
        for (mode in OrchestrationMode.entries) for (greeting in listOf("مرحبا", "هلا!", "سَلامٌ", "شُكراً!")) {
            val store = RuntimeDao()
            val orchestrator = TeamOrchestrator(store.dao)
            val calls = CopyOnWriteArrayList<AgentInvocation>()
            try {
                orchestrator.runTurn(config(mode), "session", greeting, emptyMap(), AgentInvoker {
                    calls += it
                    answer("handoff 12345678-1234-1234-1234-123456789abc", false, "[\"@worker\"]")
                }).toList()
                assertEquals("$mode / $greeting", listOf("captain"), calls.map { it.botId })
                assertTrue(calls.single().systemPrompt.contains("never handoff/routing metadata"))
                assertTrue(calls.single().systemPrompt.contains("UUIDs"))
                assertTrue(calls.single().allowedToolIds.isEmpty())
                assertTrue(calls.single().maxTokens <= 128)
                val response = store.messages.single { it.senderType == "AGENT" }
                assertEquals("FINAL", response.messageKind)
                assertEquals("[]", response.targetBotIdsJson)
                assertFalse(response.isInternalDeliberation)
                assertTrue(response.content.length < 80)
                assertFalse(response.content.contains("handoff"))
                assertFalse(response.content.contains("12345678"))
                if (greeting.contains("ش")) assertEquals("على الرحب والسعة.", response.content)
                assertEquals("COMPLETED", store.session.value!!.status)
                assertEquals(1, store.session.value!!.currentRound)
                assertEquals(1, store.session.value!!.currentHop)
            } finally { orchestrator.close() }
        }
    }

    @Test fun `isolated plain text captain reply is persisted once as final`() = runBlocking {
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao)
        val calls = AtomicInteger()
        val answer = "أفضل وقت لفتح عربة القهوة الليلية هو من الساعة الثامنة مساءً وحتى الثالثة فجراً لضمان تغطية ذروة النشاط في هذه الفترة."
        try {
            val isolated = config(OrchestrationMode.DEBATE_4PHASE).copy(memberBotIds = listOf("captain"))
            orchestrator.runTurn(
                isolated,
                "session",
                "أجب أنت وحدك بجملة واحدة: ما أفضل وقت لفتح عربة القهوة الليلية؟",
                emptyMap(),
                AgentInvoker { calls.incrementAndGet(); AgentInvocationResult(rawText = answer) },
            ).toList()

            val replies = store.messages.filter { it.senderType == "AGENT" }
            assertEquals(1, calls.get())
            assertEquals(1, replies.size)
            assertEquals("FINAL", replies.single().messageKind)
            assertEquals(answer, replies.single().content)
            assertEquals("COMPLETED", store.session.value!!.status)
        } finally { orchestrator.close() }
    }

    @Test fun `substantive greeting-prefixed requests still run the team in every mode`() = runBlocking {
        for (mode in OrchestrationMode.entries) {
            val store = RuntimeDao()
            val orchestrator = TeamOrchestrator(store.dao)
            val calls = CopyOnWriteArrayList<AgentInvocation>()
            try {
                orchestrator.runTurn(config(mode), "session", "مرحبا اشرح آلية العمل", emptyMap(), AgentInvoker {
                    calls += it
                    if (mode == OrchestrationMode.GROUP_CHAT_MENTION && it.botId == "captain") answer("الخطوة الأولى", false, "[\"@worker\"]")
                    else answer("جواب ${calls.size}")
                }).toList()
                assertTrue(mode.name, calls.size >= 2)
                assertTrue(store.messages.any { it.senderBotId == "worker" })
                assertEquals("COMPLETED", store.session.value!!.status)
            } finally { orchestrator.close() }
        }
    }

    @Test fun `RUNNING progress and token totals update before the next response completes`() = runBlocking {
        val store = RuntimeDao(initialInput = 100, initialOutput = 50)
        val orchestrator = TeamOrchestrator(store.dao)
        val secondStarted = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        try {
            val run = launch {
                orchestrator.runTurn(config(), "session", "اشرح المسألة", emptyMap(), AgentInvoker {
                    if (calls.incrementAndGet() == 2) { secondStarted.complete(Unit); finish.await() }
                    answer()
                }).collect()
            }
            withTimeout(5_000) { secondStarted.await() }
            assertEquals("RUNNING", store.session.value!!.status)
            assertEquals(1, store.session.value!!.currentRound)
            assertEquals(2, store.session.value!!.currentHop)
            assertEquals(110, store.session.value!!.totalInputTokens)
            assertEquals(55, store.session.value!!.totalOutputTokens)
            finish.complete(Unit)
            withTimeout(5_000) { run.join() }
            assertEquals(120, store.session.value!!.totalInputTokens)
            assertEquals(60, store.session.value!!.totalOutputTokens)
            assertEquals(2, store.session.value!!.currentHop)
            assertEquals(listOf(1, 2), store.messages.filter { it.senderType == "AGENT" }.map { it.hopIndex })
        } finally { orchestrator.close() }
    }

    @Test fun `streamed cumulative usage is visible immediately and final totals are not double counted`() = runBlocking {
        val store = RuntimeDao(initialInput = 20, initialOutput = 10)
        val orchestrator = TeamOrchestrator(store.dao)
        val streamed = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        try {
            val run = launch {
                orchestrator.runTurn(config(), "session", "مرحبا", emptyMap(), AgentInvoker { request ->
                    orchestrator.recordStreamingUsage("session", request.botId, 10, 1)
                    orchestrator.recordStreamingUsage("session", request.botId, 10, 3)
                    orchestrator.recordStreamingUsage("session", request.botId, 10, 3)
                    streamed.complete(Unit)
                    finish.await()
                    answer(input = 10, output = 5)
                }).collect()
            }
            withTimeout(5_000) { streamed.await() }
            assertEquals(30, store.session.value!!.totalInputTokens)
            assertEquals(13, store.session.value!!.totalOutputTokens)
            finish.complete(Unit)
            withTimeout(5_000) { run.join() }
            assertEquals(30, store.session.value!!.totalInputTokens)
            assertEquals(15, store.session.value!!.totalOutputTokens)
        } finally { orchestrator.close() }
    }

    @Test fun `tokens accumulate over all debate rounds and later user turns`() = runBlocking {
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao)
        val calls = AtomicInteger()
        try {
            repeat(2) {
                orchestrator.runTurn(config(OrchestrationMode.DEBATE_4PHASE), "session", "حلل المسألة", emptyMap(), AgentInvoker {
                    answer("جواب ${calls.incrementAndGet()}", input = 7, output = 3)
                }).toList()
            }
            assertEquals(8, calls.get())
            assertEquals(56, store.session.value!!.totalInputTokens)
            assertEquals(24, store.session.value!!.totalOutputTokens)
            assertEquals(3, store.session.value!!.currentRound)
            assertEquals(4, store.session.value!!.currentHop)
            assertTrue(store.states.any { it.status == "RUNNING" && it.currentRound == 2 && it.currentHop == 2 })
        } finally { orchestrator.close() }
    }

    @Test fun `budget reduces later request limits and stops further hops when consumed`() = runBlocking {
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao)
        val calls = CopyOnWriteArrayList<AgentInvocation>()
        try {
            val team = config(OrchestrationMode.GROUP_CHAT_MENTION, budget = 30)
            orchestrator.runTurn(team, "session", "اشرح المسألة", emptyMap(), AgentInvoker {
                calls += it
                answer("جواب ${calls.size}", false, "[\"@${if (it.botId == "captain") "worker" else "captain"}\"]", input = 10, output = 5)
            }).toList()
            assertEquals(listOf(30, 15), calls.map { it.maxTokens })
            assertEquals(2, calls.size)
            assertEquals(20, store.session.value!!.totalInputTokens)
            assertEquals(10, store.session.value!!.totalOutputTokens)
            assertEquals(2, store.session.value!!.currentHop)
        } finally { orchestrator.close() }
    }

    @Test fun `over-budget response is accounted and cannot produce a success marker`() = runBlocking {
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao)
        val calls = AtomicInteger()
        try {
            val traces = orchestrator.runTurn(config(budget = 12), "session", "حلل المسألة", emptyMap(), AgentInvoker {
                calls.incrementAndGet(); answer(input = 10, output = 5)
            }).toList()
            assertEquals(1, calls.get())
            assertEquals(10, store.session.value!!.totalInputTokens)
            assertEquals(5, store.session.value!!.totalOutputTokens)
            assertEquals("FAILED", store.session.value!!.status)
            assertFalse(traces.any { it.event == "run_complete" })
        } finally { orchestrator.close() }
    }

    @Test fun `cancel while paused wakes checkpoints and preserves actual progress and usage`() = runBlocking {
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao)
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        try {
            val run = launch {
                orchestrator.runTurn(config(), "session", "حلل المسألة", emptyMap(), AgentInvoker {
                    calls.incrementAndGet(); started.complete(Unit); finish.await(); answer()
                }).collect()
            }
            withTimeout(5_000) { started.await() }
            orchestrator.pause("session")
            eventually { store.session.value!!.status == "PAUSED" }
            finish.complete(Unit)
            eventually { store.session.value!!.totalInputTokens == 10 }
            assertEquals(1, calls.get())
            orchestrator.cancel("session")
            withTimeout(5_000) { run.join() }
            assertEquals("CANCELLED", store.session.value!!.status)
            assertEquals(1, store.session.value!!.currentRound)
            assertEquals(1, store.session.value!!.currentHop)
            assertEquals(10, store.session.value!!.totalInputTokens)
            assertTrue(run.isCancelled)
        } finally { orchestrator.close() }
    }

    @Test fun `rapid pause resume has no lost signal and final status cannot regress`() = runBlocking {
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao)
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        try {
            val run = launch {
                orchestrator.runTurn(config(), "session", "مرحبا", emptyMap(), AgentInvoker {
                    started.complete(Unit); finish.await(); answer()
                }).collect()
            }
            withTimeout(5_000) { started.await() }
            repeat(50) { orchestrator.pause("session"); orchestrator.resume("session") }
            finish.complete(Unit)
            withTimeout(5_000) { run.join() }
            delay(30)
            assertEquals("COMPLETED", store.session.value!!.status)
            assertEquals(1, store.session.value!!.currentHop)
        } finally { orchestrator.close() }
    }

    @Test fun `same-session replacement waits for cancellation and old writes cannot cancel its successor`() = runBlocking {
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao)
        val started = CompletableDeferred<Unit>()
        try {
            val first = launch {
                orchestrator.runTurn(config().copy(memberBotIds = listOf("captain")), "session", "حلل المسألة", emptyMap(), AgentInvoker {
                    started.complete(Unit); CompletableDeferred<Unit>().await(); answer()
                }).collect()
            }
            withTimeout(5_000) { started.await() }
            orchestrator.runTurn(config().copy(memberBotIds = listOf("captain")), "session", "مرحبا", emptyMap(), AgentInvoker { answer() }).toList()
            withTimeout(5_000) { first.join() }
            assertTrue(first.isCancelled)
            assertEquals("COMPLETED", store.session.value!!.status)
            assertEquals(1, store.session.value!!.currentHop)
        } finally { orchestrator.close() }
    }

    @Test fun `mention routing visits coder then critic and passes prior replies as context`() = runBlocking {
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao)
        val calls = CopyOnWriteArrayList<AgentInvocation>()
        try {
            val team = config(OrchestrationMode.GROUP_CHAT_MENTION).copy(memberBotIds = listOf("captain", "coder", "critic"))
            orchestrator.runTurn(team, "session", "@coder ثم @critic", emptyMap(), AgentInvoker {
                calls += it
                when (it.botId) {
                    "captain" -> answer("FACT-CHANNEL-WhatsApp", done = false, mentions = "[\"@coder\"]")
                    "coder" -> {
                        assertTrue(it.systemPrompt.contains("FACT-CHANNEL-WhatsApp"))
                        answer("CODER-KEEPS-WhatsApp", done = false, mentions = "[\"@critic\"]")
                    }
                    else -> {
                        assertTrue(it.systemPrompt.contains("FACT-CHANNEL-WhatsApp"))
                        assertTrue(it.systemPrompt.contains("CODER-KEEPS-WhatsApp"))
                        answer("CRITIC-REVIEWED-WhatsApp")
                    }
                }
            }).toList()

            assertEquals(listOf("captain", "coder", "critic"), calls.map { it.botId })
            assertEquals(3, store.messages.count { it.senderType == "AGENT" })
        } finally { orchestrator.close() }
    }

    @Test fun `unknown ghost mention completes without dispatching outside the team`() = runBlocking {
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao)
        val calls = CopyOnWriteArrayList<AgentInvocation>()
        try {
            orchestrator.runTurn(config(OrchestrationMode.GROUP_CHAT_MENTION), "session", "@ghost_bot مرحبا", emptyMap(), AgentInvoker {
                calls += it
                answer("تم تجاهل المنشن غير المعروف بأمان", done = true, mentions = "[\"@ghost_bot\"]")
            }).toList()

            assertEquals(listOf("captain"), calls.map { it.botId })
            assertEquals("COMPLETED", store.session.value!!.status)
            assertTrue(store.messages.none { it.senderBotId == "ghost_bot" })
        } finally { orchestrator.close() }
    }

    @Test fun `offline-first project workflow routes all roles and carries details into writer and correction`() = runBlocking {
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao)
        val calls = CopyOnWriteArrayList<String>()
        val team = config(OrchestrationMode.GROUP_CHAT_MENTION).copy(
            memberBotIds = listOf("captain", "coder", "critic", "writer"), maxHopsPerTurn = 6,
        )
        try {
            orchestrator.runTurn(team, "session", "@all ابنِ NightCart: أداة طلبات Offline-first ومزامنة وتقرير CSV.", emptyMap(), AgentInvoker { request ->
                calls += request.botId
                when (calls.size) {
                    1 -> answer("خطة NightCart: حفظ محلي أولاً، مزامنة WhatsApp عند عودة الاتصال، وتصدير CSV.", false, "[\"@coder\",\"@critic\",\"@coder\"]")
                    2 -> {
                        assertTrue(request.systemPrompt.contains("خطة NightCart"))
                        answer("OrderRepository.kt: احفظ الطلب محلياً بحالة PENDING ثم زامن لاحقاً وصدّر الصفوف إلى CSV.", false, "[\"@critic\"]")
                    }
                    3 -> {
                        assertTrue(request.systemPrompt.contains("OrderRepository.kt"))
                        answer("وجدت ثغرتين: غياب مفتاح idempotency واحتمال استبدال تعديل أحدث أثناء المزامنة.", false, "[\"@writer\"]")
                    }
                    4 -> {
                        assertTrue(request.systemPrompt.contains("NightCart"))
                        assertTrue(request.systemPrompt.contains("WhatsApp"))
                        assertTrue(request.systemPrompt.contains("idempotency"))
                        answer("مرحباً بك في NightCart؛ احفظ طلبك الآن وسنزامنه عبر WhatsApp عند عودة الإنترنت.")
                    }
                    else -> error("unexpected project invocation ${calls.size}")
                }
            }).toList()
            assertEquals(listOf("captain", "coder", "critic", "writer"), calls.toList())
            assertEquals("COMPLETED", store.session.value!!.status)

            orchestrator.runTurn(team, "session", "طبّق التصحيح واكتب الخلاصة النهائية.", emptyMap(), AgentInvoker { request ->
                calls += request.botId
                when (calls.size) {
                    5 -> answer("سنصلح الآن ثغرتي المزامنة.", false, "[\"@coder\"]")
                    6 -> {
                        assertTrue(request.systemPrompt.contains("ثغرتي المزامنة"))
                        answer("تم حفظ مفتاح idempotency ودمج التعديلات الأحدث.", false, "[\"@captain\",\"@captain\"]")
                    }
                    7 -> answer("الخلاصة: تدفق Offline-first كامل مع مزامنة آمنة وتقرير CSV.")
                    else -> error("unexpected correction invocation ${calls.size}")
                }
            }).toList()
            assertEquals(listOf("captain", "coder", "critic", "writer", "captain", "coder", "captain"), calls.toList())
            assertEquals("COMPLETED", store.session.value!!.status)
            assertEquals(2, store.messages.count { it.senderType == "USER" })
        } finally { orchestrator.close() }
    }

    @Test fun `fifty mixed prompts including blank long emoji email and code finish without routing leaks`() = runBlocking {
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao)
        val calls = AtomicInteger()
        val team = config().copy(memberBotIds = listOf("captain"), maxRounds = 1, maxHopsPerTurn = 1)
        val prompts = List(50) { index -> when (index % 10) {
            0 -> ""
            1 -> " \t\n  "
            2 -> "😀🧪🛰️ رموز: <> {} [] / \\ ~"
            3 -> "Arabic + English مختلط: Offline-first order sync"
            4 -> "Contact user@mail.com; this @ is part of code: val email = \"user@mail.com\""
            5 -> "@coder @critic نص طلب منشن متعدد $index"
            6 -> "طلب طويل $index: " + "تفصيل-".repeat(700)
            7 -> "```kotlin\nfun saveOrder(id: String) = queue.add(id)\n```"
            8 -> "مرحبا $index، أريد مراجعة تقرير CSV"
            else -> "!@#$%^&*()_+-=$index"
        } }
        try {
            withTimeout(30_000) {
                prompts.forEachIndexed { index, prompt ->
                    orchestrator.runTurn(team, "session", prompt, emptyMap(), AgentInvoker {
                        calls.incrementAndGet()
                        answer("stress-response-$index")
                    }).toList()
                }
            }
            assertEquals(50, calls.get())
            assertEquals(50, store.messages.count { it.senderType == "USER" })
            assertEquals(50, store.messages.count { it.senderType == "AGENT" })
            assertEquals("COMPLETED", store.session.value!!.status)
            assertTrue(store.messages.any { it.senderType == "USER" && it.content.isBlank() })
            assertTrue(store.messages.any { it.senderType == "USER" && it.content.contains("user@mail.com") })
            assertTrue(store.messages.any { it.senderType == "USER" && it.content.length > 4_000 })
        } finally { orchestrator.close() }
    }

    @Test fun `provider timeouts become retryable terminal failures rather than cancelled or stuck sessions`() = runBlocking {
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao)
        val attempts = AtomicInteger()
        try {
            orchestrator.runTurn(config().copy(memberBotIds = listOf("captain"), perAgentTimeoutSec = 1), "session", "اختبار مهلة المزود", emptyMap(), AgentInvoker {
                attempts.incrementAndGet()
                awaitCancellation()
            }).toList()
            assertEquals(3, attempts.get())
            assertEquals("FAILED", store.session.value!!.status)
            assertFalse(store.traces.any { it.event == "run_cancelled" })
            assertTrue(store.messages.any { it.messageKind == "ERROR" && it.content.contains("انتهت مهلة") })
        } finally { orchestrator.close() }
    }

    @Test fun `provider 429 and 500 failures exhaust bounded retries and persist a terminal error`() = runBlocking {
        for (code in listOf(429, 500)) {
            val store = RuntimeDao()
            val orchestrator = TeamOrchestrator(store.dao)
            val attempts = AtomicInteger()
            try {
                orchestrator.runTurn(config().copy(memberBotIds = listOf("captain")), "session", "اختبار خطأ المزود", emptyMap(), AgentInvoker {
                    attempts.incrementAndGet()
                    error("HTTP $code simulated")
                }).toList()
                assertEquals("HTTP $code", 3, attempts.get())
                assertEquals("HTTP $code", "FAILED", store.session.value!!.status)
                assertTrue(store.messages.any { it.senderType == "SYSTEM" && it.content.contains("HTTP $code") })
            } finally { orchestrator.close() }
        }
    }

    @Test fun `empty provider response reports Arabic error and never completes successfully`() = runBlocking {
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao)
        try {
            orchestrator.runTurn(config().copy(memberBotIds = listOf("captain")), "session", "اختبار رد فارغ", emptyMap(), AgentInvoker {
                AgentInvocationResult(rawText = "")
            }).toList()
            assertEquals("FAILED", store.session.value!!.status)
            assertTrue(store.messages.any { it.content.contains("لم يُرجع الوكيل محتوى") })
        } finally { orchestrator.close() }
    }

    @Test fun `session messages survive orchestrator recreation and remain available as context`() = runBlocking {
        val store = RuntimeDao()
        val first = TeamOrchestrator(store.dao)
        first.runTurn(config().copy(memberBotIds = listOf("captain")), "session", "احفظ هذا التفصيل", emptyMap(), AgentInvoker {
            answer("PERSISTED-SESSION-DETAIL")
        }).toList()
        first.close()

        val restored = TeamOrchestrator(store.dao)
        try {
            restored.runTurn(config().copy(memberBotIds = listOf("captain")), "session", "تابع", emptyMap(), AgentInvoker {
                assertTrue(it.systemPrompt.contains("PERSISTED-SESSION-DETAIL"))
                answer("تمت الاستعادة")
            }).toList()
            assertTrue(store.messages.any { it.content == "PERSISTED-SESSION-DETAIL" })
            assertEquals("COMPLETED", store.session.value!!.status)
        } finally { restored.close() }
    }

    @Test fun `actor message or trace persistence failures propagate and never claim completion`() = runBlocking {
        for (failure in listOf("agent_message", "insertRunTrace", "incrementTokenTotals")) {
            val store = RuntimeDao().apply { fail = failure }
            val orchestrator = TeamOrchestrator(store.dao)
            try {
                val error = runCatching {
                    orchestrator.runTurn(config(), "session", "مرحبا", emptyMap(), AgentInvoker { answer() }).toList()
                }.exceptionOrNull()
                assertNotNull(failure, error)
                assertEquals(failure, "FAILED", store.session.value!!.status)
                assertFalse(store.traces.any { it.event == "run_complete" })
            } finally { orchestrator.close() }
        }
    }

    @Test fun `all-target debate dispatches every configured role exactly once`() = runBlocking {
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao)
        val calls = CopyOnWriteArrayList<AgentInvocation>()
        try {
            val team = config(OrchestrationMode.DEBATE_4PHASE).copy(
                memberBotIds = listOf("captain", "coder", "critic", "writer"), maxRounds = 1,
            )
            orchestrator.runTurn(team, "session", "@all وزّع الأدوار على الفريق", emptyMap(), AgentInvoker {
                calls += it
                answer("نتيجة ${it.botId}")
            }).toList()

            assertEquals(listOf("captain", "coder", "critic", "writer"), calls.map { it.botId }.sorted())
            assertEquals(4, store.messages.count { it.senderType == "AGENT" })
        } finally { orchestrator.close() }
    }

    @Test fun `parallel debate worker progress and totals remain cumulative`() = runBlocking {
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao)
        val started = Channel<AgentInvocation>(Channel.UNLIMITED)
        val gates = Channel<Unit>(Channel.UNLIMITED)
        val calls = AtomicInteger()
        try {
            val team = config(OrchestrationMode.DEBATE_4PHASE).copy(memberBotIds = listOf("captain", "worker", "worker2"), maxRounds = 2)
            val run = launch {
                orchestrator.runTurn(team, "session", "حلل المسألة", emptyMap(), AgentInvoker {
                    started.send(it)
                    if (it.botId != "captain") gates.receive()
                    answer("جواب ${calls.incrementAndGet()}")
                }).collect()
            }
            withTimeout(5_000) { repeat(2) { started.receive() } }
            assertEquals(2, store.session.value!!.currentHop)
            repeat(2) { gates.send(Unit) }
            withTimeout(5_000) { repeat(2) { started.receive() } }
            assertEquals("RUNNING", store.session.value!!.status)
            assertEquals(2, store.session.value!!.currentRound)
            assertEquals(4, store.session.value!!.currentHop)
            assertEquals(20, store.session.value!!.totalInputTokens)
            repeat(2) { gates.send(Unit) }
            withTimeout(5_000) { run.join() }
            assertEquals(5, calls.get())
            assertEquals(50, store.session.value!!.totalInputTokens)
            assertEquals(25, store.session.value!!.totalOutputTokens)
            assertEquals(5, store.session.value!!.currentHop)
        } finally { orchestrator.close() }
    }

    @Test fun `pending approval is emitted live and cancellation preserves its progress`() = runBlocking {
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao)
        val waiting = CompletableDeferred<Unit>()
        try {
            val run = launch {
                orchestrator.runTurn(config(), "session", "نفذ المهمة", emptyMap(), AgentInvoker {
                    answer().copy(toolCalls = listOf(com.openminis.app.multiagent.model.ToolCallRequest("call", "file_write", "{}")))
                }, allowedToolsByBot = mapOf("captain" to setOf("file_write"))).collect {
                    if (it.event == "awaiting_approval") waiting.complete(Unit)
                }
            }
            withTimeout(5_000) { waiting.await() }
            assertEquals("AWAITING_APPROVAL", store.session.value!!.status)
            assertEquals(1, store.session.value!!.currentRound)
            assertEquals(1, store.session.value!!.currentHop)
            assertEquals(10, store.session.value!!.totalInputTokens)
            assertEquals(1, orchestrator.pendingActions("session").size)
            orchestrator.cancel("session")
            withTimeout(5_000) { run.join() }
            assertEquals("CANCELLED", store.session.value!!.status)
            assertEquals(1, store.session.value!!.currentHop)
            assertTrue(orchestrator.pendingActions("session").isEmpty())
        } finally { orchestrator.close() }
    }

    @Test fun `tool approval persistence errors fail the owning run rather than fake success`() = runBlocking {
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao, executeApprovedTool = { "تم" })
        val waiting = CompletableDeferred<Unit>()
        var runError: Throwable? = null
        try {
            val run = launch {
                runError = runCatching {
                    orchestrator.runTurn(config(), "session", "نفذ المهمة", emptyMap(), AgentInvoker {
                        answer().copy(toolCalls = listOf(com.openminis.app.multiagent.model.ToolCallRequest("call", "file_write", "{}")))
                    }, allowedToolsByBot = mapOf("captain" to setOf("file_write"))).collect {
                        if (it.event == "awaiting_approval") waiting.complete(Unit)
                    }
                }.exceptionOrNull()
            }
            withTimeout(5_000) { waiting.await() }
            store.fail = "insertRunTrace"
            val action = orchestrator.pendingActions("session").single()
            assertNotNull(runCatching { orchestrator.approvePendingAction(action.id) }.exceptionOrNull())
            withTimeout(5_000) { run.join() }
            assertNotNull(runError)
            assertEquals("FAILED", store.session.value!!.status)
            assertFalse(store.traces.any { it.event == "run_complete" })
        } finally { orchestrator.close() }
    }

    /** Proxy only replaces the Room boundary; all orchestration code runs unchanged. */
    @Test fun `strict identity and roster question use one captain call`() = runBlocking {
        assertTrue(isSimpleTeamRosterQuestion("مين معي حاليا"))
        assertTrue(isSimpleTeamRosterQuestion("who is here"))
        val prompt = TeamContextBuilder().build("تعليمات الدور", "contract", emptyList(), emptyList(), emptySet(), identity = TeamAgentIdentity("الناقد", "@critic", "ضابط الجودة", listOf("@captain — القائد")))
        assertTrue(prompt.contains("أنت الناقد (@critic)"))
        assertTrue(prompt.contains("Never say you are a Google model, ALMUTABASIR"))
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao)
        val calls = CopyOnWriteArrayList<AgentInvocation>()
        try {
            orchestrator.runTurn(config(), "session", "مين معي", mapOf("captain" to "دور القائد"), AgentInvoker {
                calls += it
                answer("1. القائد\n2. الباحث")
            }, identitiesByBot = mapOf("captain" to TeamAgentIdentity("القائد", "@captain", "المنسق", listOf("@worker — الباحث")))).toList()
            assertEquals(listOf("captain"), calls.map { it.botId })
            assertTrue(calls.single().systemPrompt.contains("team-identification"))
        } finally { orchestrator.close() }
    }

    private class RuntimeDao(initialInput: Int = 0, initialOutput: Int = 0) {
        val session = MutableStateFlow<TeamSessionEntity?>(TeamSessionEntity("session", "team", "جلسة", "IDLE", null, initialInput, initialOutput, 0.0, 0, 0, 0, 0))
        val messages = CopyOnWriteArrayList<TeamMessageEntity>()
        val traces = CopyOnWriteArrayList<RunTraceEntity>()
        val states = CopyOnWriteArrayList<TeamSessionEntity>()
        val blackboard = CopyOnWriteArrayList<BlackboardEntryEntity>()
        @Volatile var fail: String? = null
        val dao = Proxy.newProxyInstance(AgentTeamDao::class.java.classLoader, arrayOf(AgentTeamDao::class.java)) { _, method, args ->
            synchronized(this) {
                val values = args.orEmpty()
                if (fail == method.name || (fail == "agent_message" && method.name == "insertMessage" && (values[0] as TeamMessageEntity).senderType == "AGENT")) {
                    throw IllegalStateException("disk failure: ${method.name}")
                }
                when (method.name) {
                    "getSession" -> session.value
                    "observeSession" -> session
                    "observeMessages" -> MutableStateFlow(messages.toList())
                    "observeBlackboard", "observeSubtasks", "observeRunTraces" -> MutableStateFlow(emptyList<Any>())
                    "messages", "visibleMessages" -> messages.toList()
                    "blackboard" -> blackboard.toList()
                    "insertMessage" -> { messages += values[0] as TeamMessageEntity; Unit }
                    "insertRunTrace" -> { traces += values[0] as RunTraceEntity; Unit }
                    "upsertBlackboard" -> { blackboard += values[0] as BlackboardEntryEntity; Unit }
                    "updateSessionState" -> {
                        session.value = session.value!!.copy(status = values[1] as String, currentRound = values[2] as Int, currentHop = values[3] as Int)
                        states += session.value!!
                        Unit
                    }
                    "incrementTokenTotals" -> {
                        val old = session.value!!
                        session.value = old.copy(totalInputTokens = old.totalInputTokens + values[1] as Int, totalOutputTokens = old.totalOutputTokens + values[2] as Int)
                        Unit
                    }
                    "toString" -> "RuntimeDao"
                    "hashCode" -> System.identityHashCode(this)
                    else -> Unit
                }
            }
        } as AgentTeamDao
    }
}
