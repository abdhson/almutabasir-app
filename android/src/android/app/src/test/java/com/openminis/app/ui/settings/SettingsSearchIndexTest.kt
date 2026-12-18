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
        assertEquals("font size", SettingsSearchIndex.find("Appearance", "حجم الخط"))
        assertEquals("theme", SettingsSearchIndex.find("المظهر", "theme"))
    }

    @Test
    fun emptyQueryNeverMatches() {
        assertNull(SettingsSearchIndex.find("Appearance", "   "))
        assertFalse(SettingsSearchIndex.matches("Appearance", "theme", "  "))
    }

    @Test
    fun backupAndDriveAreNotIndexedAsSearchPages() {
        assertNull(SettingsSearchIndex.find("Backup and restore", "backup"))
        assertNull(SettingsSearchIndex.find("Google Drive", "drive"))
    }
}
