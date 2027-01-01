package app.phonedive

import android.app.SearchManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import android.provider.Telephony

/**
 * Android Intent Teleportation Engine (10x-30x faster than tapping UI).
 * Direct deep links, 19 Android Settings pages, 11 Default App Roles, Alarms/Timers, Maps, YouTube, Play Store.
 */
object Teleport {
    val settingsPages: Map<String, String> = buildMap {
        put("settings", Settings.ACTION_SETTINGS)
        put("wifi", Settings.ACTION_WIFI_SETTINGS)
        put("network", Settings.ACTION_WIRELESS_SETTINGS)
        put("bluetooth", Settings.ACTION_BLUETOOTH_SETTINGS)
        put("display", Settings.ACTION_DISPLAY_SETTINGS)
        put("sound", Settings.ACTION_SOUND_SETTINGS)
        put("battery", Settings.ACTION_BATTERY_SAVER_SETTINGS)
        put("storage", Settings.ACTION_INTERNAL_STORAGE_SETTINGS)
        put("apps", Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS)
        if (Build.VERSION.SDK_INT >= 33) put("notifications", Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS)
        put("location", Settings.ACTION_LOCATION_SOURCE_SETTINGS)
        put("date_time", Settings.ACTION_DATE_SETTINGS)
        put("language", Settings.ACTION_LOCALE_SETTINGS)
        put("keyboard", Settings.ACTION_INPUT_METHOD_SETTINGS)
        put("accessibility", Settings.ACTION_ACCESSIBILITY_SETTINGS)
        put("nfc", Settings.ACTION_NFC_SETTINGS)
        put("cast", Settings.ACTION_CAST_SETTINGS)
        put("print", Settings.ACTION_PRINT_SETTINGS)
        put("about", Settings.ACTION_DEVICE_INFO_SETTINGS)
    }

    val defaultRoles = setOf(
        "camera", "browser", "calculator", "calendar", "contacts",
        "email", "files", "gallery", "maps", "messaging", "music"
    )

    fun openSettings(ctx: Context, page: String): Outcome {
        val action = settingsPages[page.lowercase().trim()] ?: return Outcome(false, "unknown settings page \"$page\"")
        return launch(ctx, Intent(action), "opened $page settings")
    }

    fun openDefaultApp(ctx: Context, role: String): Outcome {
        val r = role.lowercase().trim()
        val intent: Intent = when (r) {
            "camera" -> Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
            "browser" -> Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com")).addCategory(Intent.CATEGORY_BROWSABLE)
            "calculator" -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALCULATOR)
            "calendar" -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR)
            "contacts" -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CONTACTS)
            "email" -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_EMAIL)
            "files" -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_FILES)
            "gallery" -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_GALLERY)
            "maps" -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MAPS)
            "messaging" -> {
                val smsPkg = Telephony.Sms.getDefaultSmsPackage(ctx)
                if (!smsPkg.isNullOrBlank()) ctx.packageManager.getLaunchIntentForPackage(smsPkg)
                    ?: Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MESSAGING)
                else Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MESSAGING)
            }
            "music" -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MUSIC)
            else -> return Outcome(false, "unknown default app role \"$role\"")
        }
        return launch(ctx, intent, "opened default $r")
    }

    fun mapsSearch(ctx: Context, query: String, navigate: Boolean = false): Outcome {
        val q = Uri.encode(query.trim())
        val uri = if (navigate) Uri.parse("google.navigation:q=$q") else Uri.parse("geo:0,0?q=$q")
        val intent = Intent(Intent.ACTION_VIEW, uri).apply { setPackage("com.google.android.apps.maps") }
        val res = launch(ctx, intent, if (navigate) "navigating to $query" else "searched Maps for $query")
        if (res.ok) return res
        return launch(ctx, Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$q")), "searched Maps for $query")
    }

    fun youtubeSearch(ctx: Context, query: String): Outcome {
        val url = "https://www.youtube.com/results?search_query=${Uri.encode(query.trim())}"
        val yt = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply { setPackage("com.google.android.youtube") }
        val res = launch(ctx, yt, "searched YouTube for $query")
        if (res.ok) return res
        return launch(ctx, Intent(Intent.ACTION_VIEW, Uri.parse(url)), "searched YouTube for $query")
    }

    fun playStoreSearch(ctx: Context, query: String): Outcome {
        val uri = Uri.parse("market://search?q=${Uri.encode(query.trim())}&c=apps")
        // Name Google Play directly. On phones with a second store, the plain link opens an "Open with" dialog.
        val direct = launch(ctx, Intent(Intent.ACTION_VIEW, uri).setPackage("com.android.vending"), "searched Play Store for $query")
        return if (direct.ok) direct else launch(ctx, Intent(Intent.ACTION_VIEW, uri), "searched Play Store for $query")
    }

    fun webSearch(ctx: Context, query: String): Outcome {
        val url = "https://www.google.com/search?q=${Uri.encode(query.trim())}"
        return launch(ctx, Intent(Intent.ACTION_VIEW, Uri.parse(url)), "searched Google for $query")
    }

    fun setTimer(ctx: Context, seconds: Int, label: String? = null): Outcome {
        val secs = seconds.coerceIn(1, 24 * 3600)
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, secs)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            if (!label.isNullOrBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label.take(60))
        }
        return launch(ctx, intent, "started ${formatDuration(secs)} timer")
    }

    fun setAlarm(ctx: Context, hour: Int, minute: Int, label: String? = null): Outcome {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour.coerceIn(0, 23))
            putExtra(AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            if (!label.isNullOrBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label.take(60))
        }
        return launch(ctx, intent, "opened alarm for %02d:%02d".format(hour, minute))
    }

    fun emailDraft(ctx: Context, to: String, subject: String, body: String): Outcome {
        val uri = if (to.isNotBlank()) Uri.parse("mailto:${Uri.encode(to.trim())}") else Uri.parse("mailto:")
        val intent = Intent(Intent.ACTION_SENDTO, uri).apply {
            if (subject.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, subject)
            if (body.isNotBlank()) putExtra(Intent.EXTRA_TEXT, body)
        }
        return launch(ctx, intent, "opened email draft")
    }

    fun smsDraft(ctx: Context, number: String, body: String): Outcome {
        val clean = number.filter { it.isDigit() || it == '+' }
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$clean")).apply {
            if (body.isNotBlank()) putExtra("sms_body", body)
        }
        return launch(ctx, intent, "opened SMS draft for $clean")
    }

    fun dialNumber(ctx: Context, number: String): Outcome {
        val clean = number.filter { it.isDigit() || it == '+' }
        if (clean.isEmpty()) return Outcome(false, "call requires a phone number")
        return launch(ctx, Intent(Intent.ACTION_DIAL, Uri.parse("tel:$clean")), "opened dialer for $clean")
    }

    fun whatsappNumber(ctx: Context, digits: String, message: String): Outcome {
        val url = if (message.isBlank()) "https://wa.me/$digits"
        else "https://wa.me/$digits?text=${Uri.encode(message)}"
        val wa = Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage("com.whatsapp")
        val res = launch(ctx, wa, "opened WhatsApp chat for $digits")
        return if (res.ok) res else launch(ctx, Intent(Intent.ACTION_VIEW, Uri.parse(url)), "opened WhatsApp chat for $digits")
    }

    /** Launches an app's native Android ACTION_SEARCH activity when exported (Freedive AppSearch parity!). */
    fun nativeAppSearch(ctx: Context, comp: ComponentName, query: String): Boolean {
        val search = Intent(Intent.ACTION_SEARCH)
            .setPackage(comp.packageName)
            .putExtra(SearchManager.QUERY, query)
        val info = ctx.packageManager.resolveActivity(search, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo
        if (info != null && info.packageName == comp.packageName && info.exported && info.enabled && info.permission.isNullOrEmpty()) {
            search.setClassName(info.packageName, info.name)
            return launch(ctx, search, "searched ${comp.packageName}").ok
        }
        return false
    }

    fun adjustVolume(ctx: Context, mode: String): Outcome = runCatching {
        val am = ctx.getSystemService(AudioManager::class.java) ?: return Outcome(false, "audio service unavailable")
        val m = mode.lowercase().trim()
        val dir = when {
            m in setOf("up", "louder", "increase", "higher", "ارفع", "علي") -> AudioManager.ADJUST_RAISE
            m in setOf("down", "quieter", "lower", "decrease", "وطي", "اخفض") -> AudioManager.ADJUST_LOWER
            m in setOf("mute", "silent", "كتم", "صامت") -> AudioManager.ADJUST_MUTE
            m in setOf("unmute", "فك الكتم") -> AudioManager.ADJUST_UNMUTE
            else -> return Outcome(false, "use volume up|down|mute|unmute")
        }
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI)
        Outcome(true, "volume $m")
    }.getOrElse { Outcome(false, "volume failed: ${it.message}") }

    fun calendarDraft(ctx: Context, title: String): Outcome {
        val intent = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).apply {
            putExtra(CalendarContract.Events.TITLE, title)
        }
        return launch(ctx, intent, "opened calendar event draft")
    }

    private fun launch(ctx: Context, intent: Intent, note: String): Outcome = runCatching {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(intent)
        Outcome(true, note)
    }.getOrElse { Outcome(false, "could not launch: ${it.message}") }

    private fun formatDuration(secs: Int): String = when {
        secs >= 3600 -> "${secs / 3600}h ${(secs % 3600) / 60}m"
        secs >= 60 -> "${secs / 60}m${if (secs % 60 > 0) " ${secs % 60}s" else ""}"
        else -> "${secs}s"
    }

    // ---- Bilingual Instant Teleport Matcher (0 LLM calls, ~100-350ms!) ----

    data class TeleportMatch(val cmdLine: String, val completesTask: Boolean)

    private val settingsAliases = mapOf(
        "wifi" to "wifi", "wi fi" to "wifi", "الواي فاي" to "wifi", "واي فاي" to "wifi", "النت" to "wifi", "الانترنت" to "wifi",
        "bluetooth" to "bluetooth", "بلوتوث" to "bluetooth", "البلوتوث" to "bluetooth",
        "display" to "display", "screen" to "display", "الشاشه" to "display", "العرض" to "display", "السطوع" to "display",
        "sound" to "sound", "audio" to "sound", "volume" to "sound", "الصوت" to "sound", "النغمات" to "sound",
        "battery" to "battery", "البطاريه" to "battery", "بطاريه" to "battery",
        "storage" to "storage", "التخزين" to "storage", "المساحه" to "storage",
        "apps" to "apps", "applications" to "apps", "التطبيقات" to "apps",
        "notifications" to "notifications", "الاشعارات" to "notifications",
        "location" to "location", "gps" to "location", "الموقع" to "location",
        "language" to "language", "اللغه" to "language",
        "keyboard" to "keyboard", "الكيبورد" to "keyboard", "لوحه المفاتيح" to "keyboard",
        "accessibility" to "accessibility", "امكانيه الوصول" to "accessibility",
        "about phone" to "about", "حول الهاتف" to "about", "عن الهاتف" to "about",
        "nfc" to "nfc", "date and time" to "date_time", "الوقت والتاريخ" to "date_time",
    )

    private val trailingExtra = Regex("""(?i)\b(and then|then tap|then open|then play|then click|and play|and message|and send|and tell)\b|وبعدين|وشغل|وابعت|وابعث|واكبس|واختار|وقلي|واقرأ""")

    private val mapsRx = Regex(
        """^(?:(?:open|launch|go to)\s+(?:google\s+)?maps\s+(?:and\s+)?(?:search(?:\s+for)?|find|look\s+for)\s+|""" +
            """(?:search\s+(?:google\s+)?maps\s+for|find\s+on\s+maps)\s+|""" +
            """(?:افتح|شغل)\s+(?:خرايط|خرائط)(?:\s+جوجل|\s+قوقل)?\s+(?:و\s*)?(?:ابحث|دور|فتش)\s+(?:عن|على)\s+|""" +
            """(?:دورلي|ابحثلي|ابحث)\s+(?:على|في|ب)\s*(?:خرايط|خرائط)(?:\s+جوجل)?\s+(?:عن|على)\s+)(.+)$"""
    )
    private val navRx = Regex(
        """^(?:navigate\s+to|directions\s+to|take\s+me\s+to|وديني\s+على|وصلني\s+على|خذني\s+على|طريق\s+)(.+)$"""
    )
    private val ytRx = Regex(
        """^(?:(?:open|launch)\s+youtube\s+(?:and\s+)?(?:search(?:\s+for)?|look\s+for|find)\s+|""" +
            """search\s+youtube\s+for\s+|""" +
            """(?:افتح|شغل)\s+(?:يوتيوب|اليوتيوب)\s+(?:و\s*)?(?:ابحث|دور|فتش)\s+(?:عن|على)\s+|""" +
            """(?:ابحث|دور)\s+(?:على|في|ب)\s*(?:يوتيوب|اليوتيوب)\s+(?:عن|على)\s+)(.+)$"""
    )
    private val playRx = Regex(
        """^(?:(?:open|launch)\s+(?:google\s+)?play(?:\s+store)?\s+(?:and\s+)?(?:search(?:\s+for)?|find)\s+|""" +
            """search\s+play(?:\s+store)?\s+for\s+|""" +
            """(?:افتح|شغل)\s+(?:بلاي\s*ستور|المتجر|جوجل\s+بلاي)\s+(?:و\s*)?(?:ابحث|دور)\s+(?:عن|على)\s+)(.+)$"""
    )
    private val googleRx = Regex(
        """^(?:(?:open|launch)\s+(?:google\s+)?chrome\s+(?:and\s+)?(?:search(?:\s+for)?|google|look\s+up)\s+|""" +
            """(?:google|search\s+google\s+for|search\s+for)\s+|""" +
            """(?:افتح|شغل)\s+(?:كروم|جوجل\s+كروم|جوجل)\s+(?:و\s*)?(?:ابحث|دور|فتش)\s+(?:عن|على)\s+)(.+)$"""
    )
    private val timerRx = Regex(
        """^(?:set\s+(?:a\s+)?timer\s+(?:for\s+)?|start\s+(?:a\s+)?timer\s+(?:for\s+)?|timer\s+(?:for\s+)?|""" +
            """(?:حط|اعمل|شغل|اضبط)\s+(?:مؤقت|تايمر)\s+(?:لمده\s+|ل\s*)?|مؤقت\s+)(\d+)\s*(seconds?|secs?|s|minutes?|mins?|m|hours?|hrs?|h|ثانيه|ثواني|دقيقه|دقايق|دقائق|ساعه|ساعات)$"""
    )
    private val settingsRx = Regex(
        """^(?:open|go\s+to|show)\s+(.+?)\s+settings$|^(?:open|go\s+to)\s+settings\s+(.+)$|""" +
            """^(?:افتح|فوت\s+على|روح\s+على)\s+(?:اعدادات|ضبط)\s+(.+)$"""
    )

    fun matchInstant(rawText: String): TeleportMatch? {
        val norm = Words.norm(LocalTools.arabicDigitsToLatin(rawText))
        val hasExtra = trailingExtra.containsMatchIn(norm)

        settingsRx.matchEntire(norm)?.let { m ->
            val key = (m.groupValues[1].ifEmpty { m.groupValues[2] }.ifEmpty { m.groupValues[3] }).trim()
            settingsAliases[key]?.let { page -> return TeleportMatch("settings \"$page\"", true) }
        }
        timerRx.matchEntire(norm)?.let { m ->
            val n = m.groupValues[1].toIntOrNull() ?: return null
            val unit = m.groupValues[2]
            val mult = when {
                unit.startsWith("h") || unit.startsWith("ساع") -> 3600
                unit.startsWith("m") || unit.startsWith("دق") -> 60
                else -> 1
            }
            return TeleportMatch("timer ${n * mult}", true)
        }
        mapsRx.matchEntire(norm)?.let { m ->
            val q = m.groupValues[1].trim()
            if (q.isNotEmpty() && !hasExtra) return TeleportMatch("maps ${Observation.quote(q)}", true)
        }
        navRx.matchEntire(norm)?.let { m ->
            val q = m.groupValues[1].trim()
            if (q.length >= 2 && !hasExtra) return TeleportMatch("navigate ${Observation.quote(q)}", true)
        }
        ytRx.matchEntire(norm)?.let { m ->
            val q = m.groupValues[1].trim()
            if (q.isNotEmpty() && !hasExtra) return TeleportMatch("yt ${Observation.quote(q)}", true)
        }
        playRx.matchEntire(norm)?.let { m ->
            val q = m.groupValues[1].trim()
            if (q.isNotEmpty() && !hasExtra) return TeleportMatch("playstore ${Observation.quote(q)}", true)
        }
        googleRx.matchEntire(norm)?.let { m ->
            val q = m.groupValues[1].trim()
            if (q.isNotEmpty() && !hasExtra) return TeleportMatch("websearch ${Observation.quote(q)}", true)
        }
        return null
    }
}
