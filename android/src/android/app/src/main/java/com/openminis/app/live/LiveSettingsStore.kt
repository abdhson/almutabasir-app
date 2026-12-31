package com.openminis.app.live

import android.content.Context
import com.openminis.app.util.EncryptedPrefsFactory

/** Dedicated encrypted storage for Gemini Live; deliberately separate from provider/Relay stores. */
class LiveSettingsStore(context: Context) {
    private val prefs = EncryptedPrefsFactory.safeCreate(
        context.applicationContext,
        "gemini_live_settings",
        allowPlainTextFallback = false,
    )

    fun apiKey(): String? = prefs.getString(KEY_API_KEY, null)?.takeIf { it.isNotBlank() }
    fun saveApiKey(value: String) { prefs.edit().putString(KEY_API_KEY, value.trim()).commit() }
    fun clearApiKey() { prefs.edit().remove(KEY_API_KEY).commit() }
    fun model(): String = prefs.getString(KEY_MODEL, LiveProtocol.MODEL) ?: LiveProtocol.MODEL
    fun saveModel(value: String) { prefs.edit().putString(KEY_MODEL, value.trim().ifBlank { LiveProtocol.MODEL }).apply() }
    fun thinkingLevel(): String = prefs.getString(KEY_THINKING, "MINIMAL") ?: "MINIMAL"
    fun saveThinkingLevel(value: String) { prefs.edit().putString(KEY_THINKING, value).apply() }
    fun inactivityMs(): Long = prefs.getLong(KEY_TIMEOUT, LiveProtocol.INACTIVITY_TIMEOUT_MS)
    fun saveInactivityMs(value: Long) { prefs.edit().putLong(KEY_TIMEOUT, value.coerceIn(30_000L, 600_000L)).apply() }
    fun askFirst(): Boolean = prefs.getBoolean(KEY_ASK_FIRST, true)
    fun saveAskFirst(value: Boolean) { prefs.edit().putBoolean(KEY_ASK_FIRST, value).apply() }

    private companion object {
        const val KEY_API_KEY = "api_key"
        const val KEY_MODEL = "model"
        const val KEY_THINKING = "thinking_level"
        const val KEY_TIMEOUT = "inactivity_ms"
        const val KEY_ASK_FIRST = "ask_first"
    }
}
