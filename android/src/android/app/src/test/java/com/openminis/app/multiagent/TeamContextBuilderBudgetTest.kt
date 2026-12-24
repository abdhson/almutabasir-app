package com.openminis.app.multiagent

import com.openminis.app.multiagent.db.BlackboardEntryEntity
import com.openminis.app.multiagent.db.TeamMessageEntity
import com.openminis.app.multiagent.orchestration.TeamContextBuilder
import com.openminis.app.multiagent.orchestration.estimateTeamTokens
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TeamContextBuilderBudgetTest {
    @Test fun `large history is trimmed while task result decision and direct output remain prioritized`() {
        val history = (1..20).map { message("old-$it", "oldHistoryMarker $it " + "irrelevant words ".repeat(500), "old-turn", "USER") }
        val board = listOf(
            entry("result", "ARTIFACT", "ordersync", "```kotlin\nfun resolveConflict(local: Order, remote: Order): Order = local\n```"),
            entry("decision", "DECISION", "policy", "preserve local edits until server confirms"),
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

    private fun entry(key: String, category: String, value: String, data: String) = BlackboardEntryEntity(
        id = key, sessionId = "session", key = key, category = category, valueJson = data,
        authorBotId = "coder", version = 1, updatedAt = key.hashCode().toLong(),
    )

    private fun message(id: String, content: String, turnId: String, sender: String) = TeamMessageEntity(
        id = id, sessionId = "session", turnId = turnId, senderType = sender,
        senderBotId = if (sender == "AGENT") "coder" else null, targetBotIdsJson = "[]",
        messageKind = "DRAFT", content = content, structuredPayloadJson = null,
        isInternalDeliberation = false, roundIndex = 1, hopIndex = 1, modelUsed = null,
        inputTokens = 0, outputTokens = 0, latencyMs = null, replyToMessageId = null,
        status = "SENT", createdAt = id.hashCode().toLong(),
    )
}
