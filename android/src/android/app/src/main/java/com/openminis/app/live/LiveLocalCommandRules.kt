package com.openminis.app.live

import java.text.Normalizer
import java.util.Locale

internal enum class LiveLocalVoiceCommand { STOP, MUTE_RESPONSE, PAUSE_TOOLS, BACK, NONE }

/** Matches only short, explicit Arabic control utterances; ordinary sentences remain untouched. */
internal object LiveLocalCommandRules {
    fun parse(transcript: String): LiveLocalVoiceCommand = when (normalize(transcript)) {
        "وقف", "ايقاف" -> LiveLocalVoiceCommand.STOP
        "اسكت" -> LiveLocalVoiceCommand.MUTE_RESPONSE
        "استنى", "انتظر" -> LiveLocalVoiceCommand.PAUSE_TOOLS
        "ارجع", "رجوع", "ارحع", "ارجعى", "رجع" -> LiveLocalVoiceCommand.BACK
        else -> LiveLocalVoiceCommand.NONE
    }

    private fun normalize(value: String): String {
        val decomposed = Normalizer.normalize(value.trim().lowercase(Locale.ROOT), Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("\\p{M}+"), "")
            .replace("ـ", "")
            .replace(Regex("[أإآٱ]"), "ا")
            .replace(Regex("[\\p{Punct}\\p{Z}\\s]+"), " ")
            .trim()
    }
}
