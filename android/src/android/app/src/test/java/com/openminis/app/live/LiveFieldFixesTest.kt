package com.openminis.app.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveFieldFixesTest {
    private val apps = listOf(
        InstalledApp("الآلة الحاسبة", "com.miui.calculator"),
        InstalledApp("Calculator", "com.google.android.calculator"),
        InstalledApp("الملاحظات", "com.miui.notes"),
        InstalledApp("YouTube", "com.google.android.youtube"),
        InstalledApp("WhatsApp", "com.whatsapp"),
    )

    @Test fun calculatorMatchesArabicDisplayName() {
        val found = LiveAppMatcher.find("الحاسبة", apps)
        assertTrue(found.isNotEmpty())
        assertEquals("com.miui.calculator", found.first().packageName)
    }

    @Test fun notesMatches() {
        assertEquals("com.miui.notes", LiveAppMatcher.find("ملاحظات", apps).first().packageName)
        assertEquals("com.miui.notes", LiveAppMatcher.find("مفكرة", apps).first().packageName)
    }

    @Test fun unknownAppReturnsSuggestionsInsteadOfNotInstalled() {
        val suggestions = LiveAppMatcher.suggestedLabels("حاسبة", apps)
        assertTrue(suggestions.any { it.contains("calculator") || it.contains("حاسبة") })
        assertEquals("لم يُعثر على اسم التطبيق", LiveAccessibilityActionRules.arabicErrorMessage("app_match_not_found"))
    }

    @Test fun transcriptAccumulatesWithinOneTurn() {
        val first = LiveAccessibilityActionRules.appendTranscript("", "سأفتح لك")
        val second = LiveAccessibilityActionRules.appendTranscript(first, "التطبيق الآن")
        assertEquals("سأفتح لك التطبيق الآن", second)
        // duplicate fragment does not duplicate
        assertEquals(second, LiveAccessibilityActionRules.appendTranscript(second, "التطبيق الآن"))
    }

    @Test fun arabicErrorTranslations() {
        assertEquals("تغيّرت الشاشة، جارٍ إعادة المحاولة", LiveAccessibilityActionRules.arabicErrorMessage("stale_snapshot"))
        assertEquals("لم يطابق العنصر المطلوب", LiveAccessibilityActionRules.arabicErrorMessage("expected_label_mismatch"))
        assertEquals("أُلغيت الإيماءة", LiveAccessibilityActionRules.arabicErrorMessage("cancelled"))
        assertEquals("فشل تنفيذ أحد الإجراءات", LiveAccessibilityActionRules.localizeStatus("step_failed"))
    }

    @Test fun backIsALocalVoiceCommand() {
        assertEquals(LiveLocalVoiceCommand.BACK, LiveLocalCommandRules.parse("ارجع"))
        assertEquals(LiveLocalVoiceCommand.BACK, LiveLocalCommandRules.parse("رجوع"))
        assertEquals(LiveLocalVoiceCommand.NONE, LiveLocalCommandRules.parse("افتح تطبيق الحاسبة"))
    }

    @Test fun gestureRetryOnlyOnCancelOrTimeout() {
        assertTrue(LiveAccessibilityActionRules.shouldRetryGesture("CANCELLED"))
        assertTrue(LiveAccessibilityActionRules.shouldRetryGesture("TIMEOUT"))
        assertFalse(LiveAccessibilityActionRules.shouldRetryGesture("COMPLETED"))
        assertFalse(LiveAccessibilityActionRules.shouldRetryGesture("REJECTED"))
    }

    @Test fun operationGateReleasesInFinallyPattern() {
        val gate = LiveOperationGate()
        assertTrue(gate.tryLock())
        assertFalse(gate.tryLock())
        try {
            // simulated save completes/fails; finally must release
        } finally {
            gate.unlock()
        }
        assertFalse(gate.isLocked())
        assertTrue(gate.tryLock())
    }

    @Test fun stripDefiniteArticle() {
        assertEquals("حاسبه", LiveAccessibilityActionRules.stripDefiniteArticle("الحاسبه"))
        assertEquals("ملاحظات", LiveAccessibilityActionRules.stripDefiniteArticle("الملاحظات"))
        assertEquals("ساعه", LiveAccessibilityActionRules.stripDefiniteArticle("ساعه"))
    }

    @Test fun diagnosticsRedactApiKeyLikeStrings() {
        val raw = "key=AIzaSyD1234567890abcdef user@mail.com token sk-abcdefghij1234"
        val safe = LiveDiagnostics.redact(raw)
        assertFalse(safe.contains("AIzaSyD1234567890abcdef"))
        assertFalse(safe.contains("user@mail.com"))
        assertFalse(safe.contains("sk-abcdefghij1234"))
    }
}
