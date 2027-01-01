package com.openminis.app.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveAccessibilityActionRulesTest {
    @Test fun expectedPackageAllowsOnlyTheRequestedForegroundPackage() {
        assertTrue(LiveAccessibilityActionRules.packageMatches(null, "com.whatsapp"))
        assertTrue(LiveAccessibilityActionRules.packageMatches("com.whatsapp", "com.whatsapp"))
        assertFalse(LiveAccessibilityActionRules.packageMatches("com.whatsapp", "com.telegram"))
        assertFalse(LiveAccessibilityActionRules.packageMatches("com.whatsapp", null))
    }

    @Test fun staleSnapshotIsRejectedButOptionalSnapshotRemainsBackwardCompatible() {
        assertTrue(LiveAccessibilityActionRules.snapshotMatches(null, "current"))
        assertTrue(LiveAccessibilityActionRules.snapshotMatches("current", "current"))
        assertFalse(LiveAccessibilityActionRules.snapshotMatches("old", "current"))
    }

    @Test fun passwordOrNonEditableFieldsCannotReceiveSetText() {
        assertTrue(LiveAccessibilityActionRules.canSetText(password = false, editable = true))
        assertFalse(LiveAccessibilityActionRules.canSetText(password = true, editable = true))
        assertFalse(LiveAccessibilityActionRules.canSetText(password = false, editable = false))
    }

    @Test fun openAppAliasesResolveArabicAndEnglishNames() {
        assertEquals("com.whatsapp", LiveAccessibilityActionRules.packageAlias("WhatsApp"))
        assertEquals("com.whatsapp", LiveAccessibilityActionRules.packageAlias("واتساب"))
        assertEquals("org.telegram.messenger", LiveAccessibilityActionRules.packageAlias("تيليجرام"))
        assertEquals("com.google.android.youtube", LiveAccessibilityActionRules.packageAlias("YouTube"))
        assertEquals("com.android.settings", LiveAccessibilityActionRules.packageAlias("الإعدادات"))
        assertEquals(null, LiveAccessibilityActionRules.packageAlias("not-installed"))
    }

    @Test fun tapFallbackUsesOnePixelLineAndFiftyMillisecondGesture() {
        assertEquals(1201f, LiveAccessibilityActionRules.tapEndY(1200f), 0f)
        assertEquals(50L, LiveAccessibilityActionRules.TAP_GESTURE_DURATION_MS)
    }

    @Test fun arabicNormalizationFoldsDiacriticsLettersAndCommonHonorifics() {
        assertEquals("ابو حسون", LiveAccessibilityActionRules.normalizeText("أبا حَسّون"))
        assertEquals("ابو حسون", LiveAccessibilityActionRules.normalizeText("أبو حَسّون"))
        assertEquals("ابو حسون", LiveAccessibilityActionRules.normalizeText("ابو حَسّون"))
        assertEquals("ابراهيم", LiveAccessibilityActionRules.normalizeText("إِبْرَاهِيم"))
        assertEquals("ايمان", LiveAccessibilityActionRules.normalizeText("آيمان"))
        assertEquals("مدينه", LiveAccessibilityActionRules.normalizeText("مدينة"))
        assertEquals("علي", LiveAccessibilityActionRules.normalizeText("على"))
        assertEquals("ام ساره", LiveAccessibilityActionRules.normalizeText("أم سارة"))
        assertEquals("ابو حسون", LiveAccessibilityActionRules.normalizeText("ٱبُوـ حَسّون"))
    }

    @Test fun clickTextMatchingRejectsNeighborRowsAndRanksExactLabelFirst() {
        assertEquals(3, LiveAccessibilityActionRules.textMatchScore("أبو حسون", "ابو حسون"))
        assertTrue(LiveAccessibilityActionRules.textMatchScore("أبو حسون", "محادثة أبو حسون") > 0)
        assertEquals(0, LiveAccessibilityActionRules.textMatchScore("ابو حسون", "اب رامي"))
        assertFalse(LiveAccessibilityActionRules.expectedLabelMatches("أبو حسون", "اب رامي"))
        assertTrue(LiveAccessibilityActionRules.expectedLabelMatches("أبو حسون", "ابو حسون"))
    }

    @Test fun visualDuplicateLabelsCollapseButAdjacentRowsRemainDistinct() {
        val rowBounds = listOf(20, 100, 460, 180)
        val childBounds = listOf(60, 115, 300, 165)
        val adjacentRow = listOf(20, 185, 460, 265)
        val unrelatedLargeContainer = listOf(0, 0, 500, 1_000)
        assertTrue(LiveAccessibilityActionRules.sameVisualTarget(rowBounds, childBounds))
        assertFalse(LiveAccessibilityActionRules.sameVisualTarget(rowBounds, adjacentRow))
        assertFalse(LiveAccessibilityActionRules.sameVisualTarget(rowBounds, unrelatedLargeContainer))
    }

    @Test fun appAliasesNormalizeArabicVariantsAndCommonTargetApps() {
        assertEquals("com.whatsapp", LiveAccessibilityActionRules.packageAlias("وَاتْسَاب"))
        assertEquals("com.android.chrome", LiveAccessibilityActionRules.packageAlias("جوجل كروم"))
        assertEquals("com.google.android.keep", LiveAccessibilityActionRules.packageAlias("الملاحظات"))
        assertEquals("camera", LiveAccessibilityActionRules.packageAlias("الكاميرا"))
        assertEquals("phone", LiveAccessibilityActionRules.packageAlias("الهاتف"))
        assertEquals(8, LiveAccessibilityActionRules.MAX_BATCH_STEPS)
        assertEquals(1_500L, LiveAccessibilityActionRules.MAX_WAIT_MS)
    }

    @Test fun batchRulesEnforceOneThroughEightCommandsAndWhitelistLocalActions() {
        assertFalse(LiveAccessibilityActionRules.validBatchSize(0))
        assertTrue(LiveAccessibilityActionRules.validBatchSize(1))
        assertTrue(LiveAccessibilityActionRules.validBatchSize(8))
        assertFalse(LiveAccessibilityActionRules.validBatchSize(9))
        listOf("open_app", "click_text", "click_node", "type_text", "tap", "scroll", "wait_ms", "back", "home")
            .forEach { assertTrue("$it", LiveAccessibilityActionRules.isBatchCommand(it)) }
        assertFalse(LiveAccessibilityActionRules.isBatchCommand("screenshot"))
        assertFalse(LiveAccessibilityActionRules.isBatchCommand("read_screen"))
    }

    @Test fun activeHeaderPrefersTopmostVisibleLabelAndNeverReturnsPasswordPlaceholder() {
        assertEquals("أبو حسون", LiveAccessibilityActionRules.activeHeader(2_000, listOf(
            Triple(700, 2, "رسالة حديثة"),
            Triple(50, 2, "رجوع"),
            Triple(80, 10, "أبو حسون"),
            Triple(40, 1, "[حقل كلمة مرور]"),
            Triple(1_200, 0, "تذييل"),
        )))
        assertEquals("", LiveAccessibilityActionRules.activeHeader(1_000, listOf(Triple(400, 1, "[حقل كلمة مرور]"))))
    }
}
