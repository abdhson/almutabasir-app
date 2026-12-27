package com.openminis.app.ui.chat

import android.content.Context
import android.content.SharedPreferences

/** Preferences for the optional model supervisor; deliberately isolated from provider and Room stores. */
internal class ModelSupervisorPreferences(context: Context) {
    private val preferences: SharedPreferences =
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    fun isEnabled(): Boolean = preferences.getBoolean(KEY_ENABLED, false)

    fun setEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun modelEntryId(): String? = preferences.getString(KEY_MODEL_ENTRY_ID, null)?.takeIf(String::isNotBlank)

    fun setModelEntryId(entryId: String?) {
        val editor = preferences.edit()
        if (entryId.isNullOrBlank()) editor.remove(KEY_MODEL_ENTRY_ID)
        else editor.putString(KEY_MODEL_ENTRY_ID, entryId)
        editor.apply()
    }

    internal companion object {
        const val PREFERENCES_NAME = "model_supervisor_prefs"
        const val KEY_ENABLED = "supervisor_enabled"
        const val KEY_MODEL_ENTRY_ID = "supervisor_model_entry_id"
    }
}
