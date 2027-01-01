package app.phonedive

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast

/**
 * Android Text Selection Menu handler ("Ask PhoneDive").
 * Highlight any text in any app -> tap "Ask PhoneDive" -> instant offline math/conversion OR live AI answer!
 */
class TextActionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val selected = intent?.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()?.trim().orEmpty()
        if (selected.isEmpty()) { finish(); return }

        val prefs = Prefs(this)
        val res = Strings.of(this, prefs)
        val local = LocalTools.answer(this, selected)
        val svc = AgentService.instance
        if (svc != null) {
            if (!svc.sessionOn) svc.startSession(listenNow = false)
            if (local != null) {
                svc.overlay.showAnswer("$selected\n$local", anchorBounds = null, onFollowUp = { svc.agent.sendFollowUp(it) })
            } else {
                val promptLang = when (prefs.languageMode) {
                    "ar" -> Strings.LANG_AR
                    "en" -> Strings.LANG_EN
                    else -> if (Words.hasArabic(selected)) Strings.LANG_AR else Strings.LANG_EN
                }
                val prompt = Strings.localizedContext(this, promptLang)
                    .getString(R.string.text_action_explain_fmt, selected)
                svc.agent.handle(prompt)
            }
        } else {
            Toast.makeText(this, local ?: res.getString(R.string.toast_turn_on_controls_first), Toast.LENGTH_LONG).show()
        }
        finish()
    }
}
