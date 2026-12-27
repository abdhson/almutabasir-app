package com.openminis.app.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persists the user's "Privacy Mode" preference for shell-execute output.
 *
 * When enabled, [EnvVarRedactor] masks any environment variable value
 * that appears verbatim in a shell tool's stdout/stderr before it is
 * streamed to chat or fed back to the model.
 *
 * Default OFF — opt-in to avoid surprising users who rely on echoing
 * values back during debugging.
 *
 * Mirrors iOS `EnvVarPrivacyStore`.
 */
object EnvVarPrivacyStore {
    private const val PREFS = "envvar_privacy"
    private const val KEY = "privacy_mode_enabled"
    /** Default ON — secrets stay out of the model's context unless the user opts out. */
    private const val DEFAULT_ENABLED = true

    private var prefs: SharedPreferences? = null

    private val _enabled = MutableStateFlow(DEFAULT_ENABLED)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    /** Hot-path read used by the redactor before any work. */
    val isEnabled: Boolean get() = _enabled.value

    /** Call once early — from MinisApp.onCreate. Idempotent. */
    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        _enabled.value = if (p.contains(KEY)) p.getBoolean(KEY, DEFAULT_ENABLED) else DEFAULT_ENABLED
    }

    /** UI toggle. Persists eagerly. */
    fun setEnabled(value: Boolean) {
        prefs?.edit()?.putBoolean(KEY, value)?.apply()
        _enabled.value = value
    }
}
