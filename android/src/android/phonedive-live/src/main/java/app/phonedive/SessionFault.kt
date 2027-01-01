package app.phonedive

import java.util.Locale

/** Structured, actionable session fault codes (`PD-60`..`PD-65`) matching iOS `DiagnosticFault`. */
data class SessionFault(
    val code: Int,
    val provider: String,
    val detail: String,
    val fix: Fix,
) {
    enum class Fix { SWITCH_ASSISTANT, RETRY, TYPE_ONLY, CHECK_CONTROLS }

    val label: String get() = "PD-$code"

    companion object {
        fun classify(provider: String, message: String): SessionFault {
            val lower = message.lowercase(Locale.US)
            val (code, fix) = when {
                "usage limit" in lower || "rate limit" in lower || "429" in lower ||
                    "quota" in lower || "credit" in lower || "402" in lower ->
                    65 to Fix.SWITCH_ASSISTANT
                "microphone" in lower || "record_audio" in lower || "mic" in lower && "permission" in lower ->
                    62 to Fix.TYPE_ONLY
                "sharing" in lower || "projection" in lower || "screen locked" in lower ->
                    61 to Fix.RETRY
                "accessibility" in lower || "control" in lower ->
                    63 to Fix.CHECK_CONTROLS
                "401" in lower || "403" in lower || "api key" in lower || "sign in" in lower ||
                    "account" in lower || "declined" in lower || "unauthorized" in lower ->
                    60 to Fix.SWITCH_ASSISTANT
                else -> 64 to Fix.RETRY
            }
            return SessionFault(code = code, provider = provider, detail = message.take(240), fix = fix)
        }
    }
}
