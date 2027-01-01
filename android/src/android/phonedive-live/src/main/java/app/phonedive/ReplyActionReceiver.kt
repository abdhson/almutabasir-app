package app.phonedive

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast

/** Handles quick actions on assistant reply notifications (e.g. Copy). */
class ReplyActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_COPY_REPLY) return
        val text = intent.getStringExtra(EXTRA_TEXT)?.takeIf { it.isNotBlank() } ?: return
        context.getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText("ALMUTABASIR", text))
        val res = Strings.of(context, Prefs(context))
        Toast.makeText(context, res.getString(R.string.toast_copied), Toast.LENGTH_SHORT).show()
    }

    companion object {
        const val ACTION_COPY_REPLY = "app.phonedive.COPY_REPLY"
        const val EXTRA_TEXT = "reply_text"
    }
}
