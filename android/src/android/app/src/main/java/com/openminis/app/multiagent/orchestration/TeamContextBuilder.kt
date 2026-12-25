package com.openminis.app.multiagent.orchestration

import com.openminis.app.multiagent.db.BlackboardEntryEntity
import com.openminis.app.multiagent.db.TeamMessageEntity
import kotlin.math.ceil

data class TeamAgentIdentity(
    val name: String,
    val handle: String,
    val role: String,
    val colleagues: List<String> = emptyList(),
)

class TeamContextBuilder {
    fun build(
        botSystemPrompt: String,
        outputContract: String,
        blackboard: List<BlackboardEntryEntity>,
        relevantMessages: List<TeamMessageEntity>,
        allowedToolIds: Set<String>,
        memorySummary: String? = null,
        identity: TeamAgentIdentity? = null,
        currentRequest: String = "",
        latestDirectOutput: String? = null,
        currentTurnId: String? = null,
        expectedOutputTokens: Int = 1_536,
        budgetTokens: Int = DEFAULT_CONTEXT_BUDGET_TOKENS,
    ): String {
        val base = buildString {
            identity?.let {
                append("""[STRICT TEAM IDENTITY]
+أنت ${it.name} (${it.handle})، ودورك الوحيد في هذا الفريق هو: ${it.role}.
+عرّف نفسك بصيغة خبرية طبيعية، وابقَ ضمن هذا الدور ولا تتقمص أدوار الزملاء.
+Never say you are a Google model, ALMUTABASIR, a generic assistant, or another teammate.
+Do not repeat a teammate's answer, expose routing metadata, or apologize repeatedly. Answer as this named agent only.
+Team colleagues: ${it.colleagues.joinToString("; ")}
+""".trimMargin("+"))
                append('\n')
            }
            append(botSystemPrompt.trim())
            append("\n\n[TEAM OUTPUT CONTRACT]\n")
            append(outputContract)
            append("\n\n[ALLOWED TOOLS]\n")
            append(if (allowedToolIds.isEmpty()) "none" else allowedToolIds.sorted().joinToString(", "))
        }

        // memoryPolicy is persisted on BotEntity but is intentionally not enforced in
        // this team context path until a scoped memory provider/policy contract is wired.
        // memorySummary remains opt-in; absent, blank, or implausibly large summaries are ignored.
        val validSummary = memorySummary?.trim()?.takeIf { it.isNotEmpty() && estimateTeamTokens(it) <= MAX_MEMORY_SUMMARY_TOKENS }
        val requiredDirectOutput = latestDirectOutput?.takeIf { it.isNotBlank() && it != currentRequest }
            ?.let { "[LATEST DIRECT AGENT OUTPUT]\n$it" }
        val taskTerms = terms(currentRequest)
        val candidates = buildList {
            blackboard.forEach { entry ->
                val value = entry.valueJson
                val boundedValue = if (value.length > MAX_BLACKBOARD_ENTRY_CHARS) {
                    value.take(MAX_BLACKBOARD_ENTRY_CHARS) + "…[entry truncated]"
                } else value
                val rendered = "[BLACKBOARD ${entry.category}/${entry.key}] $boundedValue"
                val overlap = overlapScore(taskTerms, terms("${entry.category} ${entry.key} ${entry.valueJson}"))
                val category = entry.category.uppercase()
                val priority = when {
                    category in RESULT_CATEGORIES && overlap > 0 -> 0
                    category == "DECISION" || category == "GOAL" || category == "CONSTRAINT" -> 1
                    category in RESULT_CATEGORIES -> 3
                    else -> 4
                }
                add(ContextCandidate(priority, rendered, entry.updatedAt))
            }
            validSummary?.let { add(ContextCandidate(2, "[AGENT MEMORY SUMMARY]\n$it")) }
            relevantMessages.filter { it.messageKind != "STATUS" }
                .filterNot { it.content == latestDirectOutput }.forEach { message ->
                val text = "[TEAM MESSAGE ${message.senderType}/${message.senderBotId ?: "system"}] ${message.content}"
                val currentTurnOutput = currentTurnId != null && message.turnId == currentTurnId && message.senderType == "AGENT"
                val overlap = overlapScore(taskTerms, terms(message.content))
                val priority = when {
                    currentTurnOutput && overlap > 0 -> 0
                    currentTurnOutput -> 2
                    overlap > 0 -> 3
                    else -> 5
                }
                add(ContextCandidate(priority, text, message.createdAt))
            }
        }.sortedWith(compareBy<ContextCandidate> { it.priority }.thenByDescending { it.timestamp })

        // The request is sent as the user message (not copied into system text), but its
        // estimated cost and the requested output allowance are reserved before history.
        val budget = budgetTokens.coerceAtLeast(1)
        var used = estimateTeamTokens(base) + estimateTeamTokens(currentRequest) + expectedOutputTokens.coerceAtLeast(0) +
            (requiredDirectOutput?.let(::estimateTeamTokens) ?: 0)
        if (used > budget) throw TeamContextBudgetExceededException(used, budget)
        val selected = mutableListOf<String>().apply { requiredDirectOutput?.let(::add) }
        for (candidate in candidates) {
            val cost = estimateTeamTokens(candidate.text)
            if (used + cost <= budget) {
                selected += candidate.text
                used += cost
            }
        }
        return buildString {
            append(base)
            selected.forEach { append("\n\n").append(it) }
        }
    }

    private data class ContextCandidate(val priority: Int, val text: String, val timestamp: Long = 0L)

    private fun terms(text: String): Set<String> = text.lowercase()
        .split(Regex("[^\\p{L}\\p{N}_]+"))
        .filter { it.length >= 3 }
        .toSet()

    private fun overlapScore(taskTerms: Set<String>, candidateTerms: Set<String>): Int =
        if (taskTerms.isEmpty()) 0 else taskTerms.intersect(candidateTerms).size

    companion object {
        const val DEFAULT_CONTEXT_BUDGET_TOKENS = 12_000
        private const val MAX_MEMORY_SUMMARY_TOKENS = 4_000
        private const val MAX_BLACKBOARD_ENTRY_CHARS = 1_600
        private val RESULT_CATEGORIES = setOf("ARTIFACT", "FACT", "TASK")
    }
}

class TeamContextBudgetExceededException(val estimatedTokens: Int, val budgetTokens: Int) :
    IllegalArgumentException("طلب الفريق يتجاوز ميزانية السياق المحلية ($estimatedTokens/$budgetTokens رمزاً مقدراً)")

/** Conservative local estimate; Arabic and code punctuation cost more than English prose. */
internal fun estimateTeamTokens(text: String): Int {
    if (text.isEmpty()) return 0
    var weight = 0.0
    var inCode = false
    var i = 0
    while (i < text.length) {
        if (text.startsWith("```", i)) {
            inCode = !inCode
            i += 3
            weight += 1.0
            continue
        }
        val c = text[i]
        weight += when {
            c.isWhitespace() -> 0.12
            c in '\u0600'..'\u06FF' || c in '\u0750'..'\u077F' || c in '\u08A0'..'\u08FF' -> 0.62
            c.isDigit() -> 0.38
            c.isLetter() -> if (inCode) 0.42 else 0.27
            inCode && c in "{}[]();,.=:+-*/<>!&|_#@" -> 0.85
            c.isLetterOrDigit() -> 0.4
            else -> 0.5
        }
        i += 1
    }
    return ceil(weight).toInt().coerceAtLeast(1)
}
