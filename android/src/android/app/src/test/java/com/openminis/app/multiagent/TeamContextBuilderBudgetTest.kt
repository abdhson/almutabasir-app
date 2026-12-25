package com.openminis.app.multiagent

import com.openminis.app.multiagent.db.BlackboardEntryEntity
import com.openminis.app.multiagent.db.TeamMessageEntity
import com.openminis.app.multiagent.orchestration.TeamContextBuilder
import com.openminis.app.multiagent.orchestration.TeamContextBudgetExceededException
import com.openminis.app.multiagent.orchestration.estimateTeamTokens
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TeamContextBuilderBudgetTest {
    @Test fun `large history is trimmed while task result decision and direct output remain prioritized`() {
        val history = (1..20).map { message("old-$it", "oldHistoryMarker $it " + "irrelevant words ".repeat(500), "old-turn", "USER") }
        val board = listOf(
            entry("result", "ARTIFACT", "ordersync", "```kotlin\nfun resolveConflict(local: Order, remote: Order): Order = local\n```"),
            entry("policy", "DECISION", "policy", "preserve local edits until server confirms"),
        )
        val prompt = TeamContextBuilder().build(
            botSystemPrompt = "You are the reviewer.", outputContract = "Return one answer.", blackboard = board,
            relevantMessages = history, allowedToolIds = emptySet(), currentRequest = "Review order sync conflicts",
            latestDirectOutput = "coder-output: local wins on version mismatch", currentTurnId = "new-turn",
            expectedOutputTokens = 100, budgetTokens = 700,
        )
        assertTrue(prompt.contains("resolveConflict"))
        assertTrue(prompt.contains("local wins on version mismatch"))
        assertTrue(prompt.contains("DECISION/policy"))
        assertFalse(prompt.contains("oldHistoryMarker"))
        assertTrue(estimateTeamTokens(prompt) + estimateTeamTokens("Review order sync conflicts") + 100 <= 700)
    }

    @Test fun `Arabic and code estimate more conservatively than comparable English prose`() {
        val english = "The system should preserve every existing order and avoid losing updates during a network retry."
        val arabic = "يجب على النظام حفظ كل طلب موجود وتجنب فقدان التحديثات عند إعادة المحاولة بسبب الشبكة."
        val code = "```kotlin\nfun syncOrder(id: String) { db.transaction { queue.update(id) } }\n```"
        assertTrue(estimateTeamTokens(arabic) > estimateTeamTokens(english))
        assertTrue(estimateTeamTokens(code) > estimateTeamTokens("sync order database transaction queue update"))
    }

    @Test fun `memory summary is optional and invalid oversized summary is ignored`() {
        val base = TeamContextBuilder().build("role", "contract", emptyList(), emptyList(), emptySet(), currentRequest = "hello", expectedOutputTokens = 10)
        assertFalse(base.contains("AGENT MEMORY SUMMARY"))
        val withSummary = TeamContextBuilder().build("role", "contract", emptyList(), emptyList(), emptySet(), memorySummary = "قرار سابق: لا نحذف تعديلات المستخدم", currentRequest = "hello", expectedOutputTokens = 10)
        assertTrue(withSummary.contains("قرار سابق"))
        val oversized = TeamContextBuilder().build("role", "contract", emptyList(), emptyList(), emptySet(), memorySummary = "ذاكرة ".repeat(30_000), currentRequest = "hello", expectedOutputTokens = 10)
        assertFalse(oversized.contains("AGENT MEMORY SUMMARY"))
    }

    @Test fun `current turn agent outputs outrank unrelated older history`() {
        val current = message("current", "نتيجة الاختبار السابق: version = 14", "turn-2", "AGENT")
        val old = message("old", "سياق قديم unrelatedHistoryMarker ".repeat(100), "turn-1", "AGENT")
        val prompt = TeamContextBuilder().build(
            "role", "contract", emptyList(), listOf(old, current), emptySet(),
            currentRequest = "راجع version", currentTurnId = "turn-2", expectedOutputTokens = 20, budgetTokens = 500,
        )
        assertTrue(prompt.contains("version = 14"))
        assertFalse(prompt.contains("unrelatedHistoryMarker"))
    }

    @Test fun `six hundred mixed old messages are bounded and preserve the current direct output`() {
        val history = (1..600).map { index ->
            message("history-$index", "قديم-$index 😀 user@mail.com ```json {\"long\":\"${"x".repeat(100)}\"}```", "old-$index", if (index % 2 == 0) "USER" else "AGENT")
        }
        val direct = "النتيجة الحالية @coder: version 17 remains; emoji 😀🛰️"
        val prompt = TeamContextBuilder().build(
            "system", "contract", emptyList(), history, emptySet(), currentRequest = "راجِع version 17",
            latestDirectOutput = direct, currentTurnId = "new-turn", expectedOutputTokens = 300, budgetTokens = 1_200,
        )
        assertTrue(prompt.contains(direct))
        assertTrue(estimateTeamTokens(prompt) + estimateTeamTokens("راجِع version 17") + 300 <= 1_200)
        assertFalse(prompt.contains("old-1 "))
    }

    @Test fun `large blackboard entries are selectively omitted instead of overflowing the estimate`() {
        val board = (1..80).map { index -> entry("entry-$index", if (index == 1) "ARTIFACT" else "NOTE", "key-$index", "payload-$index ${"opaque ".repeat(1_000)}") }
        val prompt = TeamContextBuilder().build(
            "role", "contract", board, emptyList(), emptySet(), currentRequest = "review payload",
            expectedOutputTokens = 100, budgetTokens = 900,
        )
        assertTrue(estimateTeamTokens(prompt) + estimateTeamTokens("review payload") + 100 <= 900)
        assertTrue(prompt.contains("BLACKBOARD ARTIFACT/entry-1"))
        assertFalse(prompt.contains("payload-80"))
    }

    @Test fun `very oversized memory summary is ignored without allocation growth or failure`() {
        val huge = "ذاكرة😀 ".repeat(150_000)
        val prompt = TeamContextBuilder().build("role", "contract", emptyList(), emptyList(), emptySet(), memorySummary = huge, currentRequest = "استمر", expectedOutputTokens = 20)
        assertFalse(prompt.contains("AGENT MEMORY SUMMARY"))
        assertTrue(prompt.contains("contract"))
    }

    @Test fun `impossible mandatory system and request budget fails explicitly`() {
        val result = runCatching {
            TeamContextBuilder().build("instructions ".repeat(200), "contract", emptyList(), emptyList(), emptySet(), currentRequest = "طلب المستخدم @coder", expectedOutputTokens = 100, budgetTokens = 10)
        }
        assertTrue(result.exceptionOrNull() is TeamContextBudgetExceededException)
    }

    @Test fun `mandatory latest direct output is retained ahead of large history`() {
        val history = (1..500).map { message("m-$it", "noise-$it ${"irrelevant ".repeat(50)}", "old", "AGENT") }
        val direct = "LAST-DIRECT-OUTPUT-ABC-😀"
        val prompt = TeamContextBuilder().build("role", "contract", emptyList(), history, emptySet(), currentRequest = "طلب", latestDirectOutput = direct, expectedOutputTokens = 30, budgetTokens = 500)
        assertTrue(prompt.contains(direct))
        assertFalse(prompt.contains("noise-1 "))
    }

    @Test fun `emoji surrogate pairs and combining marks survive selected context unchanged`() {
        val value = "نص عربي مُشكَّل 😀🧪🛰️ e\u0301"
        val prompt = TeamContextBuilder().build("role", "contract", emptyList(), listOf(message("emoji", value, "turn", "AGENT")), emptySet(), currentRequest = "نص عربي", expectedOutputTokens = 20, budgetTokens = 500)
        assertTrue(prompt.contains(value))
        assertTrue(prompt.contains("😀🧪🛰️"))
    }

    @Test fun `selected context reserves requested output allowance before adding history`() {
        val history = listOf(message("recent", "recent relevant result ".repeat(100), "old", "AGENT"))
        val prompt = TeamContextBuilder().build("role", "contract", emptyList(), history, emptySet(), currentRequest = "recent result", expectedOutputTokens = 400, budgetTokens = 500)
        assertTrue(estimateTeamTokens(prompt) + estimateTeamTokens("recent result") + 400 <= 500)
    }

    @Test fun `latest direct output equal to current request is not duplicated`() {
        val direct = "same request text"
        val prompt = TeamContextBuilder().build("role", "contract", emptyList(), emptyList(), emptySet(), currentRequest = direct, latestDirectOutput = direct, expectedOutputTokens = 10)
        assertFalse(prompt.contains("LATEST DIRECT AGENT OUTPUT"))
    }

    @Test fun `control STATUS messages are excluded from model context`() {
        val prompt = TeamContextBuilder().build(
            "role", "contract", emptyList(), listOf(
                message("status", "STATUS-MARKER-DO-NOT-SEND", "turn", "SYSTEM", "STATUS"),
                message("final", "FINAL-MARKER-SEND", "turn", "AGENT"),
            ), emptySet(), currentRequest = "review", expectedOutputTokens = 10,
        )
        assertFalse(prompt.contains("STATUS-MARKER-DO-NOT-SEND"))
        assertTrue(prompt.contains("FINAL-MARKER-SEND"))
    }

    private fun entry(key: String, category: String, value: String, data: String) = BlackboardEntryEntity(
        id = key, sessionId = "session", key = key, category = category, valueJson = data,
        authorBotId = "coder", version = 1, updatedAt = key.hashCode().toLong(),
    )

    private fun message(id: String, content: String, turnId: String, sender: String, kind: String = "DRAFT") = TeamMessageEntity(
        id = id, sessionId = "session", turnId = turnId, senderType = sender,
        senderBotId = if (sender == "AGENT") "coder" else null, targetBotIdsJson = "[]",
        messageKind = kind, content = content, structuredPayloadJson = null,
        isInternalDeliberation = false, roundIndex = 1, hopIndex = 1, modelUsed = null,
        inputTokens = 0, outputTokens = 0, latencyMs = null, replyToMessageId = null,
        status = "SENT", createdAt = id.hashCode().toLong(),
    )
}
