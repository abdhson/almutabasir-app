package app.phonedive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Issue2FeaturesTest {

    // ---- OutputDisplay (Items 1 & 4) ----

    @Test
    fun outputDisplayNormalizesAndRoutesCorrectly() {
        assertEquals(OutputDisplay.BUBBLE, OutputDisplay.normalize(null))
        assertEquals(OutputDisplay.BUBBLE, OutputDisplay.normalize("unknown"))
        assertEquals(OutputDisplay.NONE, OutputDisplay.normalize("off"))
        assertEquals(OutputDisplay.NOTIFICATION, OutputDisplay.normalize("NOTIFICATION"))
        assertEquals(OutputDisplay.BOTH, OutputDisplay.normalize("both"))

        assertTrue(OutputDisplay.showsBubble(OutputDisplay.BUBBLE))
        assertFalse(OutputDisplay.showsNotification(OutputDisplay.BUBBLE))
        assertFalse(OutputDisplay.isSilentUi(OutputDisplay.BUBBLE))

        assertFalse(OutputDisplay.showsBubble(OutputDisplay.NOTIFICATION))
        assertTrue(OutputDisplay.showsNotification(OutputDisplay.NOTIFICATION))
        assertFalse(OutputDisplay.isSilentUi(OutputDisplay.NOTIFICATION))

        assertTrue(OutputDisplay.showsBubble(OutputDisplay.BOTH))
        assertTrue(OutputDisplay.showsNotification(OutputDisplay.BOTH))
        assertFalse(OutputDisplay.isSilentUi(OutputDisplay.BOTH))

        assertFalse(OutputDisplay.showsBubble(OutputDisplay.NONE))
        assertFalse(OutputDisplay.showsNotification(OutputDisplay.NONE))
        assertTrue(OutputDisplay.isSilentUi(OutputDisplay.NONE))
    }

    // ---- WakeWordMatcher (Item 3) ----

    @Test
    fun defaultWakeWordDetectsOfflineJarvis() {
        assertFalse(WakeWordMatcher.isCustom(""))
        assertFalse(WakeWordMatcher.isCustom("   "))
        assertFalse(WakeWordMatcher.isCustom("Hey Jarvis"))
        assertFalse(WakeWordMatcher.isCustom("hey, jarvis!"))
        assertEquals("Hey Jarvis", WakeWordMatcher.effectivePhrase(""))

        assertTrue(WakeWordMatcher.isCustom("Hey PhoneDive"))
        assertTrue(WakeWordMatcher.isCustom("يا عمر"))
        assertEquals("يا عمر", WakeWordMatcher.effectivePhrase("  يا عمر  "))
    }

    @Test
    fun matchesEnglishCustomWakeWordsIncludingCompoundSpacing() {
        assertTrue(WakeWordMatcher.matches("hey phonedive open youtube", "Hey PhoneDive"))
        assertTrue(WakeWordMatcher.matches("Hey, phone dive!", "Hey PhoneDive"))
        assertTrue(WakeWordMatcher.matches("computer what time is it", "Computer"))
        assertTrue(WakeWordMatcher.matches("ok computar", "Computer")) // 1-edit ASR tolerance
        assertFalse(WakeWordMatcher.matches("open youtube please", "Hey PhoneDive"))
        assertFalse(WakeWordMatcher.matches("hello world", "Computer"))
    }

    @Test
    fun matchesArabicCustomWakeWordsWithNormalization() {
        assertTrue(WakeWordMatcher.matches("يا أحمد افتح يوتيوب", "يا احمد"))
        assertTrue(WakeWordMatcher.matches("يَا عُمَرُ كم الساعة", "يا عمر"))
        assertTrue(WakeWordMatcher.matches("مرحبا مساعده", "مساعدة"))
        assertTrue(WakeWordMatcher.matches("افتح يا علي", "يا على"))
        assertFalse(WakeWordMatcher.matches("افتح واتساب", "يا عمر"))
    }

    @Test
    fun shortWakeWordsAvoidFalseFuzzyMatches() {
        assertTrue(WakeWordMatcher.matches("hey open maps", "hey"))
        assertFalse(WakeWordMatcher.matches("they open maps", "hey"))
        assertFalse(WakeWordMatcher.matches("", "hey"))
        assertFalse(WakeWordMatcher.matches("hey", ""))
    }
}
