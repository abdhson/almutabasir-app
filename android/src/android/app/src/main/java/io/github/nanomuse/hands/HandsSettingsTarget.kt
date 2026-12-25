package io.github.nanomuse.hands

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

/** Android destinations exposed as explicit, testable AI-selected Hands actions. */
internal object HandsSettingsTarget {
    data class Route(val action: String, val dataUri: String? = null)

    fun route(target: String, packageName: String? = null): Route? = when (target.trim().lowercase()) {
        "main" -> Route(Settings.ACTION_SETTINGS)
        "developer_options" -> Route(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        "about_phone" -> Route(Settings.ACTION_DEVICE_INFO_SETTINGS)
        "app_info" -> packageName?.takeIf { PACKAGE_NAME.matches(it) }
            ?.let { Route(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$it") }
        "wifi" -> Route(Settings.ACTION_WIFI_SETTINGS)
        "bluetooth" -> Route(Settings.ACTION_BLUETOOTH_SETTINGS)
        "accessibility" -> Route(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        "display" -> Route(Settings.ACTION_DISPLAY_SETTINGS)
        "apps" -> Route(Settings.ACTION_APPLICATION_SETTINGS)
        else -> null
    }

    fun intentFor(target: String, packageName: String? = null): Intent? = route(target, packageName)?.let { route ->
        Intent(route.action).apply {
            route.dataUri?.let { data = Uri.parse(it) }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /** Start the requested screen. Developer options falls back to About phone if unavailable. */
    fun open(context: Context, target: String, packageName: String? = null): Boolean {
        val intent = intentFor(target, packageName) ?: return false
        return try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            if (target != "developer_options") return false
            runCatching { context.startActivity(intentFor("about_phone") ?: return false) }.isSuccess
        } catch (_: SecurityException) {
            if (target != "developer_options") return false
            runCatching { context.startActivity(intentFor("about_phone") ?: return false) }.isSuccess
        }
    }

    private val PACKAGE_NAME = Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+")
}

/** Pure completion guard: a launch request is not proof that the requested app is foreground. */
internal object HandsTaskVerifier {
    private val settingsIntentWords = listOf(
        "settings", "setting", "developer options", "خيارات المطور", "الإعدادات", "الاعدادات",
        "إعدادات", "اعدادات", "about phone", "حول الهاتف", "wifi", "wi-fi", "واي فاي",
        "bluetooth", "بلوتوث", "accessibility", "إمكانية الوصول", "إمكانيه الوصول",
        "display settings", "الشاشة", "app info", "معلومات التطبيق", "clear data", "clear all data",
        "erase data", "wipe data", "مسح البيانات", "امسح بيانات", "مسح جميع البيانات", "حذف بيانات",
    )
    private val aliases = mapOf(
        "telegram" to setOf("org.telegram.messenger"),
        "تليجرام" to setOf("org.telegram.messenger"),
        "التيليجرام" to setOf("org.telegram.messenger"),
        "تيليجرام" to setOf("org.telegram.messenger"),
        "whatsapp" to setOf("com.whatsapp", "com.whatsapp.w4b"),
        "واتساب" to setOf("com.whatsapp", "com.whatsapp.w4b"),
        "واتس اب" to setOf("com.whatsapp", "com.whatsapp.w4b"),
        "youtube" to setOf("com.google.android.youtube"),
        "يوتيوب" to setOf("com.google.android.youtube"),
    )

    fun expectedForegroundPackage(task: String, apps: List<HandsApps.App>): String? {
        val lower = task.lowercase()
        if (isDataRemovalTask(normalizeEvidence(task)) || settingsIntentWords.any { lower.contains(it) }) {
            return "com.android.settings"
        }
        apps.firstOrNull { app ->
            lower.contains(app.packageName.lowercase()) ||
                app.label.isNotBlank() && lower.contains(app.label.lowercase())
        }?.let { return it.packageName }
        aliases.entries.firstOrNull { (name, _) -> lower.contains(name) }
            ?.value?.firstOrNull()?.let { return it }
        return null
    }

    fun requiresForegroundPackageVerification(task: String): Boolean {
        val normalized = normalizeEvidence(task)
        val words = normalized.split(' ')
        return words.any { it in setOf("open", "launch", "start", "افتح", "افتحلي", "شغل", "روح", "اذهب") } ||
            words.windowed(2).any { it == listOf("switch", "to") || it == listOf("go", "to") } ||
            normalized.contains("اذهب الى") || normalized.contains("انتقل الى")
    }

    fun foregroundTargetVerified(task: String, apps: List<HandsApps.App>, currentPackage: String?): Boolean {
        val expected = expectedForegroundPackage(task, apps)
        if (requiresForegroundPackageVerification(task) && expected == null) return false
        return confirms(expected, currentPackage)
    }

    fun confirms(expectedPackage: String?, currentPackage: String?): Boolean =
        expectedPackage == null || expectedPackage == currentPackage

    fun requiresVisibleEffectEvidence(task: String): Boolean {
        val lower = normalizeEvidence(task)
        if (isDataRemovalTask(lower)) return true
        val explicitEffect = listOf(
            "developer options", "about phone", "wifi", "wi-fi", "bluetooth", "accessibility",
            "display", "app info", "clear data", "clear all data", "wipe data", "delete",
            "send", "message", "search", "channel", "copy", "write", "type", "enable",
            "disable", "turn on", "turn off", "activate", "deactivate", "مسح بيانات",
            "امسح بيانات", "مسح جميع البيانات", "حذف بيانات", "خيارات المطور", "حول الهاتف",
            "واي فاي", "بلوتوث", "إمكانية الوصول", "ابحث", "دور", "أرسل", "ابعت", "اكتب",
            "انسخ", "فعّل", "تفعيل", "تعطيل", "اقفل", "أغلق",
        )
        if (explicitEffect.any(lower::contains)) return true
        val navigationWords = listOf(
            "open ", "launch ", "go to ", "switch to ", "افتح ", "روح على ", "اذهب إلى ",
            "انتقل إلى ", "شغل ", "روح لـ", "افتحلي ",
        )
        return navigationWords.none(lower::contains)
    }

    fun hasSubstantiveCompletionAnswer(answer: String): Boolean {
        return normalizeEvidence(answer).isNotBlank()
    }

    /** Check effect evidence against the live tree or the screenshot actually sent to the model. */
    fun confirmsVisibleEffect(
        task: String,
        evidence: String,
        visibleTree: String,
        visualEvidenceAvailable: Boolean = false,
    ): Boolean {
        val normalizedEvidence = normalizeEvidence(evidence)
        if (normalizedEvidence.isBlank()) return false
        val normalizedTree = normalizeEvidence(visibleTree)
        val treeMatches = normalizedTree.isNotBlank() &&
            normalizedTree.split(' ').toSet().containsAll(normalizedEvidence.split(' ').toSet())
        if (!treeMatches && !visualEvidenceAvailable) return false

        val normalizedTask = normalizeEvidence(task)
        if (isDataRemovalTask(normalizedTask)) {
            return confirmsDataRemovalOutcome(normalizedEvidence)
        }
        val requestedState = requestedDeveloperOptionsState(normalizedTask)
        if (requestedState != null) {
            val mentionsDeveloperOptions = listOf("developer options", "خيارات المطور")
                .any(normalizedEvidence::contains)
            if (!mentionsDeveloperOptions) return false
            return developerOptionsEvidenceMatches(normalizedEvidence, requestedState)
        }
        return true
    }

    private fun isDataRemovalTask(task: String): Boolean {
        val words = normalizeEvidence(task).split(' ')
        val removalWords = setOf("clear", "erase", "delete", "wipe", "remove", "reset", "مسح", "امسح", "احذف", "حذف", "إزالة", "ازالة")
        val dataWords = setOf("data", "بيانات", "البيانات", "storage", "التخزين")
        return words.indices.any { index ->
            words[index] in removalWords && words.drop(index + 1).take(5).any { it in dataWords }
        }
    }

    private fun confirmsDataRemovalOutcome(evidence: String): Boolean {
        val outcomes = listOf(
            Regex("\\b(data|storage) (has been )?(cleared|erased|removed|deleted)\\b"),
            Regex("\\b(cleared|erased|removed|deleted) (all )?(data|storage)\\b"),
            Regex("\\b0 (b|bytes)\\b"),
            Regex("\\bno (app )?data\\b"),
        )
        return outcomes.any { it.containsMatchIn(evidence) } || listOf(
            "تم مسح البيانات", "تم حذف البيانات", "تم إزالة البيانات", "لا توجد بيانات", "مساحة التخزين صفر",
        ).any(evidence::contains)
    }

    private fun requestedDeveloperOptionsState(task: String): Boolean? {
        if (!listOf("developer options", "خيارات المطور").any(task::contains)) return null
        val words = task.split(' ')
        val requestsOn = listOf("enable", "activate", "turn on", "switch on", "set on", "تفعيل", "تشغيل", "فعل", "شغل")
            .any(task::contains) ||
            (words.firstOrNull() in setOf("turn", "switch", "set") && words.lastOrNull() in setOf("on", "enabled"))
        val requestsOff = listOf("disable", "deactivate", "turn off", "switch off", "set off", "تعطيل", "إيقاف", "اقفل", "أغلق", "عطل")
            .any(task::contains) ||
            (words.firstOrNull() in setOf("turn", "switch", "set") && words.lastOrNull() in setOf("off", "disabled"))
        return when {
            requestsOn -> true
            requestsOff -> false
            else -> null
        }
    }

    private fun developerOptionsEvidenceMatches(evidence: String, enabled: Boolean): Boolean {
        val notEnabled = containsAnyEvidenceWord(evidence, listOf(
            "not enabled", "not active", "not checked", "not on", "غير مفعل", "غير مفعلة", "غير نشط",
        ))
        val notDisabled = containsAnyEvidenceWord(evidence, listOf("not disabled", "not off", "still on"))
        val saysEnabled = containsAnyEvidenceWord(evidence, listOf("enabled", "active", "checked", "on", "مفعل", "مفعلة", "نشط", "تشغيل")) && !notEnabled
        val saysDisabled = containsAnyEvidenceWord(evidence, listOf("disabled", "unchecked", "off", "معطل", "متوقف", "مغلق", "إيقاف")) || notEnabled
        return if (enabled) saysEnabled && !saysDisabled else saysDisabled && !saysEnabled && !notDisabled
    }

    private fun normalizeEvidence(value: String): String = value.lowercase()
        .replace(Regex("[\\p{Mn}\\p{Cf}]"), "")
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .trim()
        .replace(Regex("\\s+"), " ")

    private fun containsAnyEvidenceWord(evidence: String, candidates: List<String>): Boolean {
        val words = evidence.split(' ').toSet()
        return candidates.any { candidate ->
            val normalized = normalizeEvidence(candidate)
            if (' ' in normalized) evidence.contains(normalized) else normalized in words
        }
    }
}
