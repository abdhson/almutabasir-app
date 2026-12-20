package io.github.nanomuse.hands

import org.json.JSONObject

/** Incremental parser for the existing {"actions":[...]} voice envelope. */
internal class HandsStreamingActionParser {
    private val buffer = StringBuilder()
    private var emitted = false
    var finishedWithoutAction: Boolean = false
        private set

    fun feed(chunk: String): HandsAction? {
        if (emitted || chunk.isEmpty()) return null
        buffer.append(chunk)
        val text = buffer.toString()
        val arrayStart = Regex("\\\"actions\\\"\\s*:\\s*\\[").find(text)?.range?.last?.plus(1)
            ?: return null
        var i = arrayStart
        while (i < text.length && text[i].isWhitespace()) i++
        if (i >= text.length || text[i] != '{') return null
        val end = balancedObjectEnd(text, i) ?: return null
        val obj = runCatching { JSONObject(text.substring(i, end + 1)) }.getOrNull() ?: return null
        val action = runCatching { HandsAction.fromJson(obj) }.getOrNull() ?: return null
        emitted = true
        return action
    }

    fun finish(): HandsAction? { finishedWithoutAction = !emitted; return null }

    internal fun balancedObjectEnd(text: String, start: Int): Int? {
        var depth = 0
        var quoted = false
        var escaped = false
        for (i in start until text.length) {
            val c = text[i]
            if (quoted) {
                when { escaped -> escaped = false; c == '\\' -> escaped = true; c == '"' -> quoted = false }
                continue
            }
            when (c) { '"' -> quoted = true; '{' -> depth++; '}' -> { depth--; if (depth == 0) return i } }
        }
        return null
    }

    fun reset() { buffer.clear(); emitted = false; finishedWithoutAction = false }
}
