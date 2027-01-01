package com.openminis.app.live

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean

/** Pure protocol helpers kept independent from Android so they can be unit-tested. */
object LiveProtocol {
    const val MODEL = "gemini-live-1"
    const val THINKING_AUTO = "AUTO"
    const val INACTIVITY_TIMEOUT_MS = 120_000L

    fun isRoboticsTextModel(model: String): Boolean = model.removePrefix("models/")
        .equals("gemini-robotics-er-2-streaming-preview", ignoreCase = true)

    fun responseModality(model: String): String = "AUDIO"

    fun setup(model: String = MODEL, audio: Boolean = false, thinkingLevel: String = THINKING_AUTO): JSONObject =
        buildSetup(model, audio, thinkingLevel, includeOptionalFields = true)

    /** One retry used only after a server rejects the complete setup with 1007. */
    fun minimalSetup(model: String): JSONObject = buildSetup(
        model = model,
        audio = false,
        thinkingLevel = THINKING_AUTO,
        includeOptionalFields = false,
    )

    private fun buildSetup(model: String, audio: Boolean, thinkingLevel: String, includeOptionalFields: Boolean): JSONObject {
        val normalizedModel = model.removePrefix("models/").ifBlank { MODEL }
        val robotics = isRoboticsTextModel(normalizedModel)
        val modality = responseModality(normalizedModel)
        val level = thinkingLevel.uppercase().takeIf { it in setOf("MINIMAL", "LOW", "MEDIUM", "HIGH") }
        return JSONObject().put("setup", JSONObject().apply {
            put("model", "models/$normalizedModel")
            put("generationConfig", JSONObject().apply {
                put("responseModalities", JSONArray().put(modality))
                if (includeOptionalFields && !robotics && level != null) {
                    put("thinkingConfig", JSONObject().put("thinkingLevel", level))
                }
                if (includeOptionalFields && !robotics) {
                    // NOTE: no languageCodes here — Gemini Live rejects speechConfig.languageCodes
                    // with close code 1007. Arabic is enforced via systemInstruction instead.
                    put("speechConfig", JSONObject()
                        .put("voiceConfig", JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", "Puck"))))
                }
            })
            if (includeOptionalFields && !robotics) {
                put("realtimeInputConfig", JSONObject()
                    .put("automaticActivityDetection", JSONObject()
                        .put("disabled", false)
                        .put("startOfSpeechSensitivity", "START_SENSITIVITY_HIGH")
                        .put("endOfSpeechSensitivity", "END_SENSITIVITY_LOW")
                        .put("prefixPaddingMs", 300)
                        .put("silenceDurationMs", 900)))
            }
            if (includeOptionalFields) {
                val higherThinking = level != null && level != "MINIMAL"
                val behavior = if (normalizedModel.startsWith("gemini-4-live", ignoreCase = true) || higherThinking) "NON_BLOCKING" else "BLOCKING"
                put("tools", JSONArray().put(JSONObject().put("functionDeclarations", toolDeclarations(behavior))))
                put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", SYSTEM_INSTRUCTION))))
                if (!robotics) put("inputAudioTranscription", JSONObject())
                put("outputAudioTranscription", JSONObject())
            }
        })
    }

    private fun toolDeclarations(behavior: String): JSONArray = JSONArray().apply {
        val declarations = listOf(
            declaration("tap", "Tap at normalized display coordinates x and y from 0 to 1000 (not JPEG pixels), or target a visible element by text/contentDescription. Include expectedPackage when known.", JSONObject().put("type", "OBJECT").put("properties", JSONObject()
                .put("x", integerSchema()).put("y", integerSchema()).put("point", pointSchema()).put("expectedPackage", stringSchema())
                .put("text", stringSchema()).put("contentDescription", stringSchema()))),
            declaration("click_node", "Click a numbered interactive uiTree node. Pass its id and snapshotId; expectedLabel rejects stale or adjacent rows safely.", JSONObject().put("type", "OBJECT").put("properties", JSONObject()
                .put("id", stringSchema()).put("snapshotId", stringSchema()).put("expectedPackage", stringSchema()).put("expectedLabel", stringSchema()))
                .put("required", JSONArray().put("id"))),
            declaration("set_text", "Set text on a numbered non-password editable uiTree node. submit may send IME_ENTER. Never use for password fields.", JSONObject().put("type", "OBJECT").put("properties", JSONObject()
                .put("id", stringSchema()).put("text", stringSchema()).put("submit", booleanSchema()).put("snapshotId", stringSchema()).put("expectedPackage", stringSchema()))
                .put("required", JSONArray().put("id").put("text"))),
            declaration("scroll", "Scroll a numbered scrollable uiTree node in direction up, down, left, or right; id is optional when one scrollable node is obvious.", JSONObject().put("type", "OBJECT").put("properties", JSONObject()
                .put("direction", stringSchema()).put("id", stringSchema()).put("snapshotId", stringSchema()).put("expectedPackage", stringSchema()))
                .put("required", JSONArray().put("direction"))),
            declaration("swipe", "Swipe between normalized full-display points (each x/y is 0..1000, not JPEG pixels).", JSONObject().put("type", "OBJECT").put("properties", JSONObject()
                .put("from", pointSchema()).put("to", pointSchema()).put("durationMs", integerSchema()))),
            declaration("type_text", "Type text into the currently focused editable field.", JSONObject().put("type", "OBJECT").put("properties", JSONObject()
                .put("text", stringSchema())).put("required", JSONArray().put("text"))),
            declaration("back", "Navigate back in the current application.", emptySchema()),
            declaration("home", "Return to the Android home screen.", emptySchema()),
            declaration("open_app", "Open an installed Android application by its local display name or common Arabic/English name.", JSONObject().put("type", "OBJECT").put("properties", JSONObject()
                .put("name", stringSchema()).put("packageName", stringSchema()).put("app", stringSchema()))),
            declaration("run_commands", "Run 1 to 8 local UI steps sequentially in one batch. Stop at the first failure. Prefer click_text for a named person or visible label; verify activeHeader and uiTree before claiming success.", JSONObject().put("type", "OBJECT").put("properties", JSONObject()
                .put("steps", batchStepsSchema())).put("required", JSONArray().put("steps"))),
            declaration("read_screen", "Read visible accessibility elements and identify useful text/contentDescription targets.", emptySchema()),
            declaration("screenshot", "Request a fresh user-consented screen frame.", emptySchema()),
        )
        declarations.forEach { it.put("behavior", behavior); put(it) }
    }

    private fun declaration(name: String, description: String, parameters: JSONObject) = JSONObject()
        .put("name", name).put("description", description).put("parameters", parameters)

    private fun objectParam(name: String) = JSONObject().put("type", "OBJECT").put("properties", JSONObject()
        .put(name, pointSchema())).put("required", JSONArray().put(name))

    private fun pointSchema() = JSONObject().put("type", "OBJECT").put("properties", JSONObject()
        .put("x", integerSchema()).put("y", integerSchema())).put("required", JSONArray().put("x").put("y"))

    private fun emptySchema() = JSONObject().put("type", "OBJECT").put("properties", JSONObject())
    private fun batchStepsSchema() = JSONObject().put("type", "ARRAY").put("minItems", 1).put("maxItems", 8)
        .put("items", JSONObject().put("type", "OBJECT").put("properties", JSONObject()
            .put("cmd", stringSchema()).put("command", stringSchema()).put("action", stringSchema())
            .put("name", stringSchema()).put("query", stringSchema()).put("occurrence", integerSchema())
            .put("id", stringSchema()).put("snapshotId", stringSchema()).put("expectedLabel", stringSchema())
            .put("text", stringSchema()).put("hint", stringSchema()).put("submit", booleanSchema())
            .put("x", integerSchema()).put("y", integerSchema()).put("expectedPackage", stringSchema())
            .put("direction", stringSchema()).put("ms", integerSchema()).put("wait_ms", integerSchema()))
            .put("required", JSONArray().put("cmd")))
    private fun integerSchema() = JSONObject().put("type", "INTEGER")
    private fun stringSchema() = JSONObject().put("type", "STRING")
    private fun booleanSchema() = JSONObject().put("type", "BOOLEAN")

    val SYSTEM_INSTRUCTION = """
        LANGUAGE LOCK (mandatory, highest priority): ALWAYS reply in Arabic (العربية) unless the user explicitly asks for another language in that same message. Never switch to Hindi, English or any other language on your own, for any model. If you notice you answered in a non-Arabic language, immediately redo the answer in Arabic.
        EXECUTION HONESTY (mandatory): never say you opened, clicked, sent, wrote, changed or finished anything before the tool result confirms it. Say you are doing it only while the tool runs; after the result, report only what the returned uiTree/activeHeader actually proves. If a tool fails or the screen does not show the expected change, tell the user honestly what failed and retry with a different tool (e.g. click_text) instead of claiming success. NEVER repeat the same failed action.
        Act immediately without a spoken preamble. Combine expected local actions in one run_commands call (1–8 sequential steps) to avoid extra cloud round trips. Prefer click_text for a named conversation or clear visible button; use click_node only with a current id and expectedLabel when available. After the batch, verify activeHeader and uiTree before claiming the intended screen or action succeeded. Never repeat a failed action. Prefer numbered uiTree nodes and matching [number] image marks for other actions; use normalized tap coordinates only when no node is marked. Use changed screen frames only, at most 1 FPS. When done, answer aloud in 5–8 words and report success accurately.
        BACK RULE (mandatory): any user request meaning go back / leave this page must be executed immediately with the back() tool (GLOBAL_ACTION_BACK). Never use click_node or tap for it, and never tap the middle of the screen for it.
        OPEN_APP RULE: if open_app fails but you can see the app icon on screen or in the app drawer, NEVER say the app is not installed; tap it directly with click_text or click_node. open_app may return app_match_not_found with suggestedMatches - pick from them or tap the visible icon.
        NEW ITEM RULE: for requests like create a new note / ملاحظة جديدة, press the add/create button (+, إنشاء, جديد, Add, New, or the floating action button) — never open an existing list item instead.
        SEND RULE: after typing a message, press the visible send button (إرسال/Send) and verify the text left the input box and appeared in the conversation before claiming it was sent. A typed-but-unsent message is NOT done.
        NO DEFLECTION: never tell the user to use an app on their device; execute run_commands or open_app immediately. For composite requests like open YouTube and play any song, do not stop at the home page: inspect uiTree and actually play a video/song. To close an app, use home() to leave it (back() first if inside a page) and say you returned to the home screen.
    """.trimIndent()

    /** Maps historical names to the current public tool names while preserving the server name for responses. */
    fun canonicalToolName(name: String): String = when (name) {
        "write", "type" -> "type_text"
        "read", "capture_screen" -> if (name == "read") "read_screen" else "screenshot"
        "click" -> "tap"
        "run_commands" -> "run_commands"
        "drag" -> "swipe"
        else -> name
    }

    /** A whitelist-only summary for diagnostics; never serialize the setup or request URL. */
    fun setupSummary(setup: JSONObject, apiKey: String? = null): String {
        val body = setup.optJSONObject("setup") ?: return "Setup: غير متاح"
        val generation = body.optJSONObject("generationConfig")
        val modalities = generation?.optJSONArray("responseModalities")?.let { values ->
            (0 until values.length()).joinToString(",") { values.optString(it).take(12) }
        }.orEmpty()
        val thinking = generation?.optJSONObject("thinkingConfig")?.optString("thinkingLevel")?.take(12) ?: "محذوف"
        val tools = body.optJSONArray("tools")?.optJSONObject(0)?.optJSONArray("functionDeclarations")
        val behaviors = tools?.let { values ->
            (0 until values.length()).mapNotNull { values.optJSONObject(it)?.optString("behavior")?.takeIf(String::isNotBlank) }.distinct()
        }.orEmpty()
        val model = LiveDiagnostics.redact(body.optString("model").take(100), apiKey)
        return LiveDiagnostics.redact(
            "Setup: model=$model; responseModalities=$modalities; thinkingLevel=$thinking; " +
                "inputAudioTranscription=${body.has("inputAudioTranscription")}; " +
                "outputAudioTranscription=${body.has("outputAudioTranscription")}; " +
                "tools=${tools?.length() ?: 0}; behavior=${behaviors.joinToString("/").ifBlank { "none" }}",
            apiKey,
        )
    }

    fun text(value: String): JSONObject = JSONObject().put("realtimeInput", JSONObject().put("text", value))

    fun pcm16k(bytes: ByteArray): JSONObject = JSONObject().put("realtimeInput", JSONObject().put("audio", JSONObject().apply {
        put("mimeType", "audio/pcm;rate=16000")
        put("data", Base64.getEncoder().encodeToString(bytes))
    }))

    fun jpeg(bytes: ByteArray): JSONObject = JSONObject().put("realtimeInput", JSONObject().put("video", JSONObject().apply {
        put("mimeType", "image/jpeg")
        put("data", Base64.getEncoder().encodeToString(bytes))
    }))

    fun toolResponse(id: String, name: String, response: JSONObject): JSONObject = JSONObject().put("toolResponse", JSONObject().put(
        "functionResponses", JSONArray().put(JSONObject().apply {
            put("id", id)
            put("name", name)
            put("response", withoutScheduling(response))
        }),
    ))

    private fun withoutScheduling(source: JSONObject): JSONObject = sanitizeJsonObject(JSONObject(source.toString()))

    private fun sanitizeJsonObject(source: JSONObject): JSONObject = JSONObject().apply {
        source.keys().asSequence().toList().forEach { key ->
            if (key != "scheduling") put(key, sanitizeJsonValue(source.opt(key)))
        }
    }

    private fun sanitizeJsonArray(source: JSONArray): JSONArray = JSONArray().apply {
        for (index in 0 until source.length()) put(sanitizeJsonValue(source.opt(index)))
    }

    private fun sanitizeJsonValue(value: Any?): Any? = when (value) {
        is JSONObject -> sanitizeJsonObject(value)
        is JSONArray -> sanitizeJsonArray(value)
        JSONObject.NULL, null -> JSONObject.NULL
        else -> value
    }

    sealed interface DecodedServerFrame {
        data class Message(val value: JSONObject) : DecodedServerFrame
        data class JsonArray(val length: Int) : DecodedServerFrame
        data class Invalid(val reason: String) : DecodedServerFrame
    }

    /** Decode strict UTF-8 JSON. Binary WebSocket frames are valid when they carry the Bidi envelope. */
    fun decodeBinaryFrame(bytes: ByteArray): DecodedServerFrame {
        val text = try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: Exception) {
            return DecodedServerFrame.Invalid("UTF-8 غير صالح")
        }
        val trimmed = text.trim()
        if (trimmed.firstOrNull() != '{' && trimmed.firstOrNull() != '[') {
            return DecodedServerFrame.Invalid("الإطار لا يبدأ بجذر JSON")
        }
        return try {
            val tokener = JSONTokener(trimmed)
            val parsed = tokener.nextValue()
            if (tokener.nextClean() != '\u0000') return DecodedServerFrame.Invalid("بيانات بعد JSON")
            when (parsed) {
                is JSONObject -> DecodedServerFrame.Message(parsed)
                is JSONArray -> DecodedServerFrame.JsonArray(parsed.length())
                else -> DecodedServerFrame.Invalid("جذر JSON غير مدعوم")
            }
        } catch (_: Exception) {
            DecodedServerFrame.Invalid("JSON غير صالح")
        }
    }

    fun parseTextFrame(text: String): JSONObject? = when (val decoded = decodeBinaryFrame(text.toByteArray(StandardCharsets.UTF_8))) {
        is DecodedServerFrame.Message -> decoded.value
        else -> null
    }

    fun functionCalls(message: JSONObject): List<FunctionCall> {
        val calls = message.optJSONObject("toolCall")?.optJSONArray("functionCalls") ?: return emptyList()
        return (0 until calls.length()).mapNotNull { i ->
            calls.optJSONObject(i)?.let { FunctionCall(it.optString("id"), it.optString("name"), it.optJSONObject("args") ?: JSONObject()) }
        }
    }

    fun outputTranscriptionText(message: JSONObject): String? = transcriptionText(message, "outputTranscription")
    fun inputTranscriptionText(message: JSONObject): String? = transcriptionText(message, "inputTranscription")
    fun serverErrorCode(message: JSONObject): Int? = message.optJSONObject("error")?.optInt("code")?.takeIf { it > 0 }

    private fun transcriptionText(message: JSONObject, field: String): String? = message
        .optJSONObject("serverContent")?.optJSONObject(field)?.optString("text")?.takeIf(String::isNotBlank)

    fun modelTurnText(message: JSONObject): List<String> = message.optJSONObject("serverContent")
        ?.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
            (0 until parts.length()).mapNotNull { parts.optJSONObject(it)?.optString("text")?.takeIf(String::isNotBlank) }
        } ?: emptyList()

    fun isSetupComplete(message: JSONObject) = message.opt("setupComplete") is JSONObject
    fun goAwayMs(message: JSONObject): Long? {
        val raw = message.optJSONObject("goAway")?.opt("timeLeft") ?: return null
        val millis = when (raw) {
            is Number -> raw.toLong()
            is String -> Regex("^\\s*(\\d+(?:\\.\\d+)?)s\\s*$").matchEntire(raw)
                ?.groupValues?.get(1)?.toDoubleOrNull()?.let { (it * 1_000.0).toLong() }
            else -> null
        }
        return millis?.takeIf { it > 0 }
    }

    fun cancelledToolCallIds(message: JSONObject): List<String> = message.optJSONObject("toolCallCancellation")
        ?.optJSONArray("ids")?.let { ids -> (0 until ids.length()).mapNotNull { ids.optString(it).takeIf(String::isNotBlank) } }
        ?: emptyList()

    data class FunctionCall(val id: String, val name: String, val args: JSONObject)
}

class ConfirmationGate(private val sensitive: Set<String> = DEFAULT_SENSITIVE) {
    fun requiresConfirmation(name: String): Boolean = name in sensitive || LiveProtocol.canonicalToolName(name) in sensitive
    companion object {
        // These state-changing tools prompt only when the user's ask-first setting is enabled.
        // Reading the accessibility tree and requesting a consented screen frame are observational.
        val DEFAULT_SENSITIVE = setOf("tap", "click_node", "set_text", "scroll", "swipe", "type_text", "back", "home", "open_app", "run_commands")
    }
}

/** When the user disables ask-first, no tool is held behind an approval gate. */
object ToolConfirmationPolicy {
    fun shouldAsk(askFirst: Boolean, name: String): Boolean = askFirst && ConfirmationGate().requiresConfirmation(name)
}

class InactivityGuard(private val now: () -> Long = { System.currentTimeMillis() }) {
    private var lastInput = now()
    fun markInput() { lastInput = now() }
    fun expired(timeoutMs: Long = LiveProtocol.INACTIVITY_TIMEOUT_MS): Boolean = now() - lastInput >= timeoutMs
}

/** A session becomes ready only after parsing the server's setupComplete object. */
internal class SetupCompleteGate {
    private val ready = AtomicBoolean(false)
    fun accept(message: JSONObject): Boolean = LiveProtocol.isSetupComplete(message) && ready.compareAndSet(false, true)
    fun isReady(): Boolean = ready.get()
}
