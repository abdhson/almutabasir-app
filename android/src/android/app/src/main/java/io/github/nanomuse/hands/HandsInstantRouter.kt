package io.github.nanomuse.hands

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
        // Full-match safety: never guess when the utterance contains composition/sequence words.
        if (Regex("(?:^| )(?:و|ثم|وبعدين|and|then)(?: |$)").containsMatchIn(text)) return null

        val scroll = when (text) {
            "انزل", "تمرير للاسفل", "شوي لتحت", "كثير لتحت", "صفحه لتحت", "scroll down", "a bit down", "page down" -> "down" to if (text.contains("شوي") || text == "a bit down") "normal" else if (text.contains("كثير") || text == "page down") "large" else "normal"
            "اطلع", "تمرير للاعلى", "لفوق", "صفحه لفوق", "scroll up", "a bit up", "page up" -> "up" to if (text == "a bit up") "normal" else if (text == "page up") "large" else "normal"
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

        val continuation = when (text) {
            "كمان", "كمل", "مره ثانيه", "again", "keep going" -> 1.0
            "شوي كمان", "a little more" -> 0.5
            else -> null
        }
        if (continuation != null) return null // resolved by routeContinuation, which owns lastScroll state

        when (text) {
            "رجوع", "ارجع", "back", "go back" -> return Route(HandsAction.Back)
            "الرئيسيه", "هوم", "home", "go home" -> return Route(HandsAction.Home)
            "افتح الاعدادات", "الاعدادات", "developer options", "خيارات المطور", "الواي فاي", "wifi settings", "البلوتوث", "امكانيه الوصول", "حول الهاتف" -> {
                val target = when (text) {
                    "developer options", "خيارات المطور" -> "developer_options"
                    "الواي فاي", "wifi settings" -> "wifi"
                    "البلوتوث" -> "bluetooth"
                    "امكانيه الوصول" -> "accessibility"
                    "حول الهاتف" -> "about_phone"
                    else -> "main"
                }
                return Route(HandsAction.OpenSettings(target))
            }
        }

        val appMatch = Regex("^(?:افتح|شغل|open) (.+)$").matchEntire(text) ?: return null
        val query = appMatch.groupValues[1].trim()
        if (query.isEmpty()) return null
        val candidates = apps.filter { it.label.equals(query, true) || it.packageName.equals(query, true) }
            .ifEmpty { HandsApps.alias(query)?.let { aliases -> apps.filter { it.packageName in aliases } } ?: emptyList() }
        return candidates.singleOrNull()?.let { Route(HandsAction.OpenApp(it.label)) }
    }

    fun routeContinuation(
        input: String,
        lastScroll: ScrollKey?,
        sessionId: String?,
        foregroundPackage: String?,
        nowMs: Long = System.currentTimeMillis(),
    ): Route? {
        if (nowMs - (lastScroll?.let { lastScrollAt[it] } ?: return null) > 15_000L) return null
        if (lastScroll.sessionId != sessionId || lastScroll.packageName != foregroundPackage) return null
        val text = normalize(input) ?: return null
        val factor = when (text) { "كمان", "كمل", "مره ثانيه", "again", "keep going" -> 1.0; "شوي كمان", "a little more" -> 0.5; else -> return null }
        val action = if (lastScroll.direction == "left" || lastScroll.direction == "right") {
            HandsAction.Swipe(HandsAction.Point(if (lastScroll.direction == "left") 700 else 300, 500), HandsAction.Point(if (lastScroll.direction == "left") 300 else 700, 500))
        } else HandsAction.Scroll(lastScroll.direction, if (factor == 0.5) "normal" else lastScroll.distance)
        return Route(action, scrollKey = lastScroll)
    }

    fun rememberScroll(key: ScrollKey, nowMs: Long = System.currentTimeMillis()) { lastScrollAt[key] = nowMs }

    internal fun normalize(input: String): String? {
        var value = input.trim().lowercase().replace(Regex("[\\p{Mn}\\p{Cf}]"), "")
            .replace(Regex("[أإآ]"), "ا").replace('ة', 'ه').replace('ى', 'ي')
            .replace(Regex("\\s+"), " ")
        if (value.contains('\n') || value.contains('\r')) return null
        value = value.removePrefix("لو سمحت ").removePrefix("من فضلك ").removePrefix("please ")
            .removeSuffix(" لو سمحت").removeSuffix(" من فضلك").removeSuffix(" please").trim()
        return value
    }

    companion object { private val lastScrollAt = mutableMapOf<ScrollKey, Long>() }
}
