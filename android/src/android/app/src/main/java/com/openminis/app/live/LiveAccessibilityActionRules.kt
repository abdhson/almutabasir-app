package com.openminis.app.live

import java.util.Locale

/** Pure policy helpers used by the Android adapter and JVM tests. */
internal object LiveAccessibilityActionRules {
    private val appAliases = mapOf(
        "whatsapp" to "com.whatsapp", "واتساب" to "com.whatsapp", "واتس" to "com.whatsapp",
        "telegram" to "org.telegram.messenger", "تيليجرام" to "org.telegram.messenger", "تلغرام" to "org.telegram.messenger",
        "youtube" to "com.google.android.youtube", "يوتيوب" to "com.google.android.youtube",
        "chrome" to "com.android.chrome", "كروم" to "com.android.chrome", "جوجل كروم" to "com.android.chrome",
        "settings" to "com.android.settings", "الإعدادات" to "com.android.settings", "اعدادات" to "com.android.settings",
    )

    fun packageMatches(expected: String?, actual: String?): Boolean =
        expected.isNullOrBlank() || expected == actual

    fun snapshotMatches(expected: String?, actual: String): Boolean =
        expected.isNullOrBlank() || expected == actual

    fun canSetText(password: Boolean, editable: Boolean): Boolean = !password && editable

    fun packageAlias(name: String): String? {
        val normalized = normalizeAppName(name)
        return appAliases.entries.firstOrNull { normalizeAppName(it.key) == normalized }?.value
    }

    fun normalizeAppName(value: String): String = value.trim().lowercase(Locale.ROOT)
        .replace(Regex("[\\p{Punct}\\p{Z}\\s_]+"), "")

    fun tapEndY(y: Float): Float = y + 1f

    const val TAP_GESTURE_DURATION_MS = 50L
}
