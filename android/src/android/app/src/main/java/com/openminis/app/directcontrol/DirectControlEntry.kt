package com.openminis.app.directcontrol

import android.content.Context
import android.content.Intent
import app.phonedive.MainActivity as DirectControlMainActivity
import com.openminis.app.MinisApp
import com.openminis.app.accessibility.MinisAccessibilityService
import com.openminis.app.data.model.ProviderType

/**
 * Single entry point into «تحكم مباشر» (Direct Control).
 *
 * Direct Control is a native section of ALMUTABASIR: it runs in the same
 * process, uses the same permissions and shares the one unified
 * accessibility service (MinisAccessibilityService) through a bridge.
 * Opening it creates/attaches that bridge and shares ALMUTABASIR's saved
 * Gemini API key automatically — the user never re-enters it. The key is
 * handled in memory only: never logged and never committed.
 */
object DirectControlEntry {

    const val EXTRA_GEMINI_KEY = "almutabasir_direct_control_gemini_key"

    /** Reads ALMUTABASIR's saved Gemini key (first enabled Gemini instance). */
    fun savedGeminiKey(context: Context): String? = runCatching {
        val app = context.applicationContext as? MinisApp ?: return@runCatching null
        val repo = app.providerRepositoryOrNull ?: return@runCatching null
        repo.enabledInstances(ProviderType.gemini).firstOrNull()?.let { repo.loadApiKey(it.id) }
    }.getOrNull()?.takeIf { it.isNotBlank() }

    fun createIntent(context: Context, apiKey: String?): Intent =
        Intent(context, DirectControlMainActivity::class.java).apply {
            if (!apiKey.isNullOrBlank()) putExtra(EXTRA_GEMINI_KEY, apiKey)
        }

    /** Opens Direct Control, attaching the unified accessibility bridge first. */
    fun open(context: Context) {
        runCatching {
            MinisAccessibilityService.getInstance()?.let { service ->
                service.directControlBridge()
                service.syncDirectControlGeminiKey()
            }
        }
        val intent = createIntent(context, savedGeminiKey(context))
        if (context !is android.app.Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
