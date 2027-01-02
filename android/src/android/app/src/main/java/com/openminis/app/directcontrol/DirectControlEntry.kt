package com.openminis.app.directcontrol

import android.content.Context
import android.content.Intent
import app.phonedive.MainActivity as DirectControlMainActivity
import com.openminis.app.accessibility.MinisAccessibilityService

/**
 * Single entry point into «تحكم مباشر» (Direct Control).
 *
 * Direct Control is a native section of ALMUTABASIR: it runs in the same
 * process, uses the same permissions and shares the one unified
 * accessibility service (MinisAccessibilityService) through a bridge.
 *
 * KEY ISOLATION: Direct Control keeps its own encrypted key/provider store
 * (Android Keystore AES-GCM inside the :phonedive-live module). The chat
 * Gemini key is NEVER copied automatically — the only bridge is the explicit
 * manual import button inside Direct Control's «المفاتيح والمزودون» section.
 * Keys are never logged and never committed.
 */
object DirectControlEntry {

    /**
     * MANUAL-ONLY import of the chat Gemini key into Direct Control's isolated
     * store. Invoked solely by the user's tap on the import button inside
     * Direct Control. Returns true when a key was imported.
     */
    fun importGeminiKeyFromChatManually(context: Context): Boolean = runCatching {
        MinisAccessibilityService.getInstance()?.importGeminiKeyFromChat() ?: false
    }.getOrDefault(false)

    fun createIntent(context: Context): Intent =
        Intent(context, DirectControlMainActivity::class.java)

    /** Opens Direct Control, attaching the unified accessibility bridge first. */
    fun open(context: Context) {
        runCatching {
            MinisAccessibilityService.getInstance()?.directControlBridge()
        }
        val intent = createIntent(context)
        if (context !is android.app.Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
