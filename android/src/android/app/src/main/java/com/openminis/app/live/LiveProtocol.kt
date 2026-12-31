package com.openminis.app.live

import org.json.JSONObject

import java.util.Base64

/** Pure protocol helpers kept independent from Android so they can be unit-tested. */
object LiveProtocol {
    const val MODEL = "gemini-live-1"
    const val INACTIVITY_TIMEOUT_MS = 120_000L

    fun setup(model: String = MODEL, audio: Boolean = false, thinkingLevel: String = "MINIMAL"): JSONObject = JSONObject().apply {
        val level = thinkingLevel.uppercase()
        put("setup", JSONObject().apply {
            put("model", if (model.startsWith("models/")) model else "models/$model")
            put("generationConfig", JSONObject().apply {
                put("responseModalities", org.json.JSONArray().put("AUDIO"))
                put("thinkingConfig", JSONObject().put("thinkingLevel", level))
            })
            put("tools", org.json.JSONArray().put(JSONObject().put("functionDeclarations", toolDeclarations(level))))
            if (audio) put("inputAudioTranscription", JSONObject())
            put("outputAudioTranscription", JSONObject())
        })
    }

    private fun toolDeclarations(level: String): org.json.JSONArray {
        val behavior = if (level == "MINIMAL") "BLOCKING" else "NON_BLOCKING"
        val declarations = listOf(
            declaration("tap", "Tap a screen point expressed in thousandths of screen width and height.", objectParam("point")),
            declaration("swipe", "Swipe between two screen points.", JSONObject().put("type", "OBJECT").put("properties", JSONObject()
                .put("from", pointSchema()).put("to", pointSchema()).put("durationMs", integerSchema()))),
            declaration("write", "Type text into the currently focused editable field.", JSONObject().put("type", "OBJECT").put("properties", JSONObject()
                .put("text", stringSchema())).put("required", org.json.JSONArray().put("text"))),
            declaration("back", "Navigate back in the current application.", emptySchema()),
            declaration("home", "Return to the Android home screen.", emptySchema()),
            declaration("open_app", "Open an installed Android application by package name.", JSONObject().put("type", "OBJECT").put("properties", JSONObject()
                .put("packageName", stringSchema()).put("app", stringSchema()))),
            declaration("read", "Read the current accessibility window and recent UI events.", emptySchema()),
            declaration("capture_screen", "Request a fresh user-consented screen frame.", emptySchema()),
        )
        return org.json.JSONArray().apply {
            declarations.forEach { it.put("behavior", behavior); put(it) }
        }
    }

    private fun declaration(name: String, description: String, parameters: JSONObject) = JSONObject()
        .put("name", name).put("description", description).put("parameters", parameters)

    private fun objectParam(name: String) = JSONObject().put("type", "OBJECT").put("properties", JSONObject()
        .put(name, pointSchema())).put("required", org.json.JSONArray().put(name))

    private fun pointSchema() = JSONObject().put("type", "OBJECT").put("properties", JSONObject()
        .put("x", integerSchema()).put("y", integerSchema())).put("required", org.json.JSONArray().put("x").put("y"))

    private fun emptySchema() = JSONObject().put("type", "OBJECT").put("properties", JSONObject())
    private fun integerSchema() = JSONObject().put("type", "INTEGER")
    private fun stringSchema() = JSONObject().put("type", "STRING")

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
        "functionResponses", org.json.JSONArray().put(JSONObject().apply {
            put("id", id); put("name", name); put("response", response)
        })
    ))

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

    fun isSetupComplete(message: JSONObject) = message.has("setupComplete")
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
