package com.openminis.app.live

import java.util.concurrent.atomic.AtomicBoolean

/** User-facing diagnostics intentionally avoid exception bodies, request URLs, and credentials. */
object LiveDiagnostics {
    fun httpStatus(status: Int): String = when (status) {
        401, 403 -> "مفتاح Gemini غير صالح أو لا يملك صلاحية الوصول (HTTP $status)"
        429 -> "تم تجاوز حصة Gemini الحالية (HTTP 429)"
        else -> "تعذر إكمال طلب Gemini (HTTP $status)"
    }

    fun websocketClose(code: Int, reason: String = "", apiKey: String? = null): String {
        val base = when (code) {
            1000 -> "أُغلق اتصال Gemini طبيعياً"
            1006 -> "انقطع WebSocket قبل الإغلاق الطبيعي (1006)؛ تحقق من الشبكة"
            1007 -> "رفض الخادم إعداد النموذج (1007)؛ تحقق من توافق النموذج وإعدادات Setup"
            1008 -> "أغلق الخادم الاتصال لسياسة أو مهلة خمول (1008)"
            1011 -> "واجه Gemini خطأ داخلياً (1011)؛ أعد المحاولة لاحقاً"
            else -> "أغلق Gemini اتصال Live بالرمز $code"
        }
        val safeReason = redact(reason, apiKey).trim().take(MAX_REASON_CHARS)
        return if (safeReason.isBlank()) base else "$base — سبب الخادم: $safeReason"
    }

    fun securityException(): String = "رفض Android الإذن المطلوب (SecurityException)؛ تحقق من الميكروفون أو التقاط الشاشة"

    fun redact(value: String, apiKey: String? = null): String {
        var safe = value
        apiKey?.takeIf(String::isNotBlank)?.let { safe = safe.replace(it, "[مفتاح مخفي]") }
        safe = safe.replace(Regex("(?i)([?&]key=)[^&\\s]+"), "$1[مخفي]")
        safe = safe.replace(Regex("(?i)(x-goog-api-key[:=]\\s*)[^\\s,]+"), "$1[مخفي]")
        safe = safe.replace(Regex("(?i)(api[_ -]?key\\s*[:=]\\s*)[^\\s,;]+"), "$1[مخفي]")
        safe = safe.replace(Regex("(?i)Bearer\\s+[^\\s,]+"), "Bearer [مخفي]")
        safe = safe.replace(Regex("(?i)(access[_ -]?token\\s*[:=]\\s*)[^\\s,;]+"), "$1[مخفي]")
        safe = safe.replace(Regex("wss?://[^\\s\\\"'<>]+"), "[عنوان اتصال محذوف]")
        safe = safe.replace(Regex("https?://[^\\s\\\"'<>]+"), "[عنوان خدمة محذوف]")
        return safe.take(MAX_DIAGNOSTIC_CHARS)
    }

    private const val MAX_REASON_CHARS = 1_000
    private const val MAX_DIAGNOSTIC_CHARS = 1_200
}

/** A per-connection gate shared by onClosing and onClosed. */
internal class CloseEventGate {
    private val emitted = AtomicBoolean(false)
    fun claim(): Boolean = emitted.compareAndSet(false, true)
}
