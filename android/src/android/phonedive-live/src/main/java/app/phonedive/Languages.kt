package app.phonedive

import java.util.Locale

/**
 * Universal spoken/audio-input & AI reply language catalog.
 * Supports English (default), Auto-detect, 16+ global presets, and any custom BCP-47 code.
 */
data class VoiceLanguageOption(
    val code: String,
    val nativeName: String,
    val englishName: String,
    val bcp47: String,
)

object VoiceLanguages {
    const val DEFAULT_CODE = "en"
    const val AUTO_CODE = "auto"

    val presets: List<VoiceLanguageOption> = listOf(
        VoiceLanguageOption("en", "English", "English", "en-US"),
        VoiceLanguageOption("auto", "Auto", "Auto", "en-US"),
        VoiceLanguageOption("ar", "العربية", "Arabic", "ar-SA"),
        VoiceLanguageOption("es", "Español", "Spanish", "es-ES"),
        VoiceLanguageOption("fr", "Français", "French", "fr-FR"),
        VoiceLanguageOption("de", "Deutsch", "German", "de-DE"),
        VoiceLanguageOption("it", "Italiano", "Italian", "it-IT"),
        VoiceLanguageOption("pt", "Português", "Portuguese", "pt-BR"),
        VoiceLanguageOption("tr", "Türkçe", "Turkish", "tr-TR"),
        VoiceLanguageOption("ru", "Русский", "Russian", "ru-RU"),
        VoiceLanguageOption("hi", "हिन्दी", "Hindi", "hi-IN"),
        VoiceLanguageOption("ur", "اردو", "Urdu", "ur-PK"),
        VoiceLanguageOption("zh", "中文", "Chinese", "zh-CN"),
        VoiceLanguageOption("ja", "日本語", "Japanese", "ja-JP"),
        VoiceLanguageOption("ko", "한국어", "Korean", "ko-KR"),
        VoiceLanguageOption("id", "Bahasa Indonesia", "Indonesian", "id-ID"),
        VoiceLanguageOption("nl", "Nederlands", "Dutch", "nl-NL"),
        VoiceLanguageOption("pl", "Polski", "Polish", "pl-PL"),
    )

    /** Normalizes any preset or custom BCP-47 code (defaults to `"en"`). */
    fun normalize(raw: String?): String {
        val trimmed = raw.orEmpty().trim().replace('_', '-')
        if (trimmed.isEmpty()) return DEFAULT_CODE
        if (trimmed.equals(AUTO_CODE, ignoreCase = true)) return AUTO_CODE
        val parts = trimmed.split('-')
        return if (parts.size >= 2) {
            parts[0].lowercase(Locale.US) + "-" + parts[1].uppercase(Locale.US)
        } else {
            trimmed.lowercase(Locale.US)
        }
    }

    /** ISO-639-1 primary subtag (e.g. `"es-MX"` -> `"es"`, `"auto"` -> null). */
    fun iso639Code(raw: String?): String? {
        val code = normalize(raw)
        if (code == AUTO_CODE) return null
        return code.substringBefore('-').lowercase(Locale.US)
    }

    /** Best BCP-47 locale for Android SpeechRecognizer & TTS. */
    fun bcp47Locale(raw: String?, fallback: String = "en-US"): String {
        val code = normalize(raw)
        if (code == AUTO_CODE) return fallback
        if ('-' in code) return code
        return presets.firstOrNull { it.code == code }?.bcp47 ?: code
    }

    /** Human-readable English name injected into system prompts (e.g. `"es"` -> `"Spanish"`, `"sv"` -> `"Swedish"`). */
    fun englishName(raw: String?): String {
        val code = normalize(raw)
        if (code == AUTO_CODE) return "Auto"
        val iso = iso639Code(code)
        presets.firstOrNull { it.code == code || it.code == iso }?.let { return it.englishName }
        val loc = Locale.forLanguageTag(code)
        val display = loc.getDisplayLanguage(Locale.ENGLISH)
        return display.takeIf { it.isNotBlank() && !it.equals(code, ignoreCase = true) }
            ?: code.uppercase(Locale.US)
    }

    /** Native display name for UI pickers (e.g. `"es"` -> `"Español"`, `"en"` -> `"English"`). */
    fun displayName(raw: String?, autoLabel: String = "Auto"): String {
        val code = normalize(raw)
        if (code == AUTO_CODE) return autoLabel
        presets.firstOrNull { it.code == code }?.let { return it.nativeName }
        val loc = Locale.forLanguageTag(code)
        val display = loc.getDisplayName(loc)
        return display.takeIf { it.isNotBlank() }?.replaceFirstChar { it.uppercase(loc) }
            ?: code.uppercase(Locale.US)
    }
}
