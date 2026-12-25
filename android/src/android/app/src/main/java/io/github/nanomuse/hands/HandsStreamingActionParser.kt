package io.github.nanomuse.hands

import org.json.JSONObject

/** Incremental parser for the existing {"actions":[...]} voice envelope. */
internal class HandsStreamingActionParser {
    private val raw = StringBuilder()
    private var scanPosition = 0
    private var emittedCount = 0
    private var arrayStart = -1
    private var safetyStop = false
    var finishedWithoutAction: Boolean = false
        private set
    var arrayComplete: Boolean = false
        private set
    var firstActionReady: Boolean = false
        private set
    var thought: String = ""
        private set

    fun feed(chunk: String): List<HandsAction> {
        if (chunk.isEmpty() || safetyStop || arrayComplete) return emptyList()
        raw.append(chunk)
        val text = withoutThinking(raw.toString()) ?: return emptyList()
        if (thought.isBlank()) thought = thoughtBeforeActions(text)
        if (arrayStart < 0) {
            arrayStart = ACTIONS_PATTERN.find(text)?.range?.last?.plus(1) ?: return emptyList()
            scanPosition = arrayStart
        }
        val actions = mutableListOf<HandsAction>()
        var i = scanPosition
        while (i < text.length) {
            while (i < text.length && (text[i].isWhitespace() || text[i] == ',')) i++
            if (i >= text.length) break
            if (text[i] == ']') {
                arrayComplete = true
                scanPosition = i + 1
                break
            }
            if (text[i] != '{') break
            val end = balancedObjectEnd(text, i) ?: break
            val action = runCatching { HandsAction.fromJson(JSONObject(text.substring(i, end + 1))) }.getOrNull()
            if (action != null) {
                actions += action
                emittedCount++
                firstActionReady = true
                if (action is HandsAction.TakeOver || action is HandsAction.AskUser || action is HandsAction.Status) {
                    safetyStop = true
                }
            }
            i = end + 1
            scanPosition = i
            if (safetyStop) break
        }
        return actions
    }

    fun finish(): List<HandsAction> {
        finishedWithoutAction = emittedCount == 0
        return emptyList()
    }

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
            when (c) {
                '"' -> quoted = true
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) return i }
            }
        }
        return null
    }

    fun reset() {
        raw.clear()
        scanPosition = 0
        emittedCount = 0
        arrayStart = -1
        safetyStop = false
        finishedWithoutAction = false
        arrayComplete = false
        firstActionReady = false
        thought = ""
    }

    private fun thoughtBeforeActions(text: String): String {
        val actionStart = ACTIONS_PATTERN.find(text)?.range?.first ?: text.length
        val prefix = text.substring(0, actionStart).substringBefore("```")
        return prefix.replace(Regex("\\s+"), " ").trim().take(120)
    }

    private fun withoutThinking(text: String): String? {
        val out = StringBuilder()
        var cursor = 0
        while (cursor < text.length) {
            val open = text.indexOf("<think>", cursor, ignoreCase = true)
            if (open < 0) {
                out.append(text.substring(cursor))
                break
            }
            out.append(text.substring(cursor, open))
            val close = text.indexOf("</think>", open + 7, ignoreCase = true)
            if (close < 0) break
            cursor = close + 8
        }
        return out.toString()
    }

    companion object {
        private val ACTIONS_PATTERN = Regex("\\\"actions\\\"\\s*:\\s*\\[")
    }
}
