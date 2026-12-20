package io.github.nanomuse.hands

import java.util.concurrent.ConcurrentHashMap

/** Pure, conservative router for one-shot voice commands. It returns null for anything ambiguous. */
internal class HandsInstantRouter {
    data class ScrollKey(val direction: String, val distance: String, val sessionId: String?, val packageName: String?)
    data class Route(val action: HandsAction, val kind: String = "instant", val scrollKey: ScrollKey? = null)

    fun route(
        input: String,
        sessionId: String?,
        foregroundPackage: String?,
        apps: List<HandsApps.App>,
        nowMs: Long = System.currentTimeMillis(),
    ): Route? {
        if (input.contains('\n') || input.contains('\r')) return null
        val text = normalize(input) ?: return null
        if (text.isEmpty()) return null
        if (Regex("(?:^| )(?:و|ثم|وبعدين|and|then)(?: |$)").containsMatchIn(text)) return null

        val scroll = when (text) {
            "انزل", "تمرير للاسفل", "شوي لتحت", "كثير لتحت", "صفحه لتحت", "scroll down", "a bit down", "page down" -> "down" to if (text.contains("شوي") || text == "a bit down") "normal" else if (text.contains("كثير") || text == "page down") "large" else "normal"
            "تمرير للاعلى", "لفوق", "صفحه لفوق", "scroll up", "a bit up", "page up" -> "up" to if (text == "a bit up") "normal" else if (text == "page up") "large" else "normal"
            "لف يمين", "swipe right" -> "right" to "normal"
            "لف يسار", "swipe left" -> "left" to "normal"
            else -> null
        }
        if (scroll != null) {
            val action = if (scroll.first == "left" || scroll.first == "right") HandsAction.Swipe(
                HandsAction.Point(if (scroll.first == "left") 700 else 300, 500),
                HandsAction.Point(if (scroll.first == "left") 300 else 700, 500),
            ) else HandsAction.Scroll(scroll.first, scroll.second)
            return Route(action, scrollKey = ScrollKey(scroll.first, scroll.second, sessionId, foregroundPackage))
        }

        if (text in setOf("كمان", "كمل", "مره ثانيه", "again", "keep going", "شوي كمان", "a little more")) return null

        // A correction such as "افتح سكر اليوتيوب" must never open the app first. Closing is
        // intentionally routed home so an in-app player cannot consume the command.
        if (CLOSE_COMMAND_PATTERN.containsMatchIn(text)) return Route(HandsAction.Home)

        when (text) {
            "رجوع", "ارجع", "back", "go back" -> return Route(HandsAction.Back)
            "ارجع للقائمه الرئيسيه", "القائمه الرئيسيه", "الرجوع للرئيسيه", "روح للرئيسيه",
            "اخرج", "اطلع", "الرئيسيه", "هوم", "home", "go home" -> return Route(HandsAction.Home)
            "افتح الاعدادات", "الاعدادات", "developer options", "خيارات المطور", "افتح خيارات المطور",
            "الواي فاي", "wifi settings", "افتح الواي فاي", "البلوتوث", "افتح البلوتوث",
            "امكانيه الوصول", "افتح امكانيه الوصول", "حول الهاتف", "افتح حول الهاتف",
            "open developer options", "open wifi settings", "open bluetooth", "open accessibility", "open about phone" -> {
                val target = when (text) {
                    "developer options", "خيارات المطور", "افتح خيارات المطور", "open developer options" -> "developer_options"
                    "الواي فاي", "wifi settings", "افتح الواي فاي", "open wifi settings" -> "wifi"
                    "البلوتوث", "افتح البلوتوث", "open bluetooth" -> "bluetooth"
                    "امكانيه الوصول", "افتح امكانيه الوصول", "open accessibility" -> "accessibility"
                    "حول الهاتف", "افتح حول الهاتف", "open about phone" -> "about_phone"
                    else -> "main"
                }
                return Route(HandsAction.OpenSettings(target))
            }
        }

        val appMatch = OPEN_APP_PATTERN.matchEntire(text) ?: return null
        val query = stripArabicArticle(appMatch.groupValues[1].trim())
        if (query.isEmpty()) return null
        val normalizedQuery = normalizeAppName(query)
        val packageAliases = knownPackageAliases(normalizedQuery).orEmpty() +
            HandsApps.alias(normalizedQuery).orEmpty()
        val candidates = apps.filter { app ->
            val label = normalizeAppName(stripArabicArticle(app.label))
            val packageName = app.packageName.lowercase()
            label == normalizedQuery || packageName == normalizedQuery ||
                packageAliases.contains(app.packageName)
        }
        if (candidates.isEmpty()) return null
        val exactLabel = candidates.firstOrNull {
            normalizeAppName(stripArabicArticle(it.label)) == normalizedQuery
        }
        val selected = exactLabel
            ?: preferredPackage(normalizedQuery)?.let { packageName -> candidates.firstOrNull { it.packageName == packageName } }
            ?: candidates.firstOrNull()
        return selected?.let { Route(HandsAction.OpenApp(it.label)) }
    }

    fun routeContinuation(
        input: String,
        lastScroll: ScrollKey?,
        sessionId: String?,
        foregroundPackage: String?,
        nowMs: Long = System.currentTimeMillis(),
    ): Route? {
        val key = lastScroll ?: return null
        val at = lastScrollAt[key] ?: return null
        if (nowMs - at > 15_000L) return null
        if (key.sessionId != sessionId || key.packageName != foregroundPackage) return null
        val text = normalize(input) ?: return null
        val factor = when (text) {
            "كمان", "كمل", "مره ثانيه", "again", "keep going" -> 1.0
            "شوي كمان", "a little more" -> 0.5
            else -> return null
        }
        val action = if (key.direction == "left" || key.direction == "right") {
            HandsAction.Swipe(HandsAction.Point(if (key.direction == "left") 700 else 300, 500), HandsAction.Point(if (key.direction == "left") 300 else 700, 500))
        } else HandsAction.Scroll(key.direction, if (factor == 0.5) "normal" else key.distance)
        return Route(action, scrollKey = key)
    }

    fun rememberScroll(key: ScrollKey, nowMs: Long = System.currentTimeMillis()) {
        val cutoff = nowMs - 15_000L
        lastScrollAt.entries.removeIf { it.value < cutoff }
        lastScrollAt[key] = nowMs
    }

    internal fun normalize(input: String): String? {
        var value = input.trim().lowercase().replace(Regex("[\\p{Mn}\\p{Cf}]"), "")
            .replace(Regex("[أإآ]"), "ا").replace('ة', 'ه').replace('ى', 'ي')
            .replace(Regex("\\s+"), " ")
        if (value.contains('\n') || value.contains('\r')) return null
        value = value.removePrefix("لو سمحت ").removePrefix("من فضلك ").removePrefix("please ")
            .removeSuffix(" لو سمحت").removeSuffix(" من فضلك").removeSuffix(" please")
            .replace(Regex("[.،,؟?!]+$"), "").trim()
        return value
    }

    private fun stripArabicArticle(value: String): String = value.removePrefix("ال").trim()

    private fun normalizeAppName(value: String): String = value.trim().lowercase()
        .replace(Regex("[\\p{Mn}\\p{Cf}]"), "")
        .replace(Regex("[أإآ]"), "ا")
        .replace('ة', 'ه')
        .replace('ى', 'ي')
        .replace(Regex("[.،,؟?!]+$"), "")
        .replace(Regex("\\s+"), " ")

    private fun knownPackageAliases(query: String): Set<String>? = when (query) {
        "telegram", "تليجرام", "تيليجرام", "تلغرام", "تلقرام", "تلجرام", "تجرام" -> setOf("org.telegram.messenger", "org.telegram.messenger.web")
        "whatsapp", "واتساب", "واتس اب", "واتسآب" -> setOf("com.whatsapp", "com.whatsapp.w4b")
        "youtube", "يوتيوب", "يوتوب" -> setOf("com.google.android.youtube")
        "facebook", "فيسبوك", "فيس بوك" -> setOf("com.facebook.katana", "com.facebook.lite")
        "instagram", "انستقرام", "انستغرام", "انستجرام" -> setOf("com.instagram.android")
        "notes", "note", "ملاحظات", "مذكرات", "مذكرة" -> setOf(
            "com.miui.notes", "com.google.android.keep", "com.microsoft.office.onenote",
            "com.samsung.android.app.notes", "com.coloros.note", "com.huawei.notepad",
        )
        "calculator", "حاسبه", "الحاسبه", "اله حاسبه", "الاله الحاسبه" -> setOf(
            "com.miui.calculator", "com.google.android.calculator", "com.android.calculator2",
        )
        "settings", "اعدادات" -> setOf("com.android.settings")
        else -> null
    }

    private fun preferredPackage(query: String): String? = when (query) {
        "telegram", "تليجرام", "تيليجرام", "تلغرام", "تلقرام", "تلجرام", "تجرام" -> "org.telegram.messenger"
        "whatsapp", "واتساب", "واتس اب", "واتسآب" -> "com.whatsapp"
        "facebook", "فيسبوك", "فيس بوك" -> "com.facebook.katana"
        "calculator", "حاسبه", "الحاسبه", "اله حاسبه", "الاله الحاسبه" -> "com.miui.calculator"
        else -> null
    }

    companion object {
        private val lastScrollAt = ConcurrentHashMap<ScrollKey, Long>()
        private val OPEN_APP_PATTERN = Regex("^(?:افتح|شغل|open)\\s+(.+)$")
        private val CLOSE_COMMAND_PATTERN = Regex("(?:^| )(?:سكر|اغلق|اخرج|اطلع من|اطلع|close|exit|quit)(?: |$)")
    }
}
