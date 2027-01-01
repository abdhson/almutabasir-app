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

    fun tapEndY(y: Float): Float = y + 1f

    const val TAP_GESTURE_DURATION_MS = 50L
    const val MAX_BATCH_STEPS = 8
    const val MIN_BATCH_STEPS = 1
    const val MAX_WAIT_MS = 1_500L
    private val BATCH_COMMANDS = setOf("open_app", "click_text", "click_node", "type_text", "tap", "scroll", "wait_ms", "back", "home")
    private val GENERIC_HEADER_LABELS = setOf("back", "navigate up", "رجوع", "الرجوع", "more options", "المزيد", "search", "بحث", "menu")
}
