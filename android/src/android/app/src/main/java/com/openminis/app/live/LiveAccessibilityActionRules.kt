package com.openminis.app.live

import java.text.Normalizer
import java.util.Locale

/** Pure policy helpers used by the Android adapter and JVM tests. */
internal object LiveAccessibilityActionRules {
    private val appAliases = mapOf(
        "whatsapp" to "com.whatsapp", "واتساب" to "com.whatsapp", "واتس" to "com.whatsapp",
        "telegram" to "org.telegram.messenger", "تيليجرام" to "org.telegram.messenger", "تلغرام" to "org.telegram.messenger",
        "youtube" to "com.google.android.youtube", "يوتيوب" to "com.google.android.youtube",
        "chrome" to "com.android.chrome", "كروم" to "com.android.chrome", "جوجل كروم" to "com.android.chrome",
        "settings" to "com.android.settings", "الإعدادات" to "com.android.settings", "اعدادات" to "com.android.settings",
        "notes" to "com.google.android.keep", "الملاحظات" to "com.google.android.keep", "ملاحظات" to "com.google.android.keep",
        "calculator" to "com.miui.calculator", "الحاسبة" to "com.miui.calculator", "حاسبة" to "com.miui.calculator", "الآلة الحاسبة" to "com.miui.calculator",
        "clock" to "com.android.deskclock", "الساعة" to "com.android.deskclock", "ساعة" to "com.android.deskclock",
        "تلكرام" to "org.telegram.messenger", "متصفح" to "com.android.chrome", "ضبط" to "com.android.settings", "مفكرة" to "com.miui.notes",
        "camera" to "camera", "كاميرا" to "camera", "الكاميرا" to "camera",
        "phone" to "phone", "الهاتف" to "phone", "اتصال" to "phone", "المكالمات" to "phone",
    )
    private val diacritics = Regex("[\\u0610-\\u061A\\u064B-\\u065F\\u0670\\u06D6-\\u06ED]")
    private val separators = Regex("[\\p{Punct}\\p{Z}\\s_]+")

    fun packageMatches(expected: String?, actual: String?): Boolean =
        expected.isNullOrBlank() || expected == actual

    fun snapshotMatches(expected: String?, actual: String): Boolean =
        expected.isNullOrBlank() || expected == actual

    fun canSetText(password: Boolean, editable: Boolean): Boolean = !password && editable

    /** Arabic-aware normalization shared by app aliases, visible labels, and text targets. */
    fun normalizeText(value: String): String {
        val canonical = Normalizer.normalize(value, Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT)
            .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا').replace('ٱ', 'ا')
            .replace('ة', 'ه').replace('ى', 'ي')
            .replace("ـ", "")
        return diacritics.replace(canonical, "")
            .split(separators).filter(String::isNotBlank)
            .joinToString(" ") { token ->
                when (token) {
                    "أبا", "ابا", "أبو", "ابو" -> "ابو"
                    "أم", "ام" -> "ام"
                    else -> token
                }
            }
    }

    /** Higher scores are safer matches: exact, then whole-prefix, then contained phrase. */
    fun textMatchScore(query: String, label: String): Int {
        val q = normalizeText(query)
        val l = normalizeText(label)
        if (q.isBlank() || l.isBlank()) return 0
        return when {
            q == l -> 3
            l.startsWith("$q ") || l.endsWith(" $q") -> 2
            l.contains(" $q ") -> 1
            else -> 0
        }
    }

    fun expectedLabelMatches(expected: String?, actual: String?): Boolean =
        expected.isNullOrBlank() || textMatchScore(expected, actual.orEmpty()) > 0

    /** Identifies duplicate accessibility labels for one visual row without collapsing adjacent rows. */
    fun sameVisualTarget(first: List<Int>, second: List<Int>): Boolean {
        if (first.size < 4 || second.size < 4) return false
        val firstWidth = (first[2] - first[0]).coerceAtLeast(0)
        val firstHeight = (first[3] - first[1]).coerceAtLeast(0)
        val secondWidth = (second[2] - second[0]).coerceAtLeast(0)
        val secondHeight = (second[3] - second[1]).coerceAtLeast(0)
        val firstArea = firstWidth.toLong() * firstHeight
        val secondArea = secondWidth.toLong() * secondHeight
        val smallerArea = minOf(firstArea, secondArea)
        val largerArea = maxOf(firstArea, secondArea)
        if (smallerArea == 0L || largerArea == 0L || smallerArea * 4 < largerArea) return false
        val overlapWidth = (minOf(first[2], second[2]) - maxOf(first[0], second[0])).coerceAtLeast(0)
        val overlapHeight = (minOf(first[3], second[3]) - maxOf(first[1], second[1])).coerceAtLeast(0)
        return overlapWidth.toLong() * overlapHeight * 100 >= smallerArea * 85
    }

    fun validBatchSize(size: Int): Boolean = size in MIN_BATCH_STEPS..MAX_BATCH_STEPS

    fun isBatchCommand(command: String): Boolean = command in BATCH_COMMANDS

    fun activeHeader(height: Int, labels: List<Triple<Int, Int, String>>): String = labels.asSequence()
        .filter { (top, _, label) ->
            top <= (height.coerceAtLeast(1) * 0.28).toInt() && label.isNotBlank() && label != "[حقل كلمة مرور]" &&
                normalizeText(label) !in GENERIC_HEADER_LABELS
        }
        .sortedWith(compareBy<Triple<Int, Int, String>> { it.first }.thenByDescending { it.third.length }.thenBy { it.second })
        .map { it.third }
        .firstOrNull().orEmpty()

    fun packageAlias(name: String): String? {
        val normalized = normalizeAppName(name)
        return appAliases.entries.firstOrNull { normalizeAppName(it.key) == normalized }?.value
    }

    fun normalizeAppName(value: String): String = normalizeText(value).replace(" ", "")

    fun stripDefiniteArticle(token: String): String {
        val t = token.trim()
        return if (t.startsWith("ال") && t.length > 2) t.substring(2) else t
    }

    fun appendTranscript(current: String, delta: String): String {
        val clean = delta.replace(Regex("[\\p{Cc}\\s]+"), " ").trim()
        if (clean.isBlank()) return current
        if (current.isBlank()) return clean.takeLast(MAX_TRANSCRIPT_CHARS)
        if (current.endsWith(clean)) return current
        val joined = if (current.endsWith(" ") || clean.startsWith("،") || clean.startsWith(".") || clean.startsWith("!") || clean.startsWith("?")) current + clean else "$current $clean"
        return joined.takeLast(MAX_TRANSCRIPT_CHARS)
    }

    fun arabicErrorMessage(code: String?): String = when (code?.trim()?.lowercase(Locale.ROOT)) {
        null, "", "ok" -> "تم بنجاح"
        "step_failed" -> "فشل تنفيذ أحد الإجراءات"
        "stale_snapshot" -> "تغيّرت الشاشة، جارٍ إعادة المحاولة"
        "expected_label_mismatch" -> "لم يطابق العنصر المطلوب"
        "app_not_installed", "app_match_not_found" -> "لم يُعثر على اسم التطبيق"
        "app_not_launchable" -> "لا يمكن فتح هذا التطبيق"
        "app_launch_failed" -> "تعذّر فتح التطبيق"
        "cancelled", "gesture_cancelled" -> "أُلغيت الإيماءة"
        "gesture_timeout" -> "انتهت مهلة الإيماءة"
        "gesture_rejected" -> "رفض النظام الإيماءة"
        "gesture_disconnected" -> "انقطع اتصال التحكم بالشاشة"
        "node_not_found", "target_not_found" -> "لم يُعثر على العنصر المطلوب على الشاشة"
        "editable_field_not_found", "focused_field_not_found" -> "لم يُعثر على حقل كتابة ظاهر"
        "not_editable" -> "هذا العنصر لا يقبل الكتابة"
        "set_text_failed" -> "تعذّرت الكتابة في الحقل"
        "package_changed" -> "تغيّر التطبيق الحالي"
        "accessibility_disconnected" -> "خدمة التحكم بالشاشة غير متصلة"
        "target_changed", "target_label_unavailable" -> "تغيّر العنصر المطلوب على الشاشة"
        "invalid_step_count", "invalid_step", "unsupported_step" -> "خطوة غير صالحة في التسلسل"
        "password_field_blocked" -> "هذا حقل كلمة مرور ولا يُمسّ"
        else -> "تعذّر تنفيذ الإجراء"
    }

    fun localizeStatus(status: String): String {
        val trimmed = status.trim(); if (trimmed.isBlank()) return trimmed
        val code = trimmed.lowercase(Locale.ROOT)
        val known = setOf("step_failed", "stale_snapshot", "expected_label_mismatch", "app_not_installed",
            "app_match_not_found", "cancelled", "gesture_cancelled", "gesture_timeout", "node_not_found",
            "target_not_found", "package_changed", "set_text_failed", "editable_field_not_found")
        return if (code in known) arabicErrorMessage(code) else trimmed
    }

    fun shouldRetryGesture(resultName: String?): Boolean =
        resultName == "CANCELLED" || resultName == "TIMEOUT"

    const val MAX_TRANSCRIPT_CHARS = 600

    fun tapEndY(y: Float): Float = y + 1f

    const val TAP_GESTURE_DURATION_MS = 50L
    const val MAX_BATCH_STEPS = 8
    const val MIN_BATCH_STEPS = 1
    const val MAX_WAIT_MS = 1_500L
    private val BATCH_COMMANDS = setOf("open_app", "click_text", "click_node", "type_text", "tap", "scroll", "wait_ms", "back", "home")
    private val GENERIC_HEADER_LABELS = setOf("back", "navigate up", "رجوع", "الرجوع", "more options", "المزيد", "search", "بحث", "menu")
}
