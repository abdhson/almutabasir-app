package com.openminis.app.live

import android.content.Context
import com.openminis.app.util.EncryptedPrefsFactory

/** Dedicated encrypted storage for Gemini Live; deliberately separate from provider/Relay stores. */
class LiveSettingsStore(context: Context) {
    private val prefs by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        runCatching {
            EncryptedPrefsFactory.safeCreate(
                context.applicationContext,
                "gemini_live_settings",
                allowPlainTextFallback = false,
            )
        }.getOrNull()
    }

    fun isAvailable(): Boolean = prefs != null
    fun apiKey(): String? = prefs?.let { runCatching { it.getString(KEY_API_KEY, null) }.getOrNull() }?.takeIf { it.isNotBlank() }
    fun saveApiKey(value: String): Boolean = prefs?.let { runCatching { it.edit().putString(KEY_API_KEY, value.trim()).commit() }.getOrDefault(false) } ?: false
    fun clearApiKey(): Boolean = prefs?.let { runCatching { it.edit().remove(KEY_API_KEY).commit() }.getOrDefault(false) } ?: false
    fun model(): String = prefs?.let { runCatching { it.getString(KEY_MODEL, LiveProtocol.MODEL) }.getOrNull() } ?: LiveProtocol.MODEL
    fun saveModel(value: String): Boolean = prefs?.let { runCatching { it.edit().putString(KEY_MODEL, value.trim().ifBlank { LiveProtocol.MODEL }).apply(); true }.getOrDefault(false) } ?: false
    fun thinkingLevel(): String = prefs?.let { runCatching { it.getString(KEY_THINKING, "MINIMAL") }.getOrNull() } ?: "MINIMAL"
    fun saveThinkingLevel(value: String): Boolean = prefs?.let { runCatching { it.edit().putString(KEY_THINKING, value).apply(); true }.getOrDefault(false) } ?: false
    fun inactivityMs(): Long = prefs?.let { runCatching { it.getLong(KEY_TIMEOUT, LiveProtocol.INACTIVITY_TIMEOUT_MS) }.getOrNull() } ?: LiveProtocol.INACTIVITY_TIMEOUT_MS
    fun saveInactivityMs(value: Long): Boolean = prefs?.let { runCatching { it.edit().putLong(KEY_TIMEOUT, value.coerceIn(30_000L, 600_000L)).apply(); true }.getOrDefault(false) } ?: false
    fun askFirst(): Boolean = prefs?.let { runCatching { it.getBoolean(KEY_ASK_FIRST, true) }.getOrNull() } ?: true
    fun saveAskFirst(value: Boolean): Boolean = prefs?.let { runCatching { it.edit().putBoolean(KEY_ASK_FIRST, value).apply(); true }.getOrDefault(false) } ?: false

    private companion object {
        const val KEY_API_KEY = "api_key"
        const val KEY_MODEL = "model"
        const val KEY_THINKING = "thinking_level"
        const val KEY_TIMEOUT = "inactivity_ms"
        const val KEY_ASK_FIRST = "ask_first"
    }
}
