package com.openminis.app.multiagent.orchestration

import com.openminis.app.multiagent.model.BlackboardCategory
import com.openminis.app.multiagent.model.BlackboardUpdate
import com.openminis.app.multiagent.model.MessageKind
import com.openminis.app.multiagent.model.TeamEnvelope
import org.json.JSONArray
import org.json.JSONObject

object TeamOutputParser {
    private val mentionRegex = Regex("(?<![A-Za-z0-9_@])@[A-Za-z0-9_\\-]{1,40}(?![A-Za-z0-9_\\-])")
    private val agentRegex = Regex("(?<![A-Za-z0-9_/])AGENT/([A-Za-z0-9][A-Za-z0-9_\\-]{0,127})(?![A-Za-z0-9_/\\-])", RegexOption.IGNORE_CASE)
    private val recipientRegex = Regex("[A-Za-z0-9][A-Za-z0-9_\\-]{0,127}")
    private val fenceRegex = Regex("^```(?:json\\b)?[ \\t]*(?:\\r?\\n)?", RegexOption.IGNORE_CASE)
    private val wrappedJsonFenceRegex = Regex("```json\\b[ \\t]*(?:\\r?\\n)?", RegexOption.IGNORE_CASE)
    private val routingArrayRegex = Regex("(?:\\b(?:handoff|mentions)\\s*:\\s*)?\\[[^\\]\\r\\n]*(?:\\]|(?=\\r?\\n|$))", RegexOption.IGNORE_CASE)
    private val routingStartRegex = Regex("^\\[\\s*['\"](?:USER\\b|AGENT/)", RegexOption.IGNORE_CASE)
    private val routingLabelRegex = Regex("^(?:handoff|mentions)\\s*:", RegexOption.IGNORE_CASE)
    private val quotedRecipientRegex = Regex("['\"]([^'\"]+)['\"]")

    /** The only displayable part of a response; JSON-like input without a message is empty. */
    fun displayMessage(raw: String): String = sanitizeMessage(extract(raw).message)

    fun parse(raw: String): TeamEnvelope {
        if (raw.isBlank()) return TeamEnvelope(MessageKind.ERROR, "لم يُرجع الوكيل محتوى.", "لم يُرجع الوكيل محتوى.")
        val extracted = extract(raw)
        val message = sanitizeMessage(extracted.message)
        val obj = extracted.obj
        val mentions = (obj?.optJSONArray("mentions")?.strings().orEmpty().mapNotNull(::normalizeRecipient) +
            messageRecipients(extracted.message)).distinct()
        if (obj == null) {
            return TeamEnvelope(
                kind = if (mentions.isNotEmpty()) MessageKind.HANDOFF else MessageKind.DRAFT,
                summary = message.take(240), message = message, mentions = mentions,
            )
        }
        val kind = runCatching { MessageKind.valueOf(obj.optString("kind", "DRAFT")) }.getOrDefault(MessageKind.DRAFT)
        return TeamEnvelope(
            kind = kind,
            summary = (obj.opt("summary") as? String)?.let(::sanitizeMessage) ?: message.take(240),
            message = message,
            mentions = mentions,
            blackboardUpdates = obj.optJSONArray("blackboard_updates")?.let(::parseUpdates).orEmpty(),
            needsHumanApproval = obj.optBoolean("needs_human_approval", false),
            confidence = obj.optDouble("confidence", 0.0).takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 0.0,
            done = obj.optBoolean("done", false),
        )
    }

    private data class Extracted(val message: String, val obj: JSONObject? = null)

    private fun extract(raw: String): Extracted {
        val text = raw.trim()
        var payload = text
        var jsonFence = false
        // Some providers prepend prose before the protocol fence. Never show that
        // wrapper plus the raw envelope, and never inspect fences inside a JSON string.
        val wrappedFence = if (!isJsonLike(text)) wrappedJsonFenceRegex.find(text) else null
        if (wrappedFence != null) {
            payload = text.substring(wrappedFence.range.last + 1)
                .substringBefore("\n```").removeSuffix("```").trim()
            jsonFence = true
        } else fenceRegex.find(text)?.let { fence ->
            val body = text.substring(fence.range.last + 1).removeSuffix("```").trim()
            jsonFence = fence.value.removePrefix("```").trim().equals("json", ignoreCase = true)
            if (jsonFence || isJsonLike(body)) payload = body
        }
        if (!jsonFence && !isJsonLike(payload)) return Extracted(text)
        val obj = runCatching { JSONObject(payload) }.getOrNull()
        // Never stringify objects, arrays, null, or other non-message fields for display.
        if (obj != null) return Extracted(obj.opt("message") as? String ?: "", obj)
        return Extracted(recoverMessage(payload).orEmpty())
    }

    private fun isJsonLike(text: String): Boolean {
        if (text.startsWith("[")) {
            val rest = text.drop(1).trimStart()
            return rest.isEmpty() || rest.first() in "{[\"]-0123456789" ||
                Regex("^(?:true|false|null)(?:\\s|,|]|$)").containsMatchIn(rest)
        }
        if (!text.startsWith("{")) return false
        val rest = text.drop(1).trimStart()
        return rest.isEmpty() || rest.startsWith("\"") || rest.startsWith("'") || rest.startsWith("}") ||
            Regex("^(?:kind|summary|message|mentions|handoff|blackboard_updates)\\s*:").containsMatchIn(rest)
    }

    private data class JsonString(val value: String, val end: Int, val closed: Boolean)

    /** Decode a JSON string without inventing characters for a cut-off escape sequence. */
    private fun readString(text: String, start: Int): JsonString {
        val result = StringBuilder()
        var index = start + 1
        while (index < text.length) {
            val char = text[index++]
            when {
                char == '"' -> return JsonString(result.toString(), index, true)
                char == '\\' -> {
                    if (index == text.length) break
                    when (val escaped = text[index++]) {
                        '"', '\\', '/' -> result.append(escaped)
                        'b' -> result.append('\b')
                        'f' -> result.append('\u000C')
                        'n' -> result.append('\n')
                        'r' -> result.append('\r')
                        't' -> result.append('\t')
                        'u' -> {
                            if (index + 4 > text.length) break
                            val code = text.substring(index, index + 4).toIntOrNull(16) ?: break
                            result.append(code.toChar())
                            index += 4
                        }
                        else -> break
                    }
                }
                char < ' ' -> break
                else -> result.append(char)
            }
        }
        if (result.isNotEmpty() && result.last().isHighSurrogate()) result.setLength(result.length - 1)
        return JsonString(result.toString(), index, false)
    }

    /** Recover only a top-level string, never a nested/quoted lookalike or trailing metadata. */
    private fun recoverMessage(text: String): String? {
        if (!text.startsWith("{")) return null
        var index = 1
        while (index < text.length) {
            while (index < text.length && text[index].isWhitespace()) index++
            if (index >= text.length || text[index] != '"') return null
            val key = readString(text, index)
            if (!key.closed) return null
            index = key.end
            while (index < text.length && text[index].isWhitespace()) index++
            if (index >= text.length || text[index++] != ':') return null
            while (index < text.length && text[index].isWhitespace()) index++
            if (index >= text.length) return null
            if (key.value == "message") {
                return if (text[index] == '"') readString(text, index).value else null
            }
            index = skipValue(text, index)
            if (index >= text.length || text[index] != ',') return null
            index++
        }
        return null
    }

    private fun skipValue(text: String, start: Int): Int {
        var index = start
        var depth = 0
        while (index < text.length) {
            when (text[index]) {
                '"' -> {
                    val string = readString(text, index)
                    if (!string.closed) return text.length
                    index = string.end
                    continue
                }
                '{', '[' -> depth++
                '}', ']' -> if (depth == 0) return index else depth--
                ',' -> if (depth == 0) return index
            }
            index++
        }
        return index
    }

    private fun isRoutingArray(value: String): Boolean {
        if (routingLabelRegex.containsMatchIn(value)) return true
        if (routingStartRegex.containsMatchIn(value)) return true
        // A stream can stop partway through the reserved USER or AGENT/ marker.
        val prefix = value.removePrefix("[").trimStart().removePrefix("'").removePrefix("\"")
        return !value.endsWith("]") && prefix.isNotEmpty() &&
            ("USER".startsWith(prefix, ignoreCase = true) || "AGENT/".startsWith(prefix, ignoreCase = true))
    }

    private fun sanitizeMessage(message: String): String {
        val withoutArrays = removeMetadata(message, routingArrayRegex) { isRoutingArray(it.value) }
        val outsideCode = maskCodeSpans(withoutArrays)
        return removeMetadata(withoutArrays, agentRegex) { match ->
            outsideCode.substring(match.range).isNotBlank()
        }.trim()
    }

    /** Join only the removal boundary; do not reformat unrelated prose or code indentation. */
    private fun removeMetadata(text: String, regex: Regex, shouldRemove: (MatchResult) -> Boolean): String = buildString {
        var cursor = 0
        for (match in regex.findAll(text)) {
            if (!shouldRemove(match)) continue
            append(text, cursor, match.range.first)
            while (isNotEmpty() && (last() == ' ' || last() == '\t')) setLength(length - 1)
            cursor = match.range.last + 1
            while (cursor < text.length && (text[cursor] == ' ' || text[cursor] == '\t')) cursor++
            if (isNotEmpty() && last() != '\n' && last() != '\r' && cursor < text.length &&
                text[cursor] != '\n' && text[cursor] != '\r') append(' ')
        }
        append(text, cursor, text.length)
    }

    private fun normalizeRecipient(raw: String): String? {
        val value = raw.trim()
        if (value.equals("USER", ignoreCase = true)) return null
        val id = if (value.startsWith("AGENT/", ignoreCase = true)) value.substring(6) else value.removePrefix("@")
        return id.takeIf { recipientRegex.matches(it) }?.let { "@$it" }
    }

    private fun messageRecipients(message: String): List<String> = buildList {
        val prose = routingArrayRegex.replace(maskCodeSpans(message)) { match ->
            if (!isRoutingArray(match.value)) return@replace match.value
            quotedRecipientRegex.findAll(match.value).mapNotNull { normalizeRecipient(it.groupValues[1]) }.forEach(::add)
            ""
        }
        mentionRegex.findAll(prose).map { it.value }.forEach(::add)
        agentRegex.findAll(prose).mapNotNull { normalizeRecipient(it.value) }.forEach(::add)
    }

    /** Hide code spans only from routing analysis; the response text itself remains unchanged. */
    private fun maskCodeSpans(text: String): String = buildString(text.length) {
        var index = 0
        while (index < text.length) {
            if (text[index] != '`') {
                append(text[index++])
                continue
            }
            var runLength = 1
            while (index + runLength < text.length && text[index + runLength] == '`') runLength++
            val delimiter = "`".repeat(runLength)
            var close = text.indexOf(delimiter, index + runLength)
            while (close >= 0 && ((close > 0 && text[close - 1] == '`') ||
                    (close + runLength < text.length && text[close + runLength] == '`'))) {
                close = text.indexOf(delimiter, close + runLength)
            }
            val end = if (close < 0) text.length else close + runLength
            for (position in index until end) {
                val char = text[position]
                append(if (char == '\n' || char == '\r') char else ' ')
            }
            index = end
        }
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
        for (i in 0 until length()) (opt(i) as? String)?.takeIf { it.isNotBlank() }?.let(::add)
    }
}
