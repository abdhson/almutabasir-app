package app.phonedive

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock

/** Finds an installed app by the name the user or the model says, in English or Arabic. */
class Apps(private val context: Context) {
    @Volatile private var cache: List<Triple<String, String, ComponentName>> = emptyList() // (normLabel, rawLabel, component)
    @Volatile private var labelCache: List<String> = emptyList()
    @Volatile private var loadedAt = 0L
    @Volatile private var loading = false

    private val arabic = mapOf(
        "واتساب" to "whatsapp", "واتس" to "whatsapp", "الواتس" to "whatsapp", "الواتساب" to "whatsapp",
        "يوتيوب" to "youtube", "اليوتيوب" to "youtube", "يوتيوب ميوزك" to "yt music", "youtube music" to "yt music",
        "انستغرام" to "instagram", "انستقرام" to "instagram",
        "انستا" to "instagram", "الانستا" to "instagram", "كروم" to "chrome", "جوجل كروم" to "chrome",
        "جوجل" to "google", "قوقل" to "google", "الخرائط" to "maps", "خرائط" to "maps", "خرائط جوجل" to "maps",
        "الكاميرا" to "camera", "كاميرا" to "camera", "الاعدادات" to "settings", "اعدادات" to "settings",
        "الرسائل" to "messages", "رسائل" to "messages", "تيليجرام" to "telegram", "تلجرام" to "telegram",
        "تيلجرام" to "telegram", "فيسبوك" to "facebook", "الفيس" to "facebook", "تيك توك" to "tiktok",
        "تيكتوك" to "tiktok", "سبوتيفاي" to "spotify", "جيميل" to "gmail", "الجيميل" to "gmail",
        "الساعه" to "clock", "التقويم" to "calendar", "الصور" to "photos", "المعرض" to "gallery",
        "الاستوديو" to "gallery", "جهات الاتصال" to "contacts", "الاسماء" to "contacts", "الهاتف" to "phone",
        "التلفون" to "phone", "تويتر" to "x", "اكس" to "x", "شات جي بي تي" to "chatgpt", "تشات جي بي تي" to "chatgpt",
        "كلود" to "claude", "الحاسبه" to "calculator", "الاله الحاسبه" to "calculator", "سناب" to "snapchat",
        "سناب شات" to "snapchat", "نتفلكس" to "netflix", "ديب سيك" to "deepseek", "جيمناي" to "gemini",
        "الملفات" to "files", "ملفات" to "files", "المتجر" to "play store", "بلاي ستور" to "play store",
        "جوجل بلاي" to "play store", "قوقل بلاي" to "play store", "متجر بلاي" to "play store", "متجر جوجل" to "play store",
        "لينكدان" to "linkedin", "لينكد ان" to "linkedin", "ثريدز" to "threads", "تيمز" to "teams", "زووم" to "zoom",
        // Popular MENA / Jordan / Gulf & travel/delivery/finance apps
        "المسافر" to "almosafer", "مسافر" to "almosafer", "ال مسافر" to "almosafer",
        "طلبات" to "talabat", "كريم" to "careem", "اوبر" to "uber", "ان درايف" to "indrive", "اندرايف" to "indrive",
        "جاهز" to "jahez", "نون" to "noon", "هنقرستيشن" to "hungerstation", "هنجرستيشن" to "hungerstation",
        "امازون" to "amazon", "بوكينج" to "booking", "بوكينق" to "booking", "بوكنج" to "booking",
        "اير بي ان بي" to "airbnb", "تمارا" to "tamara", "تابي" to "tabby", "ويز" to "waze",
        "طيران الامارات" to "emirates", "الامارات" to "emirates", "الملكيه" to "royal jordanian", "الملكيه الاردنيه" to "royal jordanian",
        "طيران ناس" to "flynas", "فلاي ناس" to "flynas", "الخطوط السعوديه" to "saudia", "ارامكس" to "aramex",
        "زين" to "zain", "اورانج" to "orange", "اورنج" to "orange", "امنيه" to "umniah",
        "البنك العربي" to "arab bank", "بنك الاتحاد" to "etihad", "الراجحي" to "alrajhi",
        "توكلنا" to "tawakkalna", "ابشر" to "absher", "سند" to "sanad", "السوق المفتوح" to "opensooq",
        "اس تي سي" to "stc", "اس تي سي باي" to "stc pay", "انستاباي" to "instapay",
    )

    /** Loading all app labels takes about 400 ms, so it happens on a background thread. */
    fun preload() {
        if (loading) return
        loading = true
        Thread { runCatching { load() }; loading = false }.start()
    }

    private fun load(): List<Triple<String, String, ComponentName>> {
        val pm = context.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val labels = ArrayList<String>()
        val fresh = pm.queryIntentActivities(main, 0).map {
            val label = it.loadLabel(pm).toString().trim()
            if (label.length in 2..30 && label.any { c -> c in 'A'..'Z' || c in 'a'..'z' }) labels += label
            Triple(Words.norm(label), label, ComponentName(it.activityInfo.packageName, it.activityInfo.name))
        }
        labelCache = labels.distinct()
        cache = fresh
        loadedAt = SystemClock.uptimeMillis()
        return fresh
    }

    /** App names in Latin letters, as the launcher shows them. For the speech vocabulary. */
    fun labels(): List<String> = labelCache

    /** The cached list at once; a stale list refreshes in the background for the next request. */
    private fun list(): List<Triple<String, String, ComponentName>> {
        if (cache.isEmpty()) return load()
        if (SystemClock.uptimeMillis() - loadedAt > 120_000) preload()
        return cache
    }

    /** Phonetic skeleton normalizing Arabic-to-English transliteration differences (o/u, i/e, k/c/q, ph/f, spaces). */
    fun phoneticKey(raw: String): String = BilingualAppMatch.phoneticKey(raw)

    fun editDistance(a: String, b: String): Int = BilingualAppMatch.editDistance(a, b)

    /** Returns all distinct installed launcher app labels (sorted) for LLM fallback when a query has no direct match. */
    fun allLabels(limit: Int = 80): List<String> =
        list().map { it.second }.distinct().sorted().take(limit)

    fun find(name: String): ComponentName? {
        val cleaned = BilingualAppMatch.stripWrappers(Words.norm(name))
        if (cleaned.isEmpty()) return null
        val q = arabic[cleaned] ?: cleaned
        val qCompact = q.replace(" ", "")
        val apps = list()
        apps.firstOrNull { it.first == q }?.let { return it.third }
        apps.firstOrNull { it.first.replace(" ", "") == qCompact }?.let { return it.third }
        apps.firstOrNull { it.first.startsWith(q) }?.let { return it.third }
        if (q.length >= 3) apps.firstOrNull { it.first.contains(q) }?.let { return it.third }
        // Check normalized package name (e.g. "youtube music" -> com.google.android.apps.youtube.music) BEFORE loose single-word substring match.
        if (qCompact.length >= 3) {
            apps.firstOrNull { it.third.packageName.lowercase().replace(".", "").contains(qCompact) }?.let { return it.third }
        }
        if (q.length >= 4) apps.firstOrNull { it.first.length >= 4 && q.contains(it.first) }?.let { return it.third }

        // General Arabic<->English consonant-skeleton + concept-word + token-overlap match
        // (e.g. "بن العميد" -> "Al Ameed Coffee", "قهوة ديمتريز" -> "Dimitri's Coffee", "المسافر" -> "Almosafer").
        BilingualAppMatch.bestMatch(q, apps.map { it.second to it.third })?.let { return it }

        // Whole-string Latin phonetic + Levenshtein fallback (e.g., "Almusafer" / "Al Mosafer" -> "Almosafer")
        val pq = phoneticKey(q)
        if (pq.length >= 4) {
            apps.firstOrNull { phoneticKey(it.first) == pq }?.let { return it.third }
            val maxDist = if (pq.length >= 7) 2 else 1
            var best: Pair<Int, ComponentName>? = null
            for (app in apps) {
                val pa = phoneticKey(app.first)
                if (pa.length < 4) continue
                val d = editDistance(pq, pa)
                if (d <= maxDist && (best == null || d < best.first)) {
                    best = d to app.third
                }
            }
            if (best != null) return best.second
        }
        return null
    }

    /** Returns closest installed app display labels for `list_apps` tool & `open` failure suggestions. */
    fun search(query: String, limit: Int = 15): List<String> {
        val apps = list()
        val cleaned = BilingualAppMatch.stripWrappers(Words.norm(query))
        if (cleaned.isEmpty()) return apps.map { it.second }.distinct().sorted().take(limit)
        val q = arabic[cleaned] ?: cleaned
        val pq = phoneticKey(q)
        val qCompact = q.replace(" ", "")
        val scored = ArrayList<Pair<Int, String>>()
        for ((norm, raw, comp) in apps) {
            val pNorm = phoneticKey(norm)
            val bi = BilingualAppMatch.scorePair(q, raw)
            val score = when {
                norm == q || norm.replace(" ", "") == qCompact -> 0
                norm.startsWith(q) || norm.contains(q) || comp.packageName.lowercase().contains(qCompact) -> 1
                bi.isConfident -> 2 - minOf(1, bi.distinctiveMatches / 2)
                pq.length >= 3 && pNorm == pq -> 2
                bi.totalPoints >= 2 -> 3
                pq.length >= 3 && pNorm.length >= 3 -> {
                    val d = editDistance(pq, pNorm)
                    if (d <= 3) 4 + d else if (bi.totalPoints >= 1) 8 else continue
                }
                bi.totalPoints >= 1 -> 8
                else -> continue
            }
            scored += score to raw
        }
        return scored.sortedWith(compareBy({ it.first }, { it.second })).map { it.second }.distinct().take(limit)
    }

    /** Formats a rich `list_apps` tool response, falling back to ALL installed apps when query has 0 direct hits. */
    fun formatListResponse(query: String, limit: Int = 25): String {
        val matches = search(query, limit = limit)
        if (matches.isNotEmpty()) {
            return "Installed apps: ${matches.joinToString(", ")}. Use `open \"ExactName\"`."
        }
        val all = allLabels(limit = 80)
        return if (all.isEmpty()) "No installed apps found."
        else "No direct match for \"$query\". All installed apps (${all.size}): ${all.joinToString(", ")}. Pick the right app and call `open \"ExactName\"`."
    }

    fun launch(component: ComponentName): Boolean = runCatching {
        context.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(component)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
    }.isSuccess
}

/** Commands that need no model: they run in a few milliseconds. */
object Instant {
    private val phrases: Map<String, String> = buildMap {
        for (p in listOf("back", "go back", "ارجع", "رجوع", "ارجع لورا", "لورا", "ورا", "رجعني")) put(p, "back")
        for (p in listOf("home", "go home", "home screen", "الرئيسيه", "الشاشه الرئيسيه", "عالرئيسيه", "روح عالرئيسيه", "هوم"))
            put(p, "home")
        for (p in listOf("recent apps", "recents", "التطبيقات الاخيره", "البرامج المفتوحه")) put(p, "recents")
        for (p in listOf("notifications", "show notifications", "الاشعارات", "افتح الاشعارات", "نزل الاشعارات"))
            put(p, "notifications")
        for (p in listOf("quick settings", "الاعدادات السريعه")) put(p, "quicksettings")
        for (p in listOf(
            "screenshot", "screen shot", "take screenshot", "take a screenshot",
            "capture screen", "capture the screen",
            "لقطه شاشه", "خذ لقطه شاشه", "صور الشاشه", "صورلي الشاشه",
            "سكرين شوت", "خذ سكرين شوت", "اعمل سكرين شوت",
        )) put(p, "screenshot")
        for (p in listOf("scroll down", "down", "go down", "انزل", "نزل", "لتحت", "انزل لتحت", "نزل لتحت", "سكرول لتحت"))
            put(p, "scroll down")
        for (p in listOf("scroll up", "up", "go up", "اطلع", "طلع", "لفوق", "اطلع لفوق", "طلع لفوق", "سكرول لفوق"))
            put(p, "scroll up")
        for (p in listOf("scroll right", "يمين")) put(p, "scroll right")
        for (p in listOf("scroll left", "يسار", "شمال")) put(p, "scroll left")
        for (p in listOf("enter", "search", "ابحث", "انتر")) put(p, "enter")
        for (p in listOf("clear", "clear drawings", "امسح الرسم", "شيل الرسم")) put(p, "clear")
    }
    private val repeat = setOf("again", "more", "a little more", "keep going", "كمان", "كمان مره", "زيد", "كمان شوي", "بعد")
    private val openPrefix = Regex("^(?:open|launch|start|افتح|افتحلي|افتح لي|شغل|شغللي|فوت على|روح على|ادخل على)\\s+(.+)$")

    private val leading = Regex("^(?:open|launch|go to|افتح|افتحلي|شغل|فوت على|روح على|ادخل على)\\s+(.+?)\\s+(?:and then|and|then|و بعدين|وبعدين|بعدين|و)\\s+.+$")
    private val leadingWa = Regex("^(?:افتح|افتحلي|شغل|فوت على|روح على|ادخل على)\\s+(\\S+(?:\\s\\S+)??)\\s+و\\S+.*$")

    /** "Open WhatsApp and message Sami": the app to open before the model plans the rest. */
    fun leadingOpen(text: String, apps: Apps): String? {
        val t = Words.norm(text)
        for (r in listOf(leading, leadingWa)) {
            val raw = r.matchEntire(t)?.groupValues?.get(1) ?: continue
            val name = BilingualAppMatch.stripWrappers(raw)
            if (name.split(' ').size <= 4 && apps.find(name) != null) return name
        }
        return null
    }

    /** Returns command lines, or null when the request needs the model. */
    fun match(text: String, lastScroll: String?, apps: Apps): List<String>? {
        val t = Words.norm(text)
        phrases[t]?.let { return listOf(it) }
        if (t in repeat && lastScroll != null) return listOf(lastScroll)
        openPrefix.matchEntire(t)?.let { m ->
            val name = BilingualAppMatch.stripWrappers(m.groupValues[1])
            if (name.split(' ').size <= 4 && apps.find(name) != null) return listOf("open ${Observation.quote(name)}")
        }
        return null
    }
}

/**
 * General Arabic <-> English app-name matcher:
 * 1. Strips Arabic/English app wrappers ("تطبيق", "برنامج", "ابلكيشن", "app").
 * 2. Maps BOTH Arabic and English words into a shared consonant skeleton with vowel-start marker 'A'
 *    so "العميد" ("lAmd"/"Amd") matches "Al Ameed" ("lAmd"/"Amd"), "شاورمر" ("xrmr") matches "Shawarmer",
 *    "ديمتريز" ("dmtrs") matches "Dimitri's", and "عميد" ("Amd") never collides with "Media" ("md").
 * 3. Expands common Arabic category & regional words ("بن"/"قهوه" -> coffee/cafe, "بنك" -> bank, "الاردن" -> jordan)
 *    with order-independent token scoring while preventing generic category words alone from false-matching.
 */
object BilingualAppMatch {
    data class MatchScore(
        val totalPoints: Int,
        val distinctiveMatches: Int,
        val distinctiveTotal: Int,
        val matchedQueryTokens: Int,
        val totalQueryTokens: Int,
        val appTokenCount: Int,
    ) {
        val isConfident: Boolean get() {
            if (totalQueryTokens == 0) return false
            if (distinctiveTotal == 0) return false
            if (distinctiveMatches == 0) return false
            val distinctRatio = distinctiveMatches.toDouble() / distinctiveTotal.toDouble()
            return distinctRatio >= 0.65 && totalPoints >= 3
        }
    }

    private val wrappersPrefix = listOf("تطبيق ", "برنامج ", "ابلكيشن ", "اب ", "the ", "app ", "application ")
    private val wrappersSuffix = listOf(" تطبيق", " برنامج", " app", " application")
    private val stopTokens = setOf("of", "the", "for", "and", "in", "by", "my", "on", "to", "في", "من", "على")

    // Generic category words: boost a match when paired with a distinctive brand word,
    // but NEVER auto-launch an app on their own when a distinctive brand token failed to match.
    private val categorySynonyms: Map<String, Set<String>> = mapOf(
        "بن" to setOf("coffee", "cafe", "roastery", "beans"),
        "قهوه" to setOf("coffee", "cafe", "roastery"),
        "كوفي" to setOf("coffee", "cafe"),
        "كافيه" to setOf("cafe", "coffee"),
        "بنك" to setOf("bank", "banking"),
        "مصرف" to setOf("bank", "banking"),
        "طيران" to setOf("airlines", "airways", "air", "fly", "flights"),
        "خطوط" to setOf("airlines", "airways", "air"),
        "توصيل" to setOf("delivery", "express"),
        "مطعم" to setOf("restaurant", "food", "eat"),
        "مطاعم" to setOf("restaurant", "food", "eat"),
        "صيدليه" to setOf("pharmacy", "med", "pharma"),
        "سوق" to setOf("market", "store", "shop", "sooq", "souq", "mall"),
        "متجر" to setOf("store", "shop", "market", "mall"),
        "كاش" to setOf("cash", "pay", "wallet"),
        "باي" to setOf("pay", "wallet"),
        "محفظه" to setOf("wallet", "pay"),
        "دفع" to setOf("pay", "payment"),
        "موبايل" to setOf("mobile"),
        "جوال" to setOf("mobile"),
        "بزنس" to setOf("business"),
        "اعمال" to setOf("business"),
        "سفر" to setOf("travel", "flights", "trip"),
        "رحلات" to setOf("flights", "travel", "trip"),
        "اخبار" to setOf("news"),
        "طقس" to setOf("weather"),
        "رياضه" to setOf("sports", "sport"),
        "كوره" to setOf("football", "soccer", "sport"),
        "سياره" to setOf("car", "ride", "drive"),
        "تاكسي" to setOf("taxi", "ride", "cab"),
        "صحه" to setOf("health", "medical"),
        "طبي" to setOf("medical", "clinic", "health"),
        "بيت" to setOf("house", "home", "beit"),
        "البيت" to setOf("house", "home", "beit"),
        "ماء" to setOf("water"),
        "مياه" to setOf("water"),
        "قران" to setOf("quran"),
        "القران" to setOf("quran"),
        "صلاه" to setOf("prayer", "salat"),
        "اذان" to setOf("athan", "azan", "prayer"),
        "coffee" to setOf("coffee", "cafe"),
        "cafe" to setOf("cafe", "coffee"),
        "bank" to setOf("bank", "banking"),
        "airlines" to setOf("airlines", "airways", "air", "fly"),
        "pharmacy" to setOf("pharmacy", "pharma"),
        "store" to setOf("store", "shop", "market"),
        "delivery" to setOf("delivery", "express"),
        "mobile" to setOf("mobile"),
        "business" to setOf("business"),
    )

    // Distinctive bilingual concepts (count as brand/proper-noun matches!)
    private val distinctiveSynonyms: Map<String, Set<String>> = mapOf(
        "اردن" to setOf("jordan", "jordanian", "jo"),
        "الاردن" to setOf("jordan", "jordanian", "jo"),
        "اردني" to setOf("jordanian", "jordan"),
        "الاردني" to setOf("jordanian", "jordan"),
        "اردنيه" to setOf("jordanian", "jordan"),
        "الاردنيه" to setOf("jordanian", "jordan"),
        "سعودي" to setOf("saudi", "saudia", "ksa"),
        "السعودي" to setOf("saudi", "saudia", "ksa"),
        "السعوديه" to setOf("saudia", "saudi", "ksa"),
        "امارات" to setOf("emirates", "uae"),
        "الامارات" to setOf("emirates", "uae"),
        "عربي" to setOf("arab", "arabi", "arabic"),
        "العربي" to setOf("arab", "arabi", "arabic"),
        "العربيه" to setOf("arab", "arabic", "arabi"),
        "اسلامي" to setOf("islamic"),
        "الاسلامي" to setOf("islamic"),
        "الاسلاميه" to setOf("islamic"),
        "ملكي" to setOf("royal"),
        "الملكيه" to setOf("royal"),
        "وطني" to setOf("national", "watani"),
        "الوطني" to setOf("national", "watani"),
        "تجاري" to setOf("commercial", "tijari"),
        "التجاري" to setOf("commercial", "tijari"),
        "اسكان" to setOf("housing", "iskan"),
        "الاسكان" to setOf("housing", "iskan"),
        "اتحاد" to setOf("etihad", "union"),
        "الاتحاد" to setOf("etihad", "union"),
        "مفتوح" to setOf("open"),
        "المفتوح" to setOf("open"),
        "السوق" to setOf("sooq", "souq", "market"),
    )

    fun stripWrappers(norm: String): String {
        var s = norm.trim()
        var changed = true
        while (changed) {
            changed = false
            for (p in wrappersPrefix) {
                if (s.startsWith(p)) { s = s.removePrefix(p).trim(); changed = true }
            }
            for (suf in wrappersSuffix) {
                if (s.endsWith(suf)) { s = s.removeSuffix(suf).trim(); changed = true }
            }
        }
        return s
    }

    fun phoneticKey(raw: String): String {
        val s = Words.norm(raw)
            .replace("ph", "f")
            .replace(" ", "")
            .replace("-", "")
            .replace("_", "")
        val sb = StringBuilder(s.length)
        var prev = '\u0000'
        for (ch in s) {
            val m = when (ch) {
                'u' -> 'o'
                'e', 'y' -> 'i'
                'c', 'q' -> 'k'
                'z' -> 's'
                else -> ch
            }
            if (m != prev) {
                sb.append(m)
                prev = m
            }
        }
        return sb.toString()
    }

    fun editDistance(a: String, b: String): Int {
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(prev[j] + 1, curr[j - 1] + 1, prev[j - 1] + cost)
            }
            val tmp = prev; prev = curr; curr = tmp
        }
        return prev[b.length]
    }

    /** Consonant skeleton shared across Arabic and Latin scripts, preserving vowel-initial words via 'A'. */
    fun skeleton(rawWord: String): String {
        val w = Words.norm(rawWord).replace(" ", "")
        if (w.isEmpty()) return ""
        val pre = if (Words.hasArabic(w)) w else w
            .replace("tion", "xn")
            .replace("sion", "xn")
            .replace("sh", "x")
            .replace("ch", "x")
            .replace("kh", "k")
            .replace("gh", "j")
            .replace("ph", "f")
            .replace("th", "t")
            .replace("ck", "k")
            .replace("qu", "k")
            .replace("wh", "w")
        // Collapse adjacent duplicate letters BEFORE dropping vowels (so "Noon" -> "non" -> "nn", "Dukkan" -> "dukan" -> "dkn").
        val dedup = StringBuilder(pre.length)
        var last = '\u0000'
        for (ch in pre) {
            if (ch != last) { dedup.append(ch); last = ch }
        }
        val d = dedup.toString()
        val sb = StringBuilder(d.length)
        val first = d.firstOrNull() ?: return ""
        if (first in "aeiouاع") sb.append('A')
        for (i in d.indices) {
            val ch = d[i]
            val isTrailingH = i == d.lastIndex && d.length >= 3 && (ch == 'h' || ch == 'ه')
            if (isTrailingH) continue
            val mapped: Char? = when (ch) {
                'ب', 'b', 'p' -> 'b'
                'ت', 'ط', 'ث', 't' -> 't'
                'ج', 'غ', 'g', 'j' -> 'j'
                'ح', 'ه', 'h' -> 'h'
                'خ', 'ك', 'ق', 'c', 'k', 'q' -> 'k'
                'د', 'ذ', 'ض', 'ظ', 'd' -> 'd'
                'ر', 'r' -> 'r'
                'ز', 'س', 'ص', 's', 'z' -> 's'
                'ش', 'x' -> 'x'
                'ف', 'f', 'v' -> 'f'
                'ل', 'l' -> 'l'
                'م', 'm' -> 'm'
                'ن', 'n' -> 'n'
                in '0'..'9' -> ch
                else -> null // vowels & glottals (a e i o u y w ا و ي ع ء)
            }
            if (mapped != null) sb.append(mapped)
        }
        return sb.toString()
    }

    private data class TokenRepr(
        val raw: String,
        val isGeneric: Boolean,
        val words: Set<String>,
        val skeletons: Set<String>,
    )

    private fun tokenizeForMatch(text: String): List<TokenRepr> {
        val rawParts = stripWrappers(Words.norm(text)).split(' ').filter { it.isNotEmpty() }
        if (rawParts.isEmpty()) return emptyList()
        // Merge possessive/plural split "'s" (e.g., "Dimitri's" -> ["dimitri", "s"] -> ["dimitris"])
        val merged = ArrayList<String>(rawParts.size)
        for (p in rawParts) {
            if (p == "s" && merged.isNotEmpty() && !Words.hasArabic(merged.last())) {
                merged[merged.lastIndex] = merged.last() + "s"
            } else {
                merged += p
            }
        }
        val out = ArrayList<TokenRepr>()
        var i = 0
        while (i < merged.size) {
            val cur = merged[i]
            if (cur in stopTokens) { i++; continue }
            // Merge "al"/"el"/"ال" + following word into one compound token ("Al Ameed" -> lAmd + Amd).
            if ((cur == "al" || cur == "el" || cur == "ال") && i + 1 < merged.size) {
                val next = merged[i + 1]
                val combined = "$cur$next"
                out += buildTokenRepr(combined, bareOverride = next, hasArticle = true)
                i += 2
                continue
            }
            val arArticle = Words.hasArabic(cur) && cur.startsWith("ال") && cur.length >= 4
            val enArticle = !Words.hasArabic(cur) && (cur.startsWith("al") || cur.startsWith("el")) && cur.length >= 5
            val bare = when {
                arArticle -> cur.drop(2)
                enArticle -> cur.drop(2)
                else -> null
            }
            out += buildTokenRepr(cur, bareOverride = bare, hasArticle = arArticle || enArticle)
            i++
        }
        return out
    }

    private fun buildTokenRepr(raw: String, bareOverride: String?, hasArticle: Boolean): TokenRepr {
        val isGeneric = raw in categorySynonyms || (bareOverride != null && bareOverride in categorySynonyms)
        val words = LinkedHashSet<String>()
        words += raw
        if (bareOverride != null) words += bareOverride
        categorySynonyms[raw]?.let { words.addAll(it) }
        if (bareOverride != null) categorySynonyms[bareOverride]?.let { words.addAll(it) }
        distinctiveSynonyms[raw]?.let { words.addAll(it) }
        if (bareOverride != null) distinctiveSynonyms[bareOverride]?.let { words.addAll(it) }

        val skels = LinkedHashSet<String>()
        if (hasArticle && bareOverride != null) {
            val bareSk = skeleton(bareOverride)
            if (bareSk.isNotEmpty()) {
                skels += bareSk
                skels += "l$bareSk"
            }
        } else {
            val sk = skeleton(raw)
            if (sk.isNotEmpty()) skels += sk
        }
        return TokenRepr(raw = raw, isGeneric = isGeneric, words = words, skeletons = skels)
    }

    private fun tokenSimilarity(q: TokenRepr, a: TokenRepr): Int {
        // 1. Direct normalized word or bilingual concept synonym match
        if (q.words.any { it in a.words }) return if (q.isGeneric) 1 else 3
        // 2. Shared Arabic<->Latin consonant skeleton match
        for (qs in q.skeletons) {
            if (qs.length < 3) continue
            for (as_ in a.skeletons) {
                if (as_.length < 3) continue
                if (qs == as_) return if (q.isGeneric) 1 else 3
                val minLen = minOf(qs.length, as_.length)
                if (minLen >= 4 && (qs.startsWith(as_) || as_.startsWith(qs))) return if (q.isGeneric) 1 else 2
                if (minLen >= 5) {
                    val maxD = if (minLen >= 7) 2 else 1
                    if (editDistance(qs, as_) <= maxD) return if (q.isGeneric) 1 else 2
                }
            }
        }
        return 0
    }

    fun scorePair(query: String, appLabel: String): MatchScore {
        val qTokens = tokenizeForMatch(query)
        val aTokens = tokenizeForMatch(appLabel)
        if (qTokens.isEmpty() || aTokens.isEmpty()) return MatchScore(0, 0, 0, 0, qTokens.size, aTokens.size)
        // Also compare whole-string skeletons (handles "Al Ameed" vs "العميد", "Cap Cut" vs "كاب كات", "AlRajhi" vs "الراجحي")
        val fullQ = skeleton(stripWrappers(Words.norm(query)).replace(" ", ""))
        val fullA = skeleton(stripWrappers(Words.norm(appLabel)).replace(" ", ""))
        var totalPoints = 0
        var distinctiveMatches = 0
        var distinctiveTotal = 0
        var matchedQueryTokens = 0
        for (qt in qTokens) {
            if (!qt.isGeneric) distinctiveTotal++
            var best = 0
            for (at in aTokens) {
                val s = tokenSimilarity(qt, at)
                if (s > best) best = s
            }
            if (best > 0) {
                totalPoints += best
                matchedQueryTokens++
                if (!qt.isGeneric) distinctiveMatches++
            }
        }
        if (fullQ.length >= 4 && fullA.length >= 4) {
            val maxD = if (minOf(fullQ.length, fullA.length) >= 7) 2 else 1
            if (fullQ == fullA) {
                totalPoints += 4
                if (distinctiveMatches == 0 && distinctiveTotal > 0) distinctiveMatches = distinctiveTotal
                if (matchedQueryTokens == 0) matchedQueryTokens = qTokens.size
            } else if (editDistance(fullQ, fullA) <= maxD) {
                totalPoints += 3
                if (distinctiveMatches == 0 && distinctiveTotal > 0) distinctiveMatches = distinctiveTotal
                if (matchedQueryTokens == 0) matchedQueryTokens = qTokens.size
            }
        }
        return MatchScore(totalPoints, distinctiveMatches, distinctiveTotal, matchedQueryTokens, qTokens.size, aTokens.size)
    }

    fun <T> bestMatch(query: String, candidates: List<Pair<String, T>>): T? {
        var bestScore: MatchScore? = null
        var bestLen = Int.MAX_VALUE
        var bestValue: T? = null
        for ((label, value) in candidates) {
            val sc = scorePair(query, label)
            if (!sc.isConfident) continue
            val better = bestScore == null ||
                sc.distinctiveMatches > bestScore.distinctiveMatches ||
                (sc.distinctiveMatches == bestScore.distinctiveMatches && sc.totalPoints > bestScore.totalPoints) ||
                (sc.distinctiveMatches == bestScore.distinctiveMatches && sc.totalPoints == bestScore.totalPoints && sc.appTokenCount < bestScore.appTokenCount) ||
                (sc.distinctiveMatches == bestScore.distinctiveMatches && sc.totalPoints == bestScore.totalPoints && sc.appTokenCount == bestScore.appTokenCount && label.length < bestLen)
            if (better) {
                bestScore = sc
                bestLen = label.length
                bestValue = value
            }
        }
        return bestValue
    }
}
