package com.openminis.app.ui.chat

import android.content.Context

/** Persisted gate for showing the Skydive entry control in the conversation. */
object SkydiveFeaturePrefs {
    private const val PREFS = "nanomuse_skydive_feature"
    private const val KEY_ENABLED = "enabled"

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
    }

    internal fun shouldShowEntry(enabled: Boolean): Boolean = enabled

    internal fun shouldShowCard(enabled: Boolean, active: Boolean, hasError: Boolean): Boolean =
        enabled && (active || hasError)
}
