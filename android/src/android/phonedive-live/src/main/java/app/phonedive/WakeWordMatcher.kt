package app.phonedive

import java.util.Locale
import kotlin.math.abs

/**
 * Normalizes and matches custom wake words across English and Arabic speech transcripts.
 * When empty or equal to [DEFAULT_WAKE_WORD], [WakeWord] uses the bundled offline ONNX model.
 */
object WakeWordMatcher {
    const val DEFAULT_WAKE_WORD = "Hey Jarvis"

    fun normalize(text: String): String {
        val sb = StringBuilder(text.length)
        var lastWasSpace = true
        for (raw in text.lowercase(Locale.ROOT)) {
            // Strip Arabic tashkeel/diacritics and tatweel.
            if (raw in '\u064B'..'\u065F' || raw == '\u0670' || raw == '\u0640') continue
            val ch = when (raw) {
                'أ', 'إ', 'آ', 'ٱ' -> 'ا'
                'ة' -> 'ه'
                'ى', 'ئ' -> 'ي'
                'ؤ' -> 'و'
                else -> raw
            }
            if (ch.isLetterOrDigit()) {
                sb.append(ch)
                lastWasSpace = false
            } else if (!lastWasSpace) {
                sb.append(' ')
                lastWasSpace = true
            }
        }
        return sb.toString().trim()
    }

    fun isCustom(phrase: String?): Boolean {
        val norm = normalize(phrase.orEmpty())
        return norm.isNotEmpty() && norm != normalize(DEFAULT_WAKE_WORD)
    }

    fun effectivePhrase(custom: String?): String =
        custom?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_WAKE_WORD

    fun matches(heard: String, wakePhrase: String): Boolean {
        val h = normalize(heard)
        val w = normalize(wakePhrase)
        if (h.isEmpty() || w.isEmpty()) return false

        // 1. Exact word-boundary phrase containment (e.g. "hey phonedive open youtube").
        if (" $h ".contains(" $w ")) return true

        // 2. Space-collapsed match for compound/multi-word phrases (e.g. "phone dive" vs "phonedive").
        val wCompact = w.replace(" ", "")
        if (wCompact.length >= 5) {
            val hCompact = h.replace(" ", "")
            if (hCompact.contains(wCompact)) return true
        }

        // 3. Mild 1-edit tolerance on single-word wake phrases of length >= 4 (minor ASR spelling drift).
        if (!w.contains(' ') && w.length >= 4) {
            for (token in h.split(' ')) {
                if (abs(token.length - w.length) <= 1 && editDistanceAtMostOne(token, w)) {
                    return true
                }
            }
        }
        return false
    }

    private fun editDistanceAtMostOne(a: String, b: String): Boolean {
        if (a == b) return true
        val la = a.length
        val lb = b.length
        if (abs(la - lb) > 1) return false
        var i = 0
        var j = 0
        var edits = 0
        while (i < la && j < lb) {
            if (a[i] == b[j]) {
                i++; j++
            } else {
                if (++edits > 1) return false
                when {
                    la > lb -> i++
                    lb > la -> j++
                    else -> { i++; j++ }
                }
            }
        }
        if (i < la || j < lb) edits++
        return edits <= 1
    }
}
