package com.openminis.app.multiagent.orchestration

import com.openminis.app.multiagent.model.BlackboardCategory
import com.openminis.app.multiagent.model.BlackboardUpdate
import com.openminis.app.multiagent.model.MessageKind
import com.openminis.app.multiagent.model.TeamEnvelope
import org.json.JSONArray
import org.json.JSONObject

object TeamOutputParser {
    private val mentionRegex = Regex("@[A-Za-z0-9_\\-]{1,40}")

    fun parse(raw: String): TeamEnvelope {
        val text = raw.trim()
        if (text.isEmpty()) return TeamEnvelope(MessageKind.ERROR, "empty response", "لم يُرجع الوكيل محتوى.")
        val obj = runCatching { JSONObject(text) }.getOrNull()
        if (obj == null) {
            return TeamEnvelope(
                kind = if (mentionRegex.containsMatchIn(text)) MessageKind.HANDOFF else MessageKind.DRAFT,
                summary = text.take(240), message = text,
                mentions = mentionRegex.findAll(text).map { it.value }.distinct().toList(),
            )
        }
        val kind = runCatching { MessageKind.valueOf(obj.optString("kind", "DRAFT")) }.getOrDefault(MessageKind.DRAFT)
        val updates = obj.optJSONArray("blackboard_updates")?.let(::parseUpdates).orEmpty()
        val mentions = obj.optJSONArray("mentions")?.strings().orEmpty()
            .ifEmpty { mentionRegex.findAll(obj.optString("message")).map { it.value }.distinct().toList() }
        return TeamEnvelope(
            kind = kind,
            summary = obj.optString("summary", obj.optString("message").take(240)),
            message = obj.optString("message", text),
            mentions = mentions,
            blackboardUpdates = updates,
            needsHumanApproval = obj.optBoolean("needs_human_approval", false),
            confidence = obj.optDouble("confidence", 0.0).coerceIn(0.0, 1.0),
            done = obj.optBoolean("done", false),
        )
    }

    private fun parseUpdates(array: JSONArray): List<BlackboardUpdate> = buildList {
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val category = runCatching { BlackboardCategory.valueOf(item.optString("category")) }.getOrNull() ?: continue
            val key = item.optString("key").trim()
            if (key.isNotEmpty()) add(BlackboardUpdate(category, key, item.optString("value")))
        }
    }

    private fun JSONArray.strings(): List<String> = buildList {
        for (i in 0 until length()) optString(i).takeIf { it.isNotBlank() }?.let(::add)
    }
}
