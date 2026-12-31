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

    fun responseModality(model: String): String = if (isRoboticsTextModel(model)) "TEXT" else "AUDIO"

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
            })
            if (includeOptionalFields) {
                val behavior = if (robotics || level == null || level == "MINIMAL") "BLOCKING" else "NON_BLOCKING"
                put("tools", JSONArray().put(JSONObject().put("functionDeclarations", toolDeclarations(behavior))))
                if (!robotics && audio) put("inputAudioTranscription", JSONObject())
                if (!robotics) put("outputAudioTranscription", JSONObject())
            }
        })
    }

    private fun toolDeclarations(behavior: String): JSONArray = JSONArray().apply {
        val declarations = listOf(
            declaration("tap", "Tap a screen point expressed in thousandths of screen width and height.", objectParam("point")),
            declaration("swipe", "Swipe between two screen points.", JSONObject().put("type", "OBJECT").put("properties", JSONObject()
                .put("from", pointSchema()).put("to", pointSchema()).put("durationMs", integerSchema()))),
            declaration("write", "Type text into the currently focused editable field.", JSONObject().put("type", "OBJECT").put("properties", JSONObject()
                .put("text", stringSchema())).put("required", JSONArray().put("text"))),
            declaration("back", "Navigate back in the current application.", emptySchema()),
            declaration("home", "Return to the Android home screen.", emptySchema()),
            declaration("open_app", "Open an installed Android application by package name.", JSONObject().put("type", "OBJECT").put("properties", JSONObject()
                .put("packageName", stringSchema()).put("app", stringSchema()))),
            declaration("read", "Read the current accessibility window and recent UI events.", emptySchema()),
            declaration("capture_screen", "Request a fresh user-consented screen frame.", emptySchema()),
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
    private fun integerSchema() = JSONObject().put("type", "INTEGER")
    private fun stringSchema() = JSONObject().put("type", "STRING")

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

    private fun withoutScheduling(source: JSONObject): JSONObject = JSONObject(source.toString()).apply {
        remove("scheduling")
        keys().asSequence().toList().forEach { key ->
            when (val value = opt(key)) {
                is JSONObject -> put(key, withoutScheduling(value))
                is JSONArray -> for (index in 0 until value.length()) {
                    if (value.opt(index) is JSONObject) value.put(index, withoutScheduling(value.getJSONObject(index)))
                }
            }
        }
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
    fun requiresConfirmation(name: String): Boolean = name in sensitive
    companion object {
        // Every tool that can change app/system state is confirmed by default.
        // Reading the accessibility tree and requesting a consented screen frame are observational.
        val DEFAULT_SENSITIVE = setOf("tap", "swipe", "write", "back", "home", "open_app")
    }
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
