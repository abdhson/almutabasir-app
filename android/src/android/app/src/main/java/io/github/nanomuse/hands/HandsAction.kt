package io.github.nanomuse.hands

import org.json.JSONArray
import org.json.JSONObject

/**
 * What the screen model can do on the phone, in the shape of the `mobile_use` action space of
 * MemGUI-Bench (MIT) and Open-AutoGLM: coordinates on a 0–999 grid over the screenshot, so the
 * same reply works on any screen size, and a `target` on every tap for the approval card.
 */
sealed class HandsAction {
    /** A point on the 0–999 grid of the screenshot. */
    data class Point(val gx: Int, val gy: Int) {
        fun toPixels(screenW: Int, screenH: Int): Pair<Int, Int> =
            Math.round(gx * screenW / GRID.toDouble()).toInt().coerceIn(0, screenW - 1) to
                Math.round(gy * screenH / GRID.toDouble()).toInt().coerceIn(0, screenH - 1)
    }

    data class Click(val at: Point, val target: String) : HandsAction()
    data class DoubleTap(val at: Point, val target: String) : HandsAction()
    data class LongPress(val at: Point, val target: String) : HandsAction()
    data class Swipe(val from: Point, val to: Point) : HandsAction()
    /** Scroll the content in [direction]: `down` reveals what is below. */
    data class Scroll(val direction: String, val distance: String = "normal") : HandsAction()
    data class InputText(val text: String, val field: String) : HandsAction()
    object KeyboardEnter : HandsAction()
    data class OpenApp(val appName: String) : HandsAction()
    /** Opens a named Android settings surface. [packageName] is used only for app_info. */
    data class OpenSettings(val target: String, val packageName: String? = null) : HandsAction()
    /** Copies user-requested visible text without exposing the value in progress labels or logs. */
    data class CopyText(val text: String) : HandsAction()
    object Back : HandsAction()
    object Home : HandsAction()
    data class Wait(val milliseconds: Int) : HandsAction()
    /** Logins, passwords, codes, captchas, protected pages: the user does it and taps Continue. */
    data class TakeOver(val reason: String) : HandsAction()
    /** The model needs something only the user knows; the task pauses and the chat asks. */
    data class AskUser(val question: String) : HandsAction()
    data class Status(val complete: Boolean, val answer: String, val evidence: String = "") : HandsAction()

    /** The label the guard reads, for taps; null for everything else. */
    val tapTarget: String?
        get() = when (this) {
            is Click -> target
            is DoubleTap -> target
            is LongPress -> target
            else -> null
        }

    /** One line for the capsule and the trace. Never include copied text or secrets. */
    fun describe(): String = when (this) {
        is Click -> if (target.isNotBlank()) "tap “${target.take(40)}”" else "tap"
        is DoubleTap -> if (target.isNotBlank()) "double-tap “${target.take(40)}”" else "double-tap"
        is LongPress -> if (target.isNotBlank()) "hold “${target.take(40)}”" else "long press"
        is Swipe -> "swipe"
        is Scroll -> "scroll $direction"
        is InputText -> if (field.isNotBlank()) "type into ${field.take(40)}" else "type"
        KeyboardEnter -> "enter"
        is OpenApp -> "open ${appName.take(40)}"
        is OpenSettings -> "open settings: $target"
        is CopyText -> "copy text"
        Back -> "back"
        Home -> "home"
        is Wait -> "wait ${milliseconds}ms"
        is TakeOver -> "your turn"
        is AskUser -> "question for you"
        is Status -> if (complete) "done" else "cannot finish"
    }

    companion object {
        const val GRID = 1000

        /** `Thought:` and `Action:` pulled out of a reply. */
        data class Parsed(
            val thought: String,
            val action: HandsAction,
            val raw: String,
            val actions: List<HandsAction> = listOf(action),
            val needVision: Boolean = false,
        )

        class FormatError(message: String) : Exception(message)

        private const val MAX_VOICE_ACTIONS = 4
        private val validSettingsTargets = setOf(
            "main", "developer_options", "about_phone", "app_info", "wifi", "bluetooth",
            "accessibility", "display", "apps",
        )
        private val packageNamePattern = Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+")

        /** Accept prose/fences around a complete JSON object, but validate every action before dispatch. */
        fun parseVoiceBatch(reply: String): Parsed {
            val json = extractJson(reply) ?: throw FormatError("invalid or incomplete voice JSON")
            val array = json.optJSONArray("actions") ?: JSONArray().apply {
                if (hasActionType(json)) put(json)
            }
            if (array.length() !in 1..MAX_VOICE_ACTIONS) {
                throw FormatError("voice actions must contain 1–$MAX_VOICE_ACTIONS items")
            }
            val actions = (0 until array.length()).map { index ->
                val item = array.optJSONObject(index) ?: throw FormatError("every voice action must be an object")
                fromJson(item)
            }
            if (actions.size > 1 && actions.any { it is TakeOver || it is AskUser || it is Status }) {
                throw FormatError("handoff, question, and completion actions must be sent alone")
            }
            return Parsed("", actions.first(), reply.trim(), actions, needVision = json.optBoolean("need_vision", false))
        }

        /** Streaming ends only when the first outer object is balanced outside JSON strings. */
        fun hasCompleteVoiceJson(reply: String): Boolean = extractJsonText(reply) != null

        private fun hasActionType(json: JSONObject): Boolean =
            json.optJSONObject("action") != null ||
                listOf("action_type", "action", "type", "tool").any { key -> json.opt(key) is String }

        private val aliases = mapOf(
            "click" to "click", "tap" to "click", "press" to "click", "touch" to "click",
            "long_press" to "long_press", "long_tap" to "long_press", "hold" to "long_press", "longpress" to "long_press",
            "double_tap" to "double_tap", "double_click" to "double_tap", "doubletap" to "double_tap",
            "swipe" to "swipe", "drag" to "swipe", "fling" to "swipe",
            "scroll" to "scroll",
            "input_text" to "input_text", "type" to "input_text", "enter_text" to "input_text", "write" to "input_text", "type_text" to "input_text",
            "keyboard_enter" to "keyboard_enter", "enter" to "keyboard_enter", "press_enter" to "keyboard_enter",
            "open_app" to "open_app", "launch" to "open_app", "launch_app" to "open_app", "open" to "open_app",
            "open_settings" to "open_settings", "settings" to "open_settings",
            "copy_text" to "copy_text", "copy" to "copy_text",
            "navigate_back" to "navigate_back", "back" to "navigate_back",
            "navigate_home" to "navigate_home", "home" to "navigate_home",
            "wait" to "wait",
            "take_over" to "take_over", "takeover" to "take_over", "handoff" to "take_over", "hand_over" to "take_over",
            "ask_user" to "ask_user", "ask" to "ask_user",
            "status" to "status", "answer" to "status", "finish" to "status", "done" to "status", "complete" to "status", "terminate" to "status",
        )

        /**
         * Reads a reply of the form `Thought: … Action: {json}`. Tolerant of a missing
         * `Thought:` label, of a fenced code block around the JSON and of text after it.
         */
        fun parse(reply: String): Parsed {
            val text = reply.trim()
            val idx = text.lastIndexOf("Action:")
            if (idx < 0) throw FormatError("no `Action:` line")
            var thought = text.substring(0, idx).replace(Regex("<think>[\\s\\S]*?</think>"), "").trim()
            if (thought.startsWith("Thought:")) thought = thought.removePrefix("Thought:").trim()
            val json = extractJson(text.substring(idx + "Action:".length))
                ?: throw FormatError("the action is not a JSON object")
            return Parsed(thought, fromJson(json), text)
        }

        /** Extracts the first syntactically valid balanced object outside Markdown/prose. */
        internal fun extractJson(tail: String): JSONObject? = extractJsonText(tail)
            ?.let { runCatching { JSONObject(it) }.getOrNull() }

        private fun extractJsonText(reply: String): String? {
            val start = reply.indexOf('{')
            if (start < 0) return null
            var depth = 0
            var inString = false
            var escaped = false
            for (i in start until reply.length) {
                val c = reply[i]
                if (inString) {
                    when {
                        escaped -> escaped = false
                        c == '\\' -> escaped = true
                        c == '"' -> inString = false
                    }
                    continue
                }
                when (c) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return reply.substring(start, i + 1)
                    }
                }
            }
            return null
        }

        fun fromJson(o: JSONObject): HandsAction {
            val nestedArguments = o.optJSONObject("arguments")
            val actionObject = o.optJSONObject("action")
            val source = when {
                actionObject != null -> actionObject
                nestedArguments != null -> JSONObject(nestedArguments.toString()).apply {
                    if (!has("action_type")) {
                        val toolName = o.optString("name").ifBlank {
                            o.optString("tool").takeIf { it != "[object Object]" }.orEmpty()
                        }
                        val type = o.optString("action_type").ifBlank { o.optString("type") }.ifBlank { toolName }
                        if (type.isNotBlank()) put("action_type", type)
                    }
                }
                else -> o
            }
            val rawType = sequenceOf("action_type", "action", "type", "tool")
                .map { key -> source.optString(key).trim() }
                .firstOrNull { it.isNotEmpty() }
                ?.lowercase()?.replace(' ', '_').orEmpty()
            val type = aliases[rawType] ?: throw FormatError("unknown action_type “$rawType”")
            fun point(key: String): Point {
                val arr: JSONArray = source.optJSONArray(key)
                    ?: source.optJSONArray("element")?.takeIf { key == "coordinate" }
                    ?: source.optJSONArray("coordinates")?.takeIf { key == "coordinate" }
                    ?: if (key == "coordinate" && source.has("x") && source.has("y")) JSONArray().put(source.optDouble("x")).put(source.optDouble("y")) else null
                    ?: throw FormatError("missing $key")
                if (arr.length() != 2) throw FormatError("$key must be [x, y]")
                return Point(clampGrid(arr.optDouble(0)), clampGrid(arr.optDouble(1)))
            }
            val target = source.optString("target").ifBlank { source.optString("element_description") }.ifBlank { source.optString("label") }.trim()
            return when (type) {
                "click" -> Click(point("coordinate"), target)
                "double_tap" -> DoubleTap(point("coordinate"), target)
                "long_press" -> LongPress(point("coordinate"), target)
                "swipe" -> {
                    val from = if (source.has("start_coordinate")) point("start_coordinate") else point("coordinate")
                    val to = if (source.has("end_coordinate")) point("end_coordinate") else {
                        // `swipe` with a direction and no end point: half a screen in that direction.
                        val dir = source.optString("direction", "up").lowercase()
                        Point(
                            (from.gx + when (dir) { "left" -> -400; "right" -> 400; else -> 0 }).coerceIn(0, GRID - 1),
                            (from.gy + when (dir) { "up" -> -400; "down" -> 400; else -> 0 }).coerceIn(0, GRID - 1),
                        )
                    }
                    Swipe(from, to)
                }
                "scroll" -> {
                    val dir = source.optString("direction", "down").lowercase()
                    if (dir !in setOf("up", "down", "left", "right")) throw FormatError("scroll direction must be up|down|left|right")
                    val distance = source.optString("distance", "normal").lowercase()
                    if (distance !in setOf("normal", "large")) throw FormatError("scroll distance must be normal|large")
                    Scroll(dir, distance)
                }
                "input_text" -> InputText(source.optString("text"), source.optString("field").ifBlank { target })
                "keyboard_enter" -> KeyboardEnter
                "open_app" -> OpenApp(source.optString("app_name").ifBlank { source.optString("app") }.ifBlank { source.optString("name") }.trim())
                "open_settings" -> {
                    val settingsTarget = source.optString("target").ifBlank { source.optString("settings_target") }
                        .trim().lowercase().replace(' ', '_')
                    if (settingsTarget !in validSettingsTargets) throw FormatError("unknown settings target “$settingsTarget”")
                    val packageName = source.optString("package_name").ifBlank { source.optString("package") }
                        .takeIf { it.isNotBlank() }
                    if (settingsTarget == "app_info" && (packageName == null || !packageNamePattern.matches(packageName))) {
                        throw FormatError("app_info requires a valid package_name")
                    }
                    OpenSettings(settingsTarget, packageName)
                }
                "copy_text" -> source.optString("text").takeIf { it.isNotBlank() }?.let(::CopyText)
                    ?: throw FormatError("copy_text requires non-empty text")
                "navigate_back" -> Back
                "navigate_home" -> Home
                "wait" -> Wait((source.optDouble("seconds", 0.6) * 1_000.0).toInt().coerceIn(0, 600))
                "take_over" -> TakeOver(source.optString("reason").ifBlank { source.optString("message") })
                "ask_user" -> AskUser(source.optString("question").ifBlank { source.optString("text") })
                "status" -> {
                    val status = source.optString("goal_status").ifBlank { source.optString("status") }.lowercase()
                    val answer = source.optString("answer").ifBlank { source.optString("text") }.ifBlank { source.optString("message") }
                    val evidence = source.optString("evidence").trim()
                    val complete = status in setOf("complete", "completed", "success", "done", "finished") ||
                        (status.isBlank() && rawType in setOf("answer", "finish", "done", "complete"))
                    Status(complete, answer, evidence)
                }
                else -> throw FormatError("unknown action_type “$rawType”")
            }
        }

        private fun clampGrid(v: Double): Int {
            if (v.isNaN()) throw FormatError("coordinate is not a number")
            // A model that answers in pixels of a ~1000-wide image lands in range anyway; one that
            // answers 0–1 fractions is scaled up.
            val n = if (v > 0 && v <= 1.0) v * GRID else v
            return n.toInt().coerceIn(0, GRID - 1)
        }
    }
}
