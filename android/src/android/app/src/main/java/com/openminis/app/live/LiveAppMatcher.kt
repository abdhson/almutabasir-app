package com.openminis.app.live

internal data class InstalledApp(val label: String, val packageName: String)

internal object LiveAppMatcher {
    private val synonymGroups: Map<String, Set<String>> = mapOf(
        "calculator" to setOf("حاسبه", "اله", "calculator", "calc"),
        "notes" to setOf("ملاحظات", "ملاحظه", "مفكره", "notes", "note", "memo", "keep"),
        "youtube" to setOf("يوتيوب", "youtube"),
        "whatsapp" to setOf("واتساب", "واتس", "whatsapp"),
        "telegram" to setOf("تيليجرام", "تلكرام", "تلغرام", "telegram"),
        "chrome" to setOf("متصفح", "كروم", "chrome", "browser", "chromium"),
        "settings" to setOf("اعدادات", "ضبط", "settings"),
        "clock" to setOf("ساعه", "clock", "deskclock"),
        "camera" to setOf("كاميرا", "camera"),
        "phone" to setOf("هاتف", "اتصال", "مكالمات", "phone", "dialer"),
        "maps" to setOf("خرائط", "maps", "map"),
        "photos" to setOf("صور", "معرض", "photos", "gallery"),
    )
    private fun strippedTokens(value: String): List<String> =
        LiveAccessibilityActionRules.normalizeText(value).split(" ").filter(String::isNotBlank)
            .map(LiveAccessibilityActionRules::stripDefiniteArticle)
    private fun groupOf(token: String): String? =
        synonymGroups.entries.firstOrNull { token in it.value }?.key
    fun score(query: String, app: InstalledApp): Int {
        val qNorm = LiveAccessibilityActionRules.normalizeText(query)
        val lNorm = LiveAccessibilityActionRules.normalizeText(app.label)
        if (qNorm.isBlank() || lNorm.isBlank()) return 0
        val qTokens = strippedTokens(query); val lTokens = strippedTokens(app.label)
        val pkg = app.packageName.lowercase(); val qNoSpace = qNorm.replace(" ", "")
        return when {
            qNorm == lNorm -> 100
            qTokens == lTokens -> 95
            qTokens.isNotEmpty() && lTokens.containsAll(qTokens) -> 85
            sameSynonymGroup(qTokens, lTokens) || sameSynonymGroup(qTokens, listOf(pkg)) -> 80
            qTokens.any { it in lTokens } -> 70
            pkg.contains(qNoSpace) -> 60
            synonymPackageHit(qTokens, pkg) -> 55
            else -> 0
        }
    }
    private fun sameSynonymGroup(a: List<String>, b: List<String>): Boolean {
        val ga = a.mapNotNull(::groupOf).toSet(); if (ga.isEmpty()) return false
        return b.any { groupOf(it) in ga }
    }
    private fun synonymPackageHit(qTokens: List<String>, pkg: String): Boolean {
        val groups = qTokens.mapNotNull(::groupOf).toSet(); if (groups.isEmpty()) return false
        return groups.any { g -> synonymGroups[g].orEmpty().any { tok -> tok.length > 2 && pkg.contains(tok) } }
    }
    fun find(query: String, apps: List<InstalledApp>): List<InstalledApp> =
        apps.mapNotNull { app -> score(query, app).takeIf { it > 0 }?.let { app to it } }
            .sortedWith(compareByDescending<Pair<InstalledApp, Int>> { it.second }.thenBy { it.first.label.length })
            .map { it.first }.distinctBy { it.packageName }
    fun suggestedLabels(query: String, apps: List<InstalledApp>, limit: Int = 5): List<String> =
        find(query, apps).take(limit).map { "${it.label} (${it.packageName})" }
}
