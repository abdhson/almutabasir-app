package com.openminis.app.live

/** User-facing diagnostics intentionally avoid exception bodies, request URLs, and credentials. */
object LiveDiagnostics {
    fun httpStatus(status: Int): String = when (status) {
        401, 403 -> "مفتاح Gemini غير صالح أو لا يملك صلاحية الوصول (HTTP $status)"
        429 -> "تم تجاوز حصة Gemini الحالية (HTTP 429)"
        else -> "تعذر إكمال طلب Gemini (HTTP $status)"
    }

    fun websocketClose(code: Int): String = when (code) {
        1000 -> "أُغلق اتصال Gemini طبيعياً"
        1006 -> "انقطع WebSocket قبل الإغلاق الطبيعي (1006)؛ تحقق من الشبكة"
        1007 -> "رفض الخادم إعداد النموذج (1007)؛ اختر نموذج Bidi وتحقق من responseModalities AUDIO"
        1008 -> "أغلق الخادم الاتصال لسياسة أو مهلة خمول (1008)"
        1011 -> "واجه Gemini خطأ داخلياً (1011)؛ أعد المحاولة لاحقاً"
        else -> "أغلق Gemini اتصال Live بالرمز $code"
    }

    fun securityException(): String = "رفض Android الإذن المطلوب (SecurityException)؛ تحقق من الميكروفون أو التقاط الشاشة"

    fun redact(value: String, apiKey: String? = null): String {
        var safe = value
        apiKey?.takeIf(String::isNotBlank)?.let { safe = safe.replace(it, "[مفتاح مخفي]") }
        safe = safe.replace(Regex("(?i)([?&]key=)[^&\\s]+"), "$1[مخفي]")
        safe = safe.replace(Regex("(?i)(x-goog-api-key[:=]\\s*)[^\\s,]+"), "$1[مخفي]")
        safe = safe.replace(Regex("(?i)Bearer\\s+[^\\s,]+"), "Bearer [مخفي]")
        safe = safe.replace(Regex("wss?://[^\\s]+"), "[عنوان اتصال محذوف]")
        safe = safe.replace(Regex("https?://[^\\s]+"), "[عنوان خدمة محذوف]")
        return safe.take(240)
    }
}
