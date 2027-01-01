package app.phonedive

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Environment
import android.os.StatFs
import java.text.DecimalFormat
import java.time.ZonedDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/**
 * Zero-LLM, 0ms offline phone tools (inspired by Freedive's Calculations/Conversions/WorldClock/DeviceAnswers)
 * with full Arabic + English support.
 */
object LocalTools {
    private val fmt = DecimalFormat("#,##0.####")

    fun arabicDigitsToLatin(s: String): String {
        val sb = StringBuilder(s.length)
        for (c in s) {
            sb.append(when (c) {
                in '٠'..'٩' -> ('0'.code + (c.code - '٠'.code)).toChar()
                in '۰'..'۹' -> ('0'.code + (c.code - '۰'.code)).toChar()
                '×', '✕' -> '*'
                '÷' -> '/'
                '،' -> ','
                else -> c
            })
        }
        return sb.toString()
    }

    /** 0ms deterministic snapshot of battery, storage, local date/time, and active app for Live & turn-based tools. */
    fun deviceSummary(ctx: Context, activeApp: String): String {
        val bm = ctx.getSystemService(BatteryManager::class.java)
        val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        val intent = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val now = ZonedDateTime.now().format(DateTimeFormatter.ofPattern("h:mm a, EEEE d MMM yyyy", Locale.US))
        val st = StatFs(Environment.getDataDirectory().path)
        val freeGb = st.availableBytes / (1024.0 * 1024.0 * 1024.0)
        val totalGb = st.totalBytes / (1024.0 * 1024.0 * 1024.0)
        return "Time: $now | Battery: $pct%${if (charging) " (charging)" else ""} | Storage: ${"%.1f".format(Locale.US, freeGb)} GB free / ${"%.0f".format(Locale.US, totalGb)} GB | App: $activeApp"
    }

    /** Returns an instant local answer if the request is math, unit conversion, world time, or device status. */
    fun answer(ctx: Context, raw: String): String? {
        val text = arabicDigitsToLatin(raw).trim()
        val ar = when (Prefs(ctx).languageMode) {
            "ar" -> true
            "en" -> false
            else -> Words.hasArabic(raw)
        }
        val res = Strings.of(ctx, ar)
        deviceStatus(ctx, res, text, ar)?.let { return it }
        worldTime(res, text)?.let { return it }
        unitConvert(text, ar)?.let { return it }
        calculate(text)?.let { return it }
        return null
    }

    // ---- Device Status (Battery, Storage, Local Time/Date) ----

    private fun deviceStatus(ctx: Context, res: Context, text: String, ar: Boolean): String? {
        val n = Words.norm(text)
        if (n in setOf("battery", "battery level", "how much battery", "how much battery is left", "البطاريه", "كم البطاريه", "قديش البطاريه", "شحن البطاريه")) {
            val bm = ctx.getSystemService(BatteryManager::class.java)
            val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            val intent = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
            return res.getString(
                if (charging) R.string.local_battery_charging_fmt else R.string.local_battery_fmt,
                pct,
            )
        }
        if (n in setOf("storage", "free storage", "how much storage is left", "المساحه", "التخزين", "كم ضايل مساحه", "قديش المساحه")) {
            val st = StatFs(Environment.getDataDirectory().path)
            val freeGb = st.availableBytes / (1024.0 * 1024.0 * 1024.0)
            val totalGb = st.totalBytes / (1024.0 * 1024.0 * 1024.0)
            return res.getString(R.string.local_storage_fmt, freeGb, totalGb)
        }
        if (n in setOf("what time is it", "time", "current time", "الساعه كم", "قديش الساعه", "كم الساعه")) {
            val now = ZonedDateTime.now()
            val t = now.format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))
            return res.getString(R.string.local_time_fmt, t)
        }
        if (n in setOf("what day is it", "what is the date", "today s date", "اليوم شو", "كم التاريخ", "شو التاريخ اليوم")) {
            val now = ZonedDateTime.now()
            val d = now.format(DateTimeFormatter.ofPattern("EEEE, d MMM yyyy", if (ar) Locale.forLanguageTag("ar") else Locale.US))
            return d
        }
        return null
    }

    // ---- World Clock ----

    private val cities = mapOf(
        "amman" to "Asia/Amman", "عمان" to "Asia/Amman", "الاردن" to "Asia/Amman",
        "dubai" to "Asia/Dubai", "دبي" to "Asia/Dubai", "الامارات" to "Asia/Dubai",
        "riyadh" to "Asia/Riyadh", "الرياض" to "Asia/Riyadh", "السعوديه" to "Asia/Riyadh",
        "cairo" to "Africa/Cairo", "القاهره" to "Africa/Cairo", "مصر" to "Africa/Cairo",
        "doha" to "Asia/Qatar", "الدوحه" to "Asia/Qatar",
        "kuwait" to "Asia/Kuwait", "الكويت" to "Asia/Kuwait",
        "beirut" to "Asia/Beirut", "بيروت" to "Asia/Beirut",
        "istanbul" to "Europe/Istanbul", "اسطنبول" to "Europe/Istanbul",
        "london" to "Europe/London", "لندن" to "Europe/London",
        "paris" to "Europe/Paris", "باريس" to "Europe/Paris",
        "berlin" to "Europe/Berlin", "برلين" to "Europe/Berlin",
        "new york" to "America/New_York", "نيويورك" to "America/New_York",
        "san francisco" to "America/Los_Angeles", "سان فرانسيسكو" to "America/Los_Angeles",
        "los angeles" to "America/Los_Angeles", "لوس انجلوس" to "America/Los_Angeles",
        "tokyo" to "Asia/Tokyo", "طوكيو" to "Asia/Tokyo",
        "singapore" to "Asia/Singapore", "سنغافوره" to "Asia/Singapore",
        "sydney" to "Australia/Sydney", "سيدني" to "Australia/Sydney",
        "utc" to "UTC", "gmt" to "UTC",
    )

    private val timeInRx = Regex("""^(?:what(?:'s| is) the time in|time in|كم الساعه في|قديش الساعه في|الساعه في|الوقت في)\s+(.+?)\??$""")

    private fun worldTime(res: Context, text: String): String? {
        val m = timeInRx.matchEntire(Words.norm(text)) ?: return null
        val city = m.groupValues[1].trim()
        val zoneId = cities[city] ?: return null
        val z = ZonedDateTime.now(ZoneId.of(zoneId))
        val time = z.format(DateTimeFormatter.ofPattern("HH:mm (h:mm a), EEE d MMM", Locale.US))
        return res.getString(R.string.local_world_time_fmt, city.replaceFirstChar { it.uppercase() }, time)
    }

    // ---- Unit Conversions ----

    private val convRx = Regex("""^(?:convert\s+|حول\s+)?(-?\d+(?:\.\d+)?)\s*([a-zA-Z°]+)\s+(?:to|in|الى|ل)\s+([a-zA-Z°]+)$""", RegexOption.IGNORE_CASE)

    private val toMeters = mapOf("mm" to 0.001, "cm" to 0.01, "m" to 1.0, "km" to 1000.0, "in" to 0.0254, "inch" to 0.0254, "ft" to 0.3048, "yd" to 0.9144, "mi" to 1609.344, "mile" to 1609.344, "miles" to 1609.344)
    private val toGrams = mapOf("mg" to 0.001, "g" to 1.0, "kg" to 1000.0, "oz" to 28.349523125, "lb" to 453.59237, "lbs" to 453.59237)
    private val toBytes = mapOf("b" to 1.0, "kb" to 1e3, "mb" to 1e6, "gb" to 1e9, "tb" to 1e12, "kib" to 1024.0, "mib" to 1048576.0, "gib" to 1073741824.0)
    private val toMps = mapOf("mps" to 1.0, "kmh" to 1.0 / 3.6, "kph" to 1.0 / 3.6, "mph" to 0.44704)

    private fun unitConvert(text: String, ar: Boolean): String? {
        val m = convRx.matchEntire(text.trim()) ?: return null
        val v = m.groupValues[1].toDoubleOrNull() ?: return null
        val u1 = m.groupValues[2].lowercase().removePrefix("°")
        val u2 = m.groupValues[3].lowercase().removePrefix("°")
        val out: Double? = when {
            u1 in listOf("c", "celsius") && u2 in listOf("f", "fahrenheit") -> v * 9.0 / 5.0 + 32.0
            u1 in listOf("f", "fahrenheit") && u2 in listOf("c", "celsius") -> (v - 32.0) * 5.0 / 9.0
            u1 in toMeters && u2 in toMeters -> v * toMeters[u1]!! / toMeters[u2]!!
            u1 in toGrams && u2 in toGrams -> v * toGrams[u1]!! / toGrams[u2]!!
            u1 in toBytes && u2 in toBytes -> v * toBytes[u1]!! / toBytes[u2]!!
            u1 in toMps && u2 in toMps -> v * toMps[u1]!! / toMps[u2]!!
            else -> null
        }
        return out?.let { "${fmt.format(v)} $u1 = ${fmt.format(it)} $u2" }
    }

    // ---- Safe Recursive-Descent Arithmetic ----

    private val pctRx = Regex("""^(?:what(?:'s| is)\s+|كم\s+)?(\d+(?:\.\d+)?)\s*%\s*(?:of|من)\s*(\d+(?:\.\d+)?)\??$""", RegexOption.IGNORE_CASE)
    private val calcPrefix = Regex("""^(?:what(?:'s| is)|calculate|calc|احسب|كم)\s+""", RegexOption.IGNORE_CASE)

    fun calculate(raw: String): String? {
        val clean = arabicDigitsToLatin(raw).trim().trimEnd('?', '؟')
        pctRx.matchEntire(clean)?.let { m ->
            val a = m.groupValues[1].toDoubleOrNull() ?: return null
            val b = m.groupValues[2].toDoubleOrNull() ?: return null
            return "${fmt.format(a)}% of ${fmt.format(b)} = ${fmt.format(a * b / 100.0)}"
        }
        val expr = clean.replace(calcPrefix, "").replace(" ", "")
        if (expr.length < 3 || !expr.any { it in "+-*/" }) return null
        if (!expr.all { it in "0123456789.+-*/()" }) return null
        val value = runCatching { Parser(expr).parse() }.getOrNull() ?: return null
        if (!value.isFinite() || abs(value) > 1e15) return null
        return "= ${fmt.format(value)}"
    }

    private class Parser(private val s: String) {
        private var p = 0
        fun parse(): Double {
            val v = expr()
            if (p != s.length) error("trailing")
            return v
        }
        private fun expr(): Double {
            var v = term()
            while (p < s.length && (s[p] == '+' || s[p] == '-')) {
                val op = s[p++]
                val r = term()
                v = if (op == '+') v + r else v - r
            }
            return v
        }
        private fun term(): Double {
            var v = factor()
            while (p < s.length && (s[p] == '*' || s[p] == '/')) {
                val op = s[p++]
                val r = factor()
                if (op == '/' && r == 0.0) error("div0")
                v = if (op == '*') v * r else v / r
            }
            return v
        }
        private fun factor(): Double {
            if (p < s.length && s[p] == '-') { p++; return -factor() }
            if (p < s.length && s[p] == '(') {
                p++
                val v = expr()
                if (p >= s.length || s[p] != ')') error("paren")
                p++
                return v
            }
            val start = p
            while (p < s.length && (s[p].isDigit() || s[p] == '.')) p++
            if (p == start) error("num")
            return s.substring(start, p).toDouble()
        }
    }
}
