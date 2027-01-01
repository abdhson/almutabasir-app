package com.openminis.app.live

import android.content.Context
import com.openminis.app.util.EncryptedPrefsFactory
import org.json.JSONObject
import java.security.MessageDigest
import kotlinx.coroutines.flow.MutableStateFlow

internal const val LIVE_CAPTION_FLOATING = "floating"
internal const val LIVE_CAPTION_NOTIFICATION = "notification"
internal const val LIVE_CAPTION_BOTH = "both"
internal const val LIVE_CAPTION_OFF = "off"
internal val LIVE_CAPTION_MODES = setOf(LIVE_CAPTION_FLOATING, LIVE_CAPTION_NOTIFICATION, LIVE_CAPTION_BOTH, LIVE_CAPTION_OFF)
internal val liveShowButtonState = MutableStateFlow<Boolean?>(null)

/** Dedicated encrypted storage for Gemini Live; deliberately separate from provider/Relay stores.
 * Call every method from Dispatchers.IO: EncryptedSharedPreferences initialization and encryption
 * are synchronous even when SharedPreferences.apply() is used.
 */
class LiveSettingsStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        runCatching {
            EncryptedPrefsFactory.safeCreate(
                appContext,
                "gemini_live_settings",
                allowPlainTextFallback = false,
            )
        }.getOrNull()
    }

    data class Snapshot(
        val available: Boolean,
        val apiKey: String?,
        val model: String,
        val thinkingLevel: String,
        val inactivityMs: Long,
        val askFirst: Boolean,
        val muteMicDuringModelSpeech: Boolean = false,
        val setOfMark: Boolean = true,
    )

    /** UI-only preferences. This accessor never reads API-key or model-cache entries. */
    data class UiPreferences(
        val showGeminiLiveButton: Boolean = true,
        val muteModelReply: Boolean = false,
        val captionDisplay: String = LIVE_CAPTION_FLOATING,
        val clearSpeaker: Boolean = true,
        val responseGain: Float = 1f,
    )

    fun uiPreferences(): UiPreferences {
        val p = prefs ?: return UiPreferences().also { liveShowButtonState.value = it.showGeminiLiveButton }
        val visible = runCatching { p.getBoolean(KEY_SHOW_LIVE_BUTTON, true) }.getOrDefault(true)
        liveShowButtonState.value = visible
        return UiPreferences(
            showGeminiLiveButton = visible,
            muteModelReply = runCatching { p.getBoolean(KEY_MUTE_MODEL_REPLY, false) }.getOrDefault(false),
            captionDisplay = runCatching { p.getString(KEY_CAPTION_DISPLAY, LIVE_CAPTION_FLOATING) }.getOrNull()
                ?.takeIf { it in LIVE_CAPTION_MODES } ?: LIVE_CAPTION_FLOATING,
            clearSpeaker = runCatching { p.getBoolean(KEY_CLEAR_SPEAKER, true) }.getOrDefault(true),
            responseGain = runCatching { p.getFloat(KEY_RESPONSE_GAIN, 1f) }.getOrDefault(1f).coerceIn(1f, 1.8f),
        )
    }

    fun saveShowGeminiLiveButton(value: Boolean): Boolean = saveUiBoolean(KEY_SHOW_LIVE_BUTTON, value).also {
        if (it) liveShowButtonState.value = value
    }

    fun saveMuteModelReply(value: Boolean): Boolean = saveUiBoolean(KEY_MUTE_MODEL_REPLY, value)

    fun saveCaptionDisplay(value: String): Boolean {
        val mode = value.takeIf { it in LIVE_CAPTION_MODES } ?: LIVE_CAPTION_FLOATING
        return prefs?.let { runCatching { it.edit().putString(KEY_CAPTION_DISPLAY, mode).apply(); true }.getOrDefault(false) } ?: false
    }

    fun saveClearSpeaker(value: Boolean): Boolean = saveUiBoolean(KEY_CLEAR_SPEAKER, value)

    fun saveResponseGain(value: Float): Boolean = prefs?.let {
        runCatching { it.edit().putFloat(KEY_RESPONSE_GAIN, value.coerceIn(1f, 1.8f)).apply(); true }.getOrDefault(false)
    } ?: false

    private fun saveUiBoolean(key: String, value: Boolean): Boolean = prefs?.let {
        runCatching { it.edit().putBoolean(key, value).apply(); true }.getOrDefault(false)
    } ?: false

    fun isSetOfMarkEnabled(): Boolean = prefs?.let {
        runCatching { it.getBoolean(KEY_SET_OF_MARK, true) }.getOrDefault(true)
    } ?: true

    fun snapshot(): Snapshot {
        val p = prefs ?: return Snapshot(false, null, LiveProtocol.MODEL, LiveProtocol.THINKING_AUTO, LiveProtocol.INACTIVITY_TIMEOUT_MS, false, false, true)
        return Snapshot(
            available = true,
            apiKey = runCatching { p.getString(KEY_API_KEY, null) }.getOrNull()?.takeIf(String::isNotBlank),
            model = runCatching { p.getString(KEY_MODEL, LiveProtocol.MODEL) }.getOrNull() ?: LiveProtocol.MODEL,
            thinkingLevel = runCatching { p.getString(KEY_THINKING, LiveProtocol.THINKING_AUTO) }.getOrNull() ?: LiveProtocol.THINKING_AUTO,
            inactivityMs = runCatching { p.getLong(KEY_TIMEOUT, LiveProtocol.INACTIVITY_TIMEOUT_MS) }.getOrNull() ?: LiveProtocol.INACTIVITY_TIMEOUT_MS,
            askFirst = runCatching { p.getBoolean(KEY_ASK_FIRST, false) }.getOrNull() ?: false,
            muteMicDuringModelSpeech = runCatching { p.getBoolean(KEY_MUTE_MIC_DURING_MODEL_SPEECH, false) }.getOrNull() ?: false,
            setOfMark = runCatching { p.getBoolean(KEY_SET_OF_MARK, true) }.getOrNull() ?: true,
        )
    }

    fun saveApiKey(value: String): Boolean = prefs?.let {
        runCatching { it.edit().putString(KEY_API_KEY, value.trim()).apply(); true }.getOrDefault(false)
    } ?: false

    fun clearApiKey(): Boolean = prefs?.let {
        runCatching { it.edit().remove(KEY_API_KEY).remove(KEY_MODEL_CACHE).remove(KEY_MODEL_CACHE_KEY_HASH).apply(); true }.getOrDefault(false)
    } ?: false

    fun saveModel(value: String): Boolean = prefs?.let {
        runCatching { it.edit().putString(KEY_MODEL, value.trim().ifBlank { LiveProtocol.MODEL }).apply(); true }.getOrDefault(false)
    } ?: false

    fun saveThinkingLevel(value: String): Boolean = prefs?.let {
        runCatching { it.edit().putString(KEY_THINKING, value.uppercase()).apply(); true }.getOrDefault(false)
    } ?: false

    fun saveInactivityMs(value: Long): Boolean = prefs?.let {
        runCatching { it.edit().putLong(KEY_TIMEOUT, value.coerceIn(30_000L, 600_000L)).apply(); true }.getOrDefault(false)
    } ?: false

    fun saveAskFirst(value: Boolean): Boolean = prefs?.let {
        runCatching { it.edit().putBoolean(KEY_ASK_FIRST, value).apply(); true }.getOrDefault(false)
    } ?: false

    fun saveMuteMicDuringModelSpeech(value: Boolean): Boolean = prefs?.let {
        runCatching { it.edit().putBoolean(KEY_MUTE_MIC_DURING_MODEL_SPEECH, value).apply(); true }.getOrDefault(false)
    } ?: false

    fun saveSetOfMark(value: Boolean): Boolean = prefs?.let {
        runCatching { it.edit().putBoolean(KEY_SET_OF_MARK, value).apply(); true }.getOrDefault(false)
    } ?: false

    fun cachedCatalog(apiKey: String): GeminiModelCatalog? {
        val p = prefs ?: return null
        val expected = fingerprint(apiKey)
        val storedHash = runCatching { p.getString(KEY_MODEL_CACHE_KEY_HASH, null) }.getOrNull()
        if (storedHash != expected) return null
        val json = runCatching { p.getString(KEY_MODEL_CACHE, null) }.getOrNull() ?: return null
        return GeminiModelCatalog.fromJson(json)
    }

    fun saveCatalog(apiKey: String, catalog: GeminiModelCatalog): Boolean = prefs?.let {
        runCatching {
            it.edit()
                .putString(KEY_MODEL_CACHE_KEY_HASH, fingerprint(apiKey))
                .putString(KEY_MODEL_CACHE, catalog.toJson())
                .apply()
            true
        }.getOrDefault(false)
    } ?: false

    private fun fingerprint(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(byte) }

    private companion object {
        const val KEY_API_KEY = "api_key"
        const val KEY_MODEL = "model"
        const val KEY_THINKING = "thinking_level"
        const val KEY_TIMEOUT = "inactivity_ms"
        const val KEY_ASK_FIRST = "ask_first"
        const val KEY_MUTE_MIC_DURING_MODEL_SPEECH = "mute_mic_during_model_speech"
        const val KEY_SET_OF_MARK = "set_of_mark"
        const val KEY_MODEL_CACHE = "model_cache_json"
        const val KEY_MODEL_CACHE_KEY_HASH = "model_cache_key_hash"
        const val KEY_SHOW_LIVE_BUTTON = "show_gemini_live_button"
        const val KEY_MUTE_MODEL_REPLY = "mute_model_reply"
        const val KEY_CAPTION_DISPLAY = "caption_display"
        const val KEY_CLEAR_SPEAKER = "clear_speaker"
        const val KEY_RESPONSE_GAIN = "response_gain"
    }
}
