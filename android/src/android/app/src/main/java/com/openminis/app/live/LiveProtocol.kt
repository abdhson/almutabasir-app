package com.openminis.app.live

import org.json.JSONObject

/** Pure protocol helpers kept independent from Android so they can be unit-tested. */
object LiveProtocol {
    const val MODEL = "gemini-live-1"
    const val INACTIVITY_TIMEOUT_MS = 120_000L

    fun setup(model: String = MODEL, audio: Boolean = false, thinkingLevel: String = "MINIMAL"): JSONObject = JSONObject().apply {
        put("setup", JSONObject().apply {
            put("model", "models/$model")
            put("generationConfig", JSONObject().apply {
                put("responseModalities", if (audio) org.json.JSONArray().put("AUDIO") else org.json.JSONArray().put("TEXT"))
                put("thinkingConfig", JSONObject().put("thinkingLevel", thinkingLevel.uppercase()))
            })
            put("inputAudioTranscription", JSONObject())
            put("outputAudioTranscription", JSONObject())
        })
    }

    fun text(value: String): JSONObject = JSONObject().put("realtimeInput", JSONObject().put("text", value))

    fun pcm16k(bytes: ByteArray): JSONObject = JSONObject().put("realtimeInput", JSONObject().put("audio", JSONObject().apply {
        put("mimeType", "audio/pcm;rate=16000")
        put("data", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
    }))

    fun jpeg(bytes: ByteArray): JSONObject = JSONObject().put("realtimeInput", JSONObject().put("video", JSONObject().apply {
        put("mimeType", "image/jpeg")
        put("data", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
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

    fun isSetupComplete(message: JSONObject) = message.has("setupComplete")
    fun goAwayMs(message: JSONObject): Long? = message.optJSONObject("goAway")?.optLong("timeLeft")?.takeIf { it > 0 }

    data class FunctionCall(val id: String, val name: String, val args: JSONObject)
}

class ConfirmationGate(private val sensitive: Set<String> = DEFAULT_SENSITIVE) {
    fun requiresConfirmation(name: String): Boolean = name in sensitive
    companion object { val DEFAULT_SENSITIVE = setOf("delete", "purchase", "send_message", "publish", "uninstall", "change_sensitive_setting") }
}

class InactivityGuard(private val now: () -> Long = { System.currentTimeMillis() }) {
    private var lastInput = now()
    fun markInput() { lastInput = now() }
    fun expired(timeoutMs: Long = LiveProtocol.INACTIVITY_TIMEOUT_MS): Boolean = now() - lastInput >= timeoutMs
}
