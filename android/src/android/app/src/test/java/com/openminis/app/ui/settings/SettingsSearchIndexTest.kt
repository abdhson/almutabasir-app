package com.openminis.app.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchIndexTest {
    @Test
    fun findsTermsForKnownSettingsPage() {
        assertEquals("theme", SettingsSearchIndex.find("Appearance", "theme"))
        assertEquals("فاتح", SettingsSearchIndex.find("Appearance", "فاتح"))
    }

    @Test
    fun normalizesArabicAlefDiacriticsAndPunctuation() {
        assertEquals(
            SettingsSearchIndex.normalize("إِعْدَاد ــات"),
            SettingsSearchIndex.normalize("اعدادات"),
        )
        assertTrue(SettingsSearchIndex.matches("المظهر", "ألوان الثيم", "اَلْمَظْهَر"))
    }

    @Test
    fun supportsTitleAliasesAndNestedOptionAliases() {
        assertEquals("حجم الخط", SettingsSearchIndex.find("Appearance", "حجم الخط"))
        assertEquals("theme", SettingsSearchIndex.find("المظهر", "theme"))
    }

    @Test
    fun emptyQueryNeverMatches() {
        assertNull(SettingsSearchIndex.find("Appearance", "   "))
        assertFalse(SettingsSearchIndex.matches("Appearance", "theme", "  "))
    }

    @Test
    fun backupDriveAndScheduleTermsResolveToTheExistingBackupPage() {
        assertEquals("backup", SettingsSearchIndex.find("Backup and restore", "backup"))
        assertEquals("google drive", SettingsSearchIndex.find("النسخ الاحتياطي والاستعادة", "drive"))
        assertEquals("جدولة النسخ", SettingsSearchIndex.find("Backup & Restore", "جدولة"))
        assertTrue(SettingsSearchIndex.matches("Backup & Restore", "", "حفظ نسخة محلية"))
    }
}
