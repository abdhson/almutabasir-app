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
import com.openminis.app.data.model.LLMError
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
                }, identitiesByBot = emptyMap()).toList()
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
                identitiesByBot = emptyMap()).toList()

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
                }, identitiesByBot = emptyMap()).toList()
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
                }, identitiesByBot = emptyMap()).collect()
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
                    request.onAttemptStart(1, false)
                    request.onUsage(1, 10, 1)
                    request.onUsage(1, 10, 3)
                    request.onUsage(1, 10, 3)
                    streamed.complete(Unit)
                    finish.await()
                    answer(input = 10, output = 5)
                }, identitiesByBot = emptyMap()).collect()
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
                }, identitiesByBot = emptyMap()).toList()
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
            }, identitiesByBot = emptyMap()).toList()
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
            }, identitiesByBot = emptyMap()).toList()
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
                }, identitiesByBot = emptyMap()).collect()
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
                }, identitiesByBot = emptyMap()).collect()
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
                }, identitiesByBot = emptyMap()).collect()
            }
            withTimeout(5_000) { started.await() }
            orchestrator.runTurn(config().copy(memberBotIds = listOf("captain")), "session", "مرحبا", emptyMap(), AgentInvoker { answer() }, identitiesByBot = emptyMap()).toList()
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
            orchestrator.runTurn(team, "session", "راجع الحل عبر الأدوار", emptyMap(), AgentInvoker {
                calls += it
                when (it.botId) {
                    "captain" -> answer("FACT-CHANNEL-WhatsApp", done = false, mentions = "[\"@coder\"]")
                    "coder" -> {
                        assertTrue("coder user request omitted captain reply", it.userPrompt.contains("FACT-CHANNEL-WhatsApp"))
                        answer("CODER-KEEPS-WhatsApp", done = false, mentions = "[\"@critic\"]")
                    }
                    else -> {
                        assertTrue("critic prompt omitted captain reply", it.systemPrompt.contains("FACT-CHANNEL-WhatsApp"))
                        assertTrue("critic user request omitted coder reply", it.userPrompt.contains("CODER-KEEPS-WhatsApp"))
                        answer("CRITIC-REVIEWED-WhatsApp")
                    }
                }
            }, identitiesByBot = emptyMap()).toList()

            assertEquals(listOf("captain", "coder", "critic"), calls.map { it.botId })
            assertEquals(3, store.messages.count { it.senderType == "AGENT" })
        } finally { orchestrator.close() }
    }

    @Test fun `explicit user mentions route only named bots and all broadcasts once`() = runBlocking {
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao)
        val roles = listOf("captain", "coder", "critic", "writer")
        val team = config(OrchestrationMode.DEBATE_4PHASE).copy(memberBotIds = roles, maxRounds = 3)
        val identities = roles.associateWith { botId -> TeamAgentIdentity(botId, "@$botId", "عضو") }
        val calls = CopyOnWriteArrayList<String>()
        try {
            val directPrompt = "راجعوا الخطة @captain و@critic؛ بريد user@mail.com. مثال:\n```kotlin\nval target = \"@coder\"\n```\n😀"
            orchestrator.runTurn(team, "session", directPrompt, emptyMap(), AgentInvoker {
                calls += it.botId
                answer("رد ${it.botId}")
            }, identitiesByBot = identities).toList()
            assertEquals(listOf("captain", "critic"), calls.toList())

            calls.clear()
            orchestrator.runTurn(team.copy(orchestrationMode = OrchestrationMode.GROUP_CHAT_MENTION), "session", "@all اقترح فكرة تطبيق يومية", emptyMap(), AgentInvoker {
                calls += it.botId
                answer("رد ${it.botId}")
            }, identitiesByBot = identities).toList()
            assertEquals(roles, calls.toList())
            assertEquals(6, store.messages.count { it.senderType == "AGENT" })
            assertEquals(1, calls.count { it == "writer" })
            assertEquals(1, store.messages.count { it.senderType == "AGENT" && it.senderBotId == "writer" })
            assertEquals("COMPLETED", store.session.value!!.status)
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
            }, identitiesByBot = emptyMap()).toList()

            assertEquals(listOf("captain"), calls.map { it.botId })
            assertEquals("COMPLETED", store.session.value!!.status)
            assertTrue(store.messages.none { it.senderBotId == "ghost_bot" })
        } finally { orchestrator.close() }
    }

    @Test fun `resume all skips completed final agents and preserves all five replies`() = runBlocking {
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao)
        val roles = listOf("captain", "researcher", "coder", "critic", "writer")
        val team = config(OrchestrationMode.GROUP_CHAT_MENTION).copy(memberBotIds = roles, captainBotId = "captain")
        val oldTurn = "interrupted-turn"
        assertEquals(1, store.dao.claimSessionTurn("session", oldTurn, 1L))
        store.messages += TeamMessageEntity("old-prompt", "session", oldTurn, "USER", null, "[]", "USER_PROMPT", "@all أكمل المهمة", null, false, 0, 0, null, 0, 0, null, null, "SENT", 1L)
        roles.take(3).forEachIndexed { index, botId ->
            store.messages += TeamMessageEntity("old-$botId", "session", oldTurn, "AGENT", botId, "[]", "FINAL", "OLD-$botId", null, false, 1, index + 1, null, 0, 0, null, null, "SENT", 2L + index)
        }
        assertEquals(1, store.dao.markSessionInterrupted("session", oldTurn, Long.MAX_VALUE, 3L))
        val calls = CopyOnWriteArrayList<String>()
        try {
            orchestrator.runTurn(team, "session", "@all أكمل المهمة", emptyMap(), AgentInvoker {
                calls += it.botId
                answer("NEW-${it.botId}")
            }, identitiesByBot = roles.associateWith { TeamAgentIdentity(it, "@$it", "عضو") }, resumeFromTurnId = oldTurn).toList()
            assertEquals(listOf("critic", "writer"), calls.toList())
            assertEquals(roles, store.messages.filter { it.senderType == "AGENT" && it.messageKind == "FINAL" }.map { it.senderBotId })
            assertEquals("COMPLETED", store.session.value!!.status)
            assertTrue(store.traces.any { it.event == "run_started" && it.metadataJson?.contains("restart_of") == true })
        } finally { orchestrator.close() }
    }

    @Test fun `mention hop limit preserves partial replies and fails instead of inventing completion`() = runBlocking {
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao)
        val calls = CopyOnWriteArrayList<String>()
        val team = config(OrchestrationMode.GROUP_CHAT_MENTION).copy(
            memberBotIds = listOf("captain", "coder", "critic"), maxHopsPerTurn = 2,
        )
        try {
            val traces = orchestrator.runTurn(team, "session", "حلل هذه المسألة", emptyMap(), AgentInvoker { request ->
                calls += request.botId
                if (request.botId == "captain") answer("خطة أولية محفوظة", done = false, mentions = "[\"@coder\"]")
                else answer("تصحيح جزئي محفوظ", done = false, mentions = "[\"@critic\"]")
            }, identitiesByBot = emptyMap()).toList()
            assertEquals(listOf("captain", "coder"), calls)
            assertEquals("FAILED", store.session.value!!.status)
            assertEquals(listOf("خطة أولية محفوظة", "تصحيح جزئي محفوظ"), store.messages.filter { it.senderType == "AGENT" }.map { it.content })
            assertTrue(store.messages.none { it.senderType == "AGENT" && it.messageKind == "FINAL" })
            assertTrue(traces.any { it.event == "hop_budget_exhausted" })
            assertTrue(store.messages.any { it.senderType == "SYSTEM" && it.content.contains("maxHopsPerTurn") })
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
            orchestrator.runTurn(team, "session", "ابنِ NightCart: أداة طلبات Offline-first ومزامنة وتقرير CSV.", emptyMap(), AgentInvoker { request ->
                calls += request.botId
                when (calls.size) {
                    1 -> answer("قرار captain: أولوية حفظ الطلب محلياً، ثم مزامنته عند الاتصال؛ الخطران هما تكرار الإرسال وتضارب التعديلات.", false, "[\"@coder\"]")
                    2 -> {
                        assertTrue("coder user request omitted captain decision", request.userPrompt.contains("قرار captain"))
                        answer("NightCart OrderRepository.kt: outbox محلي بحالة PENDING؛ مزامنة WhatsApp عند الاتصال؛ CSV. لكن المفتاح غير ثابت وقد يستبدل تحديث قديم نسخة أحدث.", false, "[\"@critic\"]")
                    }
                    3 -> {
                        assertTrue("critic prompt omitted earlier captain decision", request.systemPrompt.contains("قرار captain"))
                        assertTrue("critic user request omitted coder artifact", request.userPrompt.contains("OrderRepository.kt"))
                        answer("نقد critic: ثغرة ١ غياب idempotency ثابت يكرر الطلب عند retry؛ ثغرة ٢ last-write-wins يمحو تعديل الجهاز الأحدث.", false, "[\"@coder\"]")
                    }
                    4 -> {
                        assertTrue("coder revision user request omitted critic review", request.userPrompt.contains("نقد critic"))
                        answer("التعديل النهائي: unique idempotency key لكل order؛ optimistic version/CAS يرفض stale write؛ outbox يبقي التعديل المحلي.", false, "[\"@writer\"]")
                    }
                    5 -> {
                        assertTrue("writer prompt omitted captain decision", request.systemPrompt.contains("قرار captain"))
                        assertTrue("writer prompt omitted prior critic findings", request.systemPrompt.contains("last-write-wins"))
                        assertTrue("writer user request omitted idempotency correction", request.userPrompt.contains("idempotency"))
                        assertTrue("writer user request omitted optimistic-version correction", request.userPrompt.contains("optimistic version"))
                        answer("ملخص NightCart: احفظ محلياً أولاً، ثم زامن WhatsApp عند الاتصال؛ تمنع مفاتيح idempotency التكرار وتمنع CAS الكتابة فوق نسخة أحدث.")
                    }
                    else -> error("unexpected project invocation ${calls.size}")
                }
            }, identitiesByBot = emptyMap()).toList()
            assertEquals(listOf("captain", "coder", "critic", "coder", "writer"), calls.toList())
            assertEquals("COMPLETED", store.session.value!!.status)

            orchestrator.runTurn(team, "session", "طبّق التصحيح واكتب الخلاصة النهائية.", emptyMap(), AgentInvoker { request ->
                calls += request.botId
                when (calls.size) {
                    6 -> answer("سنصلح الآن ثغرتي المزامنة.", false, "[\"@coder\"]")
                    7 -> {
                        assertTrue(request.userPrompt.contains("ثغرتي المزامنة"))
                        answer("تم حفظ مفتاح idempotency ودمج التعديلات الأحدث.", false, "[\"@captain\",\"@captain\"]")
                    }
                    8 -> answer("الخلاصة: تدفق Offline-first كامل مع مزامنة آمنة وتقرير CSV.")
                    else -> error("unexpected correction invocation ${calls.size}")
                }
            }, identitiesByBot = emptyMap()).toList()
            assertEquals(listOf("captain", "coder", "critic", "coder", "writer", "captain", "coder", "captain"), calls.toList())
            assertEquals("COMPLETED", store.session.value!!.status)
            assertEquals(2, store.messages.count { it.senderType == "USER" })
        } finally { orchestrator.close() }
    }

    @Test fun `debugging chain critic coder captain survives orchestrator recreation with memory intact`() = runBlocking {
        val store = RuntimeDao()
        val first = TeamOrchestrator(store.dao)
        val calls = CopyOnWriteArrayList<String>()
        val debugTeam = config(OrchestrationMode.GROUP_CHAT_MENTION).copy(
            captainBotId = "critic", memberBotIds = listOf("critic", "coder", "captain"), maxHopsPerTurn = 4,
        )
        first.runTurn(debugTeam, "debug-room", "@critic شخّص race وmemory leak وتكرار الحفظ من السجل.", emptyMap(), AgentInvoker { request ->
            calls += request.botId
            when (calls.size) {
                1 -> answer("تشخيص critic: race عند flush متزامن؛ leak بسبب listener بلا إزالة؛ تكرار بسبب retry قبل commit.", false, "[\"@coder\"]")
                2 -> {
                    assertTrue("coder user request omitted critic diagnosis", request.userPrompt.contains("race عند flush"))
                    answer("إصلاح coder: Mutex للـflush، إغلاق listener في finally، ومفتاح idempotency داخل transaction.", false, "[\"@captain\"]")
                }
                3 -> {
                    assertTrue("captain user request omitted coder repair", request.userPrompt.contains("مفتاح idempotency"))
                    answer("اعتمد captain الإصلاح؛ اختبر التزامن والإلغاء وإعادة المحاولة بعد restart.")
                }
                else -> error("unexpected debugging invocation ${calls.size}")
            }
        }, identitiesByBot = emptyMap()).toList()
        first.close()

        val restored = TeamOrchestrator(store.dao)
        try {
            restored.runTurn(config(OrchestrationMode.GROUP_CHAT_MENTION), "debug-room", "أعد خطة التحقق من إصلاح السجل السابق.", emptyMap(), AgentInvoker { request ->
                assertTrue("restored context omitted critic diagnosis", request.systemPrompt.contains("race عند flush"))
                assertTrue("restored context omitted coder listener repair", request.systemPrompt.contains("listener في finally"))
                assertTrue("restored context omitted idempotency repair", request.systemPrompt.contains("idempotency"))
                answer("خطة الاختبار المستعادة: race، listener، idempotency بعد restart.")
            }, identitiesByBot = emptyMap()).toList()
            assertEquals(listOf("critic", "coder", "captain"), calls.toList())
            assertEquals("COMPLETED", store.session.value!!.status)
        } finally { restored.close() }
    }

    @Test fun `conflicting replacement cancels old run and persists only the new requirement response`() = runBlocking {
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao)
        val firstStarted = CompletableDeferred<Unit>()
        val oneBot = config().copy(memberBotIds = listOf("captain"))
        try {
            val obsolete = launch {
                orchestrator.runTurn(oneBot, "conflict-room", "مطلب متناقض: لا تحفظ محلياً، لكن اعمل offline.", emptyMap(), AgentInvoker {
                    firstStarted.complete(Unit)
                    awaitCancellation()
                }, identitiesByBot = emptyMap()).toList()
            }
            withTimeout(5_000) { firstStarted.await() }
            orchestrator.runTurn(oneBot, "conflict-room", "المتطلب الجديد فقط: اعتمد local-first مع مزامنة لاحقة.", emptyMap(), AgentInvoker { request ->
                assertEquals("المتطلب الجديد فقط: اعتمد local-first مع مزامنة لاحقة.", request.userPrompt)
                answer("اعتمدت المتطلب الجديد local-first فقط.")
            }, identitiesByBot = emptyMap()).toList()
            withTimeout(5_000) { obsolete.join() }
            assertTrue("المهمة الأولى ألغيت عند استبدالها", obsolete.isCancelled)
            assertEquals(listOf("اعتمدت المتطلب الجديد local-first فقط."), store.messages.filter { it.senderType == "AGENT" }.map { it.content })
            assertEquals("COMPLETED", store.session.value!!.status)
            assertFalse(store.traces.any { it.event == "run_cancelled" && it.error.orEmpty().contains("local-first") })
        } finally { orchestrator.close() }
    }

    @Test fun `room histories remain isolated while each room retains its own five-turn context`() = runBlocking {
        val roomA = RuntimeDao()
        val roomB = RuntimeDao()
        val orchestratorA = TeamOrchestrator(roomA.dao)
        val orchestratorB = TeamOrchestrator(roomB.dao)
        val oneBot = config().copy(memberBotIds = listOf("captain"))
        try {
            repeat(5) { index ->
                orchestratorA.runTurn(oneBot, "room-a", "تفصيل A-$index", emptyMap(), AgentInvoker { answer("MEMORY-ROOM-A-$index") }, identitiesByBot = emptyMap()).toList()
            }
            orchestratorB.runTurn(oneBot, "room-b", "ابدأ غرفة B", emptyMap(), AgentInvoker { request ->
                assertFalse(request.systemPrompt.contains("MEMORY-ROOM-A"))
                answer("MEMORY-ROOM-B فقط")
            }, identitiesByBot = emptyMap()).toList()
            orchestratorA.runTurn(oneBot, "room-a", "استرجع سياق غرفة A", emptyMap(), AgentInvoker { request ->
                (0..4).forEach { assertTrue(request.systemPrompt.contains("MEMORY-ROOM-A-$it")) }
                assertFalse(request.systemPrompt.contains("MEMORY-ROOM-B"))
                answer("تم استرجاع خمسة تفاصيل من غرفة A فقط")
            }, identitiesByBot = emptyMap()).toList()
            assertEquals(12, roomA.messages.count { it.senderType == "USER" || it.senderType == "AGENT" })
            assertEquals(2, roomB.messages.count { it.senderType == "USER" || it.senderType == "AGENT" })
        } finally { orchestratorA.close(); orchestratorB.close() }
    }

    @Test fun `similar answers in separate turns are not suppressed as within-turn duplicates`() = runBlocking {
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao)
        val oneBot = config().copy(memberBotIds = listOf("captain"))
        try {
            listOf("4815", "4816").forEach { version ->
                orchestrator.runTurn(oneBot, "session", "تحقق من إصدار الطلب $version", emptyMap(), AgentInvoker {
                    answer("تم التحقق من إصدار السجل $version، والطلب محفوظ محلياً.")
                }, identitiesByBot = emptyMap()).toList()
            }
            val replies = store.messages.filter { it.senderType == "AGENT" }
            assertEquals(2, replies.size)
            assertTrue(replies.all { it.messageKind == "FINAL" })
            assertTrue(replies[0].content.contains("4815"))
            assertTrue(replies[1].content.contains("4816"))
            assertEquals("COMPLETED", store.session.value!!.status)
        } finally { orchestrator.close() }
    }

    @Test fun `duplicate suppression is isolated per bot but catches repeats from one bot`() = runBlocking {
        val teamStore = RuntimeDao()
        val team = TeamOrchestrator(teamStore.dao)
        try {
            team.runTurn(config(), "team-session", "@all أعطِ جواباً مختصراً", emptyMap(), AgentInvoker {
                answer("إجابة مشتركة مقصودة")
            }, identitiesByBot = emptyMap()).toList()
            val teamReplies = teamStore.messages.filter { it.senderType == "AGENT" }
            assertEquals("different bots retain identical answers", 2, teamReplies.size)
            assertTrue(teamReplies.all { it.messageKind == "FINAL" })
            assertTrue(teamStore.traces.none { it.event == "duplicate_similarity_warning" })
            assertTrue(teamStore.messages.none { it.messageKind == "STATUS" && it.content.contains("تم تجاهل رد مكرر") })
        } finally { team.close() }

        val oneBotStore = RuntimeDao()
        val oneBotTeam = TeamOrchestrator(oneBotStore.dao)
        var calls = 0
        try {
            oneBotTeam.runTurn(
                config(OrchestrationMode.GROUP_CHAT_MENTION).copy(memberBotIds = listOf("captain")),
                "one-bot-session", "@captain كرر الإجابة مرة واحدة", emptyMap(), AgentInvoker {
                    calls++
                    answer("إجابة واحدة", done = calls > 1, mentions = if (calls == 1) "[\"@captain\"]" else "[]")
                },
                identitiesByBot = emptyMap()).toList()
            val oneBotReplies = oneBotStore.messages.filter { it.senderType == "AGENT" }
            assertTrue("same bot repeats are detected", oneBotReplies.size >= 2)
            assertTrue(oneBotStore.traces.any { it.event == "duplicate_similarity_warning" })
            assertTrue(oneBotReplies.all { it.content == "إجابة واحدة" })
            assertTrue(oneBotReplies.none { it.messageKind == "STATUS" })
        } finally { oneBotTeam.close() }
    }

    @Test fun `sixty mixed prompts including blank long emoji email and code finish without routing leaks`() = runBlocking {
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao)
        val calls = AtomicInteger()
        val invokedPrompts = CopyOnWriteArrayList<String>()
        val team = config().copy(memberBotIds = listOf("captain"), maxRounds = 1, maxHopsPerTurn = 1)
        val prompts = List(60) { index -> when (index % 12) {
            0 -> ""
            1 -> " \t\n  "
            2 -> "😀🧪🛰️ رموز: <> {} [] / \\ ~"
            3 -> "Arabic + English مختلط: Offline-first order sync"
            4 -> "Contact user@mail.com; this @ is part of code: val email = \"user@mail.com\""
            5 -> "@coder @critic نص طلب منشن متعدد $index"
            6 -> "طلب طويل $index: " + "تفصيل-".repeat(700)
            7 -> "```kotlin\nfun saveOrder(id: String) = queue.add(id)\n```"
            8 -> "مرحبا $index، أريد مراجعة تقرير CSV"
            9 -> "نص يحوي JSON تالفاً: {\"mentions\":[\"@captain\",]}"
            10 -> "@captain @captain أعد الفحص دون تكرار $index"
            else -> "@ghost_bot مع علامات RTL ‏العربية‏ !@#$%^&*()_+-=$index"
        } }
        try {
            withTimeout(30_000) {
                prompts.forEachIndexed { index, prompt ->
                    orchestrator.runTurn(team, "session", prompt, emptyMap(), AgentInvoker {
                        calls.incrementAndGet()
                        invokedPrompts += it.userPrompt
                        answer("stress-response-$index")
                    }, identitiesByBot = emptyMap()).toList()
                }
            }
            assertEquals("كل مدخل من الستين يمر عبر الوكيل مرة واحدة", 60, calls.get())
            assertEquals("كل مدخل يحفظ مرة واحدة", 60, store.messages.count { it.senderType == "USER" })
            assertEquals("كل تشغيل ينتج رداً واحداً", 60, store.messages.count { it.senderType == "AGENT" })
            assertEquals("كل رد ضغط مرئي نهائي لا STATUS مكرر", 60, store.messages.count { it.senderType == "AGENT" && it.messageKind == "FINAL" })
            assertTrue(store.messages.filter { it.senderType == "AGENT" }.all { it.messageKind == "FINAL" })
            assertEquals("يصل كل prompt إلى الوكيل مرة واحدة وبالترتيب", prompts, invokedPrompts.toList())
            assertEquals("تنتهي كل جولات الضغط بحالة نهائية", "COMPLETED", store.session.value!!.status)
            assertTrue("تُحفظ المدخلات الفارغة/المسافات دون تعليق", store.messages.any { it.senderType == "USER" && it.content.isBlank() })
            assertTrue("لا تُفسر @ داخل البريد على أنها توجيه", store.messages.any { it.senderType == "USER" && it.content.contains("user@mail.com") })
            assertTrue("يصل النص الطويل كاملاً إلى التخزين", store.messages.any { it.senderType == "USER" && it.content.length > 4_000 })
        } finally { orchestrator.close() }
    }

    @Test fun `ambiguous provider timeout fails once rather than being retried or reported as cancellation`() = runBlocking {
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao)
        val attempts = AtomicInteger()
        try {
            orchestrator.runTurn(config().copy(memberBotIds = listOf("captain"), perAgentTimeoutSec = 1), "session", "اختبار مهلة المزود", emptyMap(), AgentInvoker { request ->
                attempts.incrementAndGet()
                try {
                    withTimeout(request.timeoutMs) { awaitCancellation() }
                } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
                    throw LLMError.AmbiguousTimeout(error)
                }
            }, identitiesByBot = emptyMap()).toList()
            assertEquals(1, attempts.get())
            assertEquals("FAILED", store.session.value!!.status)
            assertFalse(store.traces.any { it.event == "run_cancelled" })
            assertTrue(store.messages.any { it.messageKind == "ERROR" && it.content.contains("timed out after dispatch") })
        } finally { orchestrator.close() }
    }

    @Test fun `untyped provider failures are not retried by the orchestrator`() = runBlocking {
        for (code in listOf(429, 500)) {
            val store = RuntimeDao()
            val orchestrator = TeamOrchestrator(store.dao)
            val attempts = AtomicInteger()
            try {
                orchestrator.runTurn(config().copy(memberBotIds = listOf("captain")), "session", "اختبار خطأ المزود", emptyMap(), AgentInvoker {
                    attempts.incrementAndGet()
                    error("HTTP $code simulated")
                }, identitiesByBot = emptyMap()).toList()
                assertEquals("HTTP $code", 1, attempts.get())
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
            }, identitiesByBot = emptyMap()).toList()
            assertEquals("FAILED", store.session.value!!.status)
            assertTrue(store.messages.any { it.content.contains("لم يُرجع الوكيل محتوى") })
        } finally { orchestrator.close() }
    }

    @Test fun `single-bot DRAFT response is surfaced as one final without duplicate`() = runBlocking {
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao)
        try {
            orchestrator.runTurn(config().copy(memberBotIds = listOf("captain")), "session", "أعطني النتيجة", emptyMap(), AgentInvoker {
                AgentInvocationResult("""{"kind":"DRAFT","summary":"موجز داخلي","message":"نتيجة قابلة للعرض","done":false,"mentions":[]}""")
            }, identitiesByBot = emptyMap()).toList()
            val drafts = store.messages.filter { it.senderType == "AGENT" && it.messageKind == "DRAFT" }
            val finals = store.messages.filter { it.senderType == "AGENT" && it.messageKind == "FINAL" }
            assertTrue("البوت المنفرد يحوّل DRAFT إلى FINAL بدلاً من حفظ مسودة منفصلة", drafts.isEmpty())
            assertEquals(1, finals.size)
            assertEquals("نتيجة قابلة للعرض", finals.single().content)
            assertEquals("COMPLETED", store.session.value!!.status)
            assertFalse(store.messages.any { it.messageKind == "ERROR" })
        } finally { orchestrator.close() }
    }

    @Test fun `session messages survive orchestrator recreation and remain available as context`() = runBlocking {
        val store = RuntimeDao()
        val first = TeamOrchestrator(store.dao)
        first.runTurn(config().copy(memberBotIds = listOf("captain")), "session", "احفظ هذا التفصيل", emptyMap(), AgentInvoker {
            answer("PERSISTED-SESSION-DETAIL")
        }, identitiesByBot = emptyMap()).toList()
        first.close()

        val restored = TeamOrchestrator(store.dao)
        try {
            restored.runTurn(config().copy(memberBotIds = listOf("captain")), "session", "تابع", emptyMap(), AgentInvoker {
                assertTrue(it.systemPrompt.contains("PERSISTED-SESSION-DETAIL"))
                answer("تمت الاستعادة")
            }, identitiesByBot = emptyMap()).toList()
            assertTrue(store.messages.any { it.content == "PERSISTED-SESSION-DETAIL" })
            assertEquals("COMPLETED", store.session.value!!.status)
        } finally { restored.close() }
    }

    @Test fun `actor message or trace persistence failures propagate and never claim completion`() = runBlocking {
        for (failure in listOf("agent_message", "insertRunTrace", "incrementTokenTotalsForTurn")) {
            val store = RuntimeDao().apply { fail = failure }
            val orchestrator = TeamOrchestrator(store.dao)
            try {
                val error = runCatching {
                    orchestrator.runTurn(config(), "session", "مرحبا", emptyMap(), AgentInvoker { answer() }, identitiesByBot = emptyMap()).toList()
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
            }, identitiesByBot = emptyMap()).toList()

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
                }, identitiesByBot = emptyMap()).collect()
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
                }, allowedToolsByBot = mapOf("captain" to setOf("file_write")), identitiesByBot = emptyMap()).collect {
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
                    }, allowedToolsByBot = mapOf("captain" to setOf("file_write")), identitiesByBot = emptyMap()).collect {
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

    @Test fun `session claim is exclusive and stale turn writes cannot overwrite the active turn`() = runBlocking {
        val store = RuntimeDao()
        val claimed = store.dao.claimSessionTurn("session", "turn-new", 100L)
        assertEquals(1, claimed)
        assertEquals(0, store.dao.claimSessionTurn("session", "turn-racer", 101L))
        assertEquals(0, store.dao.updateSessionStateForTurn("session", "turn-racer", "FAILED", 9, 9, 102L))
        assertEquals(0, store.dao.heartbeatSessionTurn("session", "turn-racer", 103L))
        assertEquals(0, store.dao.incrementTokenTotalsForTurn("session", "turn-racer", 500, 500, 104L))
        assertEquals(1, store.dao.incrementTokenTotalsForTurn("session", "turn-new", 2, 3, 105L))
        assertEquals("turn-new", store.session.value!!.activeTurnId)
        assertEquals("RUNNING", store.session.value!!.status)
        assertEquals(2, store.session.value!!.totalInputTokens)
        assertEquals(3, store.session.value!!.totalOutputTokens)
    }

    @Test fun `stale turn cannot write messages traces blackboard or a partial response event`() = runBlocking {
        val store = RuntimeDao()
        assertEquals(1, store.dao.claimSessionTurn("session", "turn-old", 10L))
        assertEquals(1, store.dao.markSessionInterrupted("session", "turn-old", Long.MAX_VALUE, 20L))
        assertEquals(1, store.dao.claimSessionTurn("session", "turn-current", 30L))
        val message = TeamMessageEntity("old-message", "session", "turn-old", "AGENT", "coder", "[]", "FINAL", "stale", null, false, 1, 1, null, 0, 0, null, null, "SENT", 40L)
        val trace = RunTraceEntity("old-trace", "session", "turn-old", "coder", "[]", "agent_response", 40L, 0, 0, 0, null, null)
        val update = BlackboardEntryEntity("old-board", "session", "key", "FACT", "\"stale\"", "coder", 1, 40L)

        assertEquals(0, store.dao.insertMessageForTurn("session", "turn-old", message))
        assertEquals(0, store.dao.insertRunTraceForTurn("session", "turn-old", trace))
        assertEquals(0, store.dao.persistAgentResponseForTurn("session", "turn-old", trace, message, listOf(update)))
        assertTrue(store.messages.isEmpty())
        assertTrue(store.traces.isEmpty())
        assertTrue(store.blackboard.isEmpty())
        assertEquals("turn-current", store.session.value!!.activeTurnId)
    }

    @Test fun `twenty interrupted-and-reclaimed turns reject every stale heartbeat and status write`() = runBlocking {
        val store = RuntimeDao()
        repeat(20) { index ->
            val oldTurn = "old-$index"
            val newTurn = "new-$index"
            val base = index * 10L
            assertEquals(1, store.dao.claimSessionTurn("session", oldTurn, base))
            assertEquals(1, store.dao.markSessionInterrupted("session", oldTurn, Long.MAX_VALUE, base + 1))
            assertEquals(1, store.dao.claimSessionTurn("session", newTurn, base + 2))
            assertEquals(0, store.dao.heartbeatSessionTurn("session", oldTurn, base + 3))
            assertEquals(0, store.dao.updateSessionStateForTurn("session", oldTurn, "FAILED", 99, 99, base + 4))
            assertEquals(0, store.dao.incrementTokenTotalsForTurn("session", oldTurn, 900, 900, base + 5))
            assertEquals(newTurn, store.session.value!!.activeTurnId)
            assertEquals("RUNNING", store.session.value!!.status)
            assertEquals(1, store.dao.finishSessionTurn("session", newTurn, "COMPLETED", 1, 1, base + 6))
        }
    }

    @Test fun `retry usage snapshots are summed per attempt without double counting final response`() = runBlocking {
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao)
        try {
            orchestrator.runTurn(config().copy(memberBotIds = listOf("captain")), "session", "اختبر محاولتي المزود", emptyMap(), AgentInvoker { request ->
                request.onAttemptStart(1, false)
                request.onUsage(1, 10, 2)
                request.onUsage(1, 10, 5)
                request.onAttemptStart(2, true)
                request.onUsage(2, 8, 1)
                request.onUsage(2, 9, 3)
                answer("تم", input = 9, output = 3)
            }, identitiesByBot = emptyMap()).toList()
            assertEquals(19, store.session.value!!.totalInputTokens)
            assertEquals(8, store.session.value!!.totalOutputTokens)
            assertEquals("COMPLETED", store.session.value!!.status)
        } finally { orchestrator.close() }
    }

    @Test fun `late old provider response cannot persist after a replacement turn claims the session`() = runBlocking {
        val store = RuntimeDao()
        val oldOrchestrator = TeamOrchestrator(store.dao)
        val newOrchestrator = TeamOrchestrator(store.dao)
        val oldStarted = CompletableDeferred<Unit>()
        val releaseOld = CompletableDeferred<Unit>()
        val newStarted = CompletableDeferred<Unit>()
        val releaseNew = CompletableDeferred<Unit>()
        val oneBot = config().copy(memberBotIds = listOf("captain"))
        val oldRun = launch {
            oldOrchestrator.runTurn(oneBot, "session", "الطلب القديم", emptyMap(), AgentInvoker {
                oldStarted.complete(Unit)
                releaseOld.await()
                answer("OLD-STALE-RESPONSE")
            }, identitiesByBot = emptyMap()).toList()
        }
        try {
            withTimeout(5_000) { oldStarted.await() }
            val oldTurn = store.session.value!!.activeTurnId!!
            assertEquals(1, store.dao.markSessionInterrupted("session", oldTurn, Long.MAX_VALUE, System.currentTimeMillis()))
            val newRun = launch {
                newOrchestrator.runTurn(oneBot, "session", "الطلب الجديد", emptyMap(), AgentInvoker {
                    newStarted.complete(Unit)
                    releaseNew.await()
                    answer("NEW-CURRENT-RESPONSE")
                }, identitiesByBot = emptyMap()).toList()
            }
            withTimeout(5_000) { newStarted.await() }
            val newTurn = store.session.value!!.activeTurnId!!
            assertTrue(newTurn != oldTurn)
            releaseOld.complete(Unit)
            withTimeout(5_000) { oldRun.join() }
            assertTrue(oldRun.isCancelled)
            assertEquals(newTurn, store.session.value!!.activeTurnId)
            assertEquals("RUNNING", store.session.value!!.status)
            assertFalse(store.messages.any { it.content == "OLD-STALE-RESPONSE" })
            releaseNew.complete(Unit)
            withTimeout(5_000) { newRun.join() }
            assertEquals("COMPLETED", store.session.value!!.status)
            assertEquals(listOf("NEW-CURRENT-RESPONSE"), store.messages.filter { it.senderType == "AGENT" }.map { it.content })
        } finally {
            releaseOld.complete(Unit)
            releaseNew.complete(Unit)
            oldOrchestrator.close()
            newOrchestrator.close()
        }
    }

    @Test fun `interrupted detection is conditional and idempotent`() = runBlocking {
        val store = RuntimeDao()
        assertEquals(1, store.dao.claimSessionTurn("session", "turn-stale", 10L))
        assertEquals(1, store.dao.markSessionInterrupted("session", "turn-stale", 20L, 30L))
        assertEquals(0, store.dao.markSessionInterrupted("session", "turn-stale", 20L, 31L))
        assertEquals("INTERRUPTED", store.session.value!!.status)
        assertEquals("turn-stale", store.session.value!!.activeTurnId)
        assertEquals(0, store.dao.finishSessionTurn("session", "other-turn", "COMPLETED", 1, 1, 40L))
        assertEquals("INTERRUPTED", store.session.value!!.status)

        val pausedStore = RuntimeDao().also { it.session.value = it.session.value!!.copy(status = "PAUSED", activeTurnId = "paused-turn", updatedAt = 10L) }
        assertEquals(1, pausedStore.dao.markSessionInterrupted("session", "paused-turn", 20L, 30L))
        assertEquals("INTERRUPTED", pausedStore.session.value!!.status)
    }

    @Test fun `separate orchestrators cannot run the same session concurrently`() = runBlocking {
        val store = RuntimeDao()
        val first = TeamOrchestrator(store.dao)
        val second = TeamOrchestrator(store.dao)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val running = launch {
            first.runTurn(config(), "session", "الأولى", emptyMap(), AgentInvoker {
                entered.complete(Unit)
                release.await()
                answer("تمت الأولى")
            }, identitiesByBot = emptyMap()).toList()
        }
        try {
            entered.await()
            val rejected = runCatching {
                second.runTurn(config(), "session", "الثانية", emptyMap(), AgentInvoker { answer("لا يجب أن تعمل") }, identitiesByBot = emptyMap()).toList()
            }
            assertTrue(rejected.isFailure)
            assertEquals("RUNNING", store.session.value!!.status)
            assertEquals(1, store.messages.count { it.messageKind == "USER_PROMPT" })
            release.complete(Unit)
            running.join()
            assertEquals("COMPLETED", store.session.value!!.status)
        } finally {
            release.complete(Unit)
            first.close()
            second.close()
        }
    }

    @Test fun `api call cap stops later agents while preserving earlier response`() = runBlocking {
        val store = RuntimeDao()
        val orchestrator = TeamOrchestrator(store.dao)
        val calls = AtomicInteger()
        try {
            orchestrator.runTurn(
                config().copy(maxApiCallsPerRun = 1), "session", "طلب متعدد الخطوات", emptyMap(), AgentInvoker { request ->
                    calls.incrementAndGet()
                    request.onAttemptStart(1, false)
                    answer("نتيجة محفوظة")
                },
                identitiesByBot = emptyMap()).toList()
            assertEquals(2, calls.get()) // second invocation reaches its gate and is stopped there
            assertEquals(1, store.messages.count { it.senderType == "AGENT" })
            assertTrue(store.messages.any { it.senderType == "SYSTEM" && it.messageKind == "ERROR" && it.content.contains("سقف استدعاءات API") })
            assertEquals("FAILED", store.session.value!!.status)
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
                val agentMessage = when (method.name) {
                    "insertMessage" -> values.getOrNull(0) as? TeamMessageEntity
                    "insertMessageForTurn" -> values.getOrNull(2) as? TeamMessageEntity
                    "persistAgentResponseForTurn" -> values.getOrNull(3) as? TeamMessageEntity
                    else -> null
                }
                val failureAlias = if (method.name == "insertRunTraceForTurn") "insertRunTrace" else method.name
                if (fail == method.name || fail == failureAlias || (fail == "agent_message" && agentMessage?.senderType == "AGENT")) {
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
                    "insertMessageForTurn" -> {
                        if (session.value!!.activeTurnId == values[1]) { messages += values[2] as TeamMessageEntity; 1 } else 0
                    }
                    "insertRunTrace" -> { traces += values[0] as RunTraceEntity; Unit }
                    "insertRunTraceForTurn" -> {
                        if (session.value!!.activeTurnId == values[1]) { traces += values[2] as RunTraceEntity; 1 } else 0
                    }
                    "upsertBlackboard" -> { blackboard += values[0] as BlackboardEntryEntity; Unit }
                    "persistAgentResponseForTurn" -> {
                        if (session.value!!.activeTurnId == values[1]) {
                            traces += values[2] as RunTraceEntity
                            blackboard += values[4] as List<BlackboardEntryEntity>
                            messages += values[3] as TeamMessageEntity
                            1
                        } else 0
                    }
                    "claimSessionTurn" -> {
                        val old = session.value!!
                        val id = values[1] as String
                        if ((old.status in setOf("IDLE", "COMPLETED", "FAILED", "CANCELLED") || (old.status == "INTERRUPTED" && old.activeTurnId != null)) && (old.activeTurnId == null || old.status == "INTERRUPTED")) {
                            session.value = old.copy(status = "RUNNING", activeTurnId = id, updatedAt = values[2] as Long)
                            1
                        } else 0
                    }
                    "updateSessionStateForTurn" -> {
                        val old = session.value!!
                        if (old.activeTurnId == values[1]) {
                            session.value = old.copy(status = values[2] as String, currentRound = values[3] as Int, currentHop = values[4] as Int, updatedAt = values[5] as Long)
                            states += session.value!!
                            1
                        } else 0
                    }
                    "heartbeatSessionTurn" -> {
                        val old = session.value!!
                        if (old.activeTurnId == values[1] && old.status in setOf("RUNNING", "PAUSED", "AWAITING_APPROVAL")) {
                            session.value = old.copy(updatedAt = values[2] as Long); 1
                        } else 0
                    }
                    "markSessionInterrupted" -> {
                        val old = session.value!!
                        if (old.status in setOf("RUNNING", "PAUSED", "AWAITING_APPROVAL") && old.activeTurnId == values[1] && old.updatedAt <= (values[2] as Long)) {
                            session.value = old.copy(status = "INTERRUPTED", updatedAt = values[3] as Long); 1
                        } else 0
                    }
                    "finishSessionTurn" -> {
                        val old = session.value!!
                        if (old.activeTurnId == values[1]) {
                            session.value = old.copy(activeTurnId = null, status = values[2] as String, currentRound = values[3] as Int, currentHop = values[4] as Int, updatedAt = values[5] as Long)
                            1
                        } else 0
                    }
                    "incrementTokenTotalsForTurn" -> {
                        val old = session.value!!
                        if (old.activeTurnId == values[1]) {
                            session.value = old.copy(totalInputTokens = old.totalInputTokens + values[2] as Int, totalOutputTokens = old.totalOutputTokens + values[3] as Int)
                            1
                        } else 0
                    }
                    "toString" -> "RuntimeDao"
                    "hashCode" -> System.identityHashCode(this)
                    else -> Unit
                }
            }
        } as AgentTeamDao
    }
}
