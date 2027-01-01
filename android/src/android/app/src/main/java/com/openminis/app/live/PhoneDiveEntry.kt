package com.openminis.app.live

import android.content.Context
import android.content.Intent
import app.phonedive.MainActivity as PhoneDiveMainActivity

/**
 * Single entry point from ALMUTABASIR's own Live settings into the isolated
 * `:phonedive-live` module (verbatim copy of tamtom/phonedive v1.0.11,
 * GPL-3.0-only). The module runs in its own `:phonedive` process with its
 * own preferences; :app only starts its activity via Intent.
 *
 * The user's existing Gemini key (stored encrypted by [LiveSettingsStore])
 * is passed as an in-memory Intent extra so the isolated UI does not ask
 * for it again. It is never logged, never written to disk by this code,
 * and never committed to the repository. Reading it happens on the
 * caller's thread; callers should invoke this from a background dispatcher
 * if strictness matters.
 */
object PhoneDiveEntry {

    const val EXTRA_GEMINI_KEY = "phonedive_live_gemini_key"

    fun createIntent(context: Context, apiKey: String?): Intent =
        Intent(context, PhoneDiveMainActivity::class.java).apply {
            if (!apiKey.isNullOrBlank()) putExtra(EXTRA_GEMINI_KEY, apiKey)
        }

    /** Convenience: reads the key from the existing encrypted Live store. */
    fun open(context: Context) {
        val key = runCatching { LiveSettingsStore(context).snapshot().apiKey }.getOrNull()
        context.startActivity(createIntent(context, key))
    }
}
