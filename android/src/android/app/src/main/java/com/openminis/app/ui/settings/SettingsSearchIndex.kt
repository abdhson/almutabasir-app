package com.openminis.app.ui.settings

import java.util.Locale

/**
 * Search vocabulary for the settings hub. Each page is represented by its localized title
 * aliases and the controls/terms that can be found inside it. The index stays UI- and
 * navigation-independent; SettingsScreen supplies the current callbacks.
 *
 * Arabic normalization follows the APK behavior: normalize alef/hamza variants, yaa/taa
 * marbuta, remove tatweel and compare letters/numbers only.
 */
object SettingsSearchIndex {
    private data class Page(val titles: List<String>, val terms: List<String>)

    private val pages = listOf(
        Page(listOf("Appearance", "المظهر", "Apariencia", "Darstellung", "Apparence", "Tampilan"), listOf(
            "theme", "appearance", "المظهر", "فاتح", "light", "dark", "داكن", "system", "النظام",
            "font", "font size", "حجم الخط", "مقياس الخط", "language", "لغة التطبيق", "اللغة",
            "chat background", "خلفية المحادثة", "avatar", "الصورة الرمزية", "header", "المظهر",
            "XS", "صغير جدا", "small", "صغير", "default", "الافتراضي", "medium", "متوسط",
            "large", "كبير", "XL", "كبير جدا", "عربي", "arabic", "english", "العربية",
        )),
        Page(listOf("Providers", "Manage providers", "المزوّدون", "إدارة المزوّدين"), listOf(
            "provider", "providers", "مزوّد", "مزود", "API key", "مفتاح", "credential", "credentials", "مفتاح API",
        )),
        Page(listOf("Models", "Model groups", "النماذج", "المجموعات"), listOf(
            "model", "models", "مجموعة النماذج", "نموذج", "default model", "النموذج الافتراضي", "chat model",
            "image model", "video model", "voice model", "model slots", "أدوات النموذج",
        )),
        Page(listOf("Cloud", "Account", "الحساب", "السحابة", "ALMUTABASIR Cloud"), listOf(
            "account", "sign in", "تسجيل الدخول", "allowance", "رصيد", "sync", "مزامنة", "cloud", "سحابة",
        )),
        Page(listOf("Usage", "Usage statistics", "الاستخدام", "إحصاءات الاستخدام"), listOf(
            "usage", "tokens", "التوكن", "الاستهلاك", "statistics", "إحصاءات", "cost", "التكلفة",
        )),
        Page(listOf("Soul", "Agent", "الشخصية", "الوكيل"), listOf(
            "soul", "agent", "شخصية", "تعليمات الوكيل", "system prompt", "persona", "روح",
        )),
        Page(listOf("Avatar", "Agent avatar", "الصورة الرمزية", "الأفاتار"), listOf(
            "avatar", "face", "الصورة الرمزية", "الوجه", "agent name", "اسم الوكيل",
        )),
        Page(listOf("Memory", "الذاكرة"), listOf("memory", "memories", "الذاكرة", "ذكريات", "manage memory")),
        Page(listOf("System files", "Files", "ملفات النظام", "الملفات"), listOf(
            "files", "system files", "ملفات", "system prompt", "documents", "المستندات",
        )),
        Page(listOf("Skills", "المهارات"), listOf("skills", "skill", "مهارات", "المهارة", "installed skills")),
        Page(listOf("Connectors", "التكاملات", "الموصلات"), listOf(
            "connectors", "connector", "تكامل", "التكاملات", "services", "خدمات", "MCP",
        )),
        Page(listOf("Hands", "Permissions", "الأذونات", "الصلاحيات", "Hands permissions"), listOf(
            "permissions", "permission", "إذن", "أذونات", "accessibility", "إمكانية الوصول", "calendar", "التقويم",
            "clipboard", "الحافظة", "contacts", "جهات الاتصال", "location", "الموقع", "photos", "الصور",
            "shizuku", "شيـزوكو", "overlay", "الظهور فوق التطبيقات",
        )),
        Page(listOf("Computers", "Devices", "الأجهزة", "الحواسيب"), listOf(
            "computer", "computers", "device", "devices", "كمبيوتر", "حاسوب", "الأجهزة", "paired devices",
        )),
        Page(listOf("Coding agents", "Coding", "وكلاء البرمجة", "البرمجة"), listOf(
            "coding", "coding agents", "cursor", "codex", "claude code", "برمجة", "وكيل برمجة",
        )),
        Page(listOf("Environment variables", "متغيرات البيئة"), listOf(
            "environment", "environment variables", "متغيرات البيئة", "terminal", "متغير", "shell",
        )),
        Page(listOf("Background", "Background & notifications", "الخلفية", "الإشعارات"), listOf(
            "background", "battery", "notifications", "autostart", "الخلفية", "البطارية", "الإشعارات", "تشغيل تلقائي",
        )),
        Page(listOf("Storage", "التخزين"), listOf("storage", "disk", "التخزين", "مساحة", "rootfs", "filesystem")),
        Page(listOf("Backup & Restore", "Backup and restore", "النسخ الاحتياطي والاستعادة", "نسخ احتياطي", "استعادة"), listOf(
            "backup", "restore", "export", "import", "local backup", "save local copy", "حفظ نسخة محلية",
            "google drive", "drive", "سحابة", "نسخ إلى درايف", "استعادة من Drive", "encrypt backup",
            "backup encryption", "التشفير", "عبارة المرور", "scheduled backup", "automatic backup", "جدولة النسخ",
            "نسخ تلقائي", "يومي", "أسبوعي", "شهري", "backup schedule",
        )),
        Page(listOf("Shared folders", "المجلدات المشتركة"), listOf(
            "shared folders", "folders", "مجلدات مشتركة", "مجلدات", "external folders", "مجلدات خارجية",
        )),
        Page(listOf("Data controls", "التحكم بالبيانات"), listOf(
            "data controls", "data", "البيانات", "privacy", "الخصوصية", "retention", "حذف البيانات",
        )),
        Page(listOf("App lock", "Lock settings", "قفل التطبيق", "إعدادات القفل"), listOf(
            "lock", "app lock", "chat lock", "قفل التطبيق", "قفل المحادثة", "biometric", "بصمة",
        )),
        Page(listOf("Network", "الشبكة"), listOf(
            "network", "proxy", "شبكة", "وكيل", "HTTP", "endpoint", "عنوان الخادم",
        )),
        Page(listOf("Logs", "السجلات"), listOf("logs", "log", "السجلات", "التشخيص", "diagnostics", "export logs")),
        Page(listOf("Announcements", "الإعلانات"), listOf("announcements", "notices", "الإعلانات", "الإشعارات", "service notices")),
        Page(listOf("About", "حول", "عن التطبيق"), listOf("about", "version", "حول", "الإصدار", "open source", "المصدر المفتوح")),
        Page(listOf("Privacy policy", "سياسة الخصوصية"), listOf("privacy policy", "سياسة الخصوصية", "privacy", "الخصوصية")),
        Page(listOf("Feedback", "الملاحظات", "التعليقات"), listOf("feedback", "report a bug", "ملاحظات", "إبلاغ عن خطأ", "bug report")),
    )

    /** Returns the most relevant nested control label for this page, or null. */
    fun find(pageTitle: String, rawQuery: String): String? {
        val query = normalize(rawQuery)
        if (query.isEmpty()) return null
        val page = pages.firstOrNull { candidate -> candidate.titles.any { normalize(it) == normalize(pageTitle) } }
            ?: return null
        return page.terms.firstOrNull { normalize(it).contains(query) }
    }

    /** Match a visible settings row, its known page aliases, or its explicit extra keywords. */
    fun matches(title: String, extraKeywords: String, rawQuery: String): Boolean {
        val query = normalize(rawQuery)
        if (query.isEmpty()) return false
        if (normalize(title).contains(query) || normalize(extraKeywords).contains(query)) return true
        return find(title, rawQuery) != null
    }

    /** Locale-stable matching with Arabic letter normalization and punctuation-insensitive input. */
    fun normalize(value: String): String {
        val folded = value.lowercase(Locale.ROOT)
            .replace('أ', 'ا')
            .replace('إ', 'ا')
            .replace('آ', 'ا')
            .replace('ٱ', 'ا')
            .replace('ى', 'ي')
            .replace('ة', 'ه')
            .replace('ؤ', 'و')
            .replace('ئ', 'ي')
            .replace("ـ", "")
        return buildString(folded.length) {
            folded.forEach { ch -> if (ch.isLetterOrDigit()) append(ch) }
        }
    }
}
