package com.openminis.app.multiagent.orchestration

import com.openminis.app.multiagent.db.BlackboardEntryEntity
import com.openminis.app.multiagent.db.TeamMessageEntity

class TeamContextBuilder {
    fun build(
        botSystemPrompt: String,
        outputContract: String,
        blackboard: List<BlackboardEntryEntity>,
        relevantMessages: List<TeamMessageEntity>,
        allowedToolIds: Set<String>,
        memorySummary: String? = null,
    ): String = buildString {
        append(botSystemPrompt.trim())
        append("\n\n[TEAM OUTPUT CONTRACT]\n")
        append(outputContract)
        append("\n\n[SHARED BLACKBOARD SUMMARY]\n")
        blackboard.takeLast(80).forEach { append("- ${it.category}/${it.key}: ${it.valueJson}\n") }
        if (!memorySummary.isNullOrBlank()) append("\n[AGENT MEMORY]\n").append(memorySummary.trim()).append('\n')
        append("\n[ALLOWED TOOLS]\n")
        append(if (allowedToolIds.isEmpty()) "none" else allowedToolIds.sorted().joinToString(", "))
        append("\n\n[RELEVANT TEAM MESSAGES]\n")
        relevantMessages.takeLast(40).forEach { message ->
            append("${message.senderType}/${message.senderBotId ?: "system"}: ")
            append(message.content.take(6_000)).append('\n')
        }
    }
}
