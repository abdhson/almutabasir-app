package io.github.nanomuse.hands

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HandsLocalTargetMatcherTest {
    @Test
    fun normalizesArabicDiacriticsHamzaAndDialectFallback() {
        assertEquals(
            HandsLocalTargetMatcher.normalizeArabicForMatching("عالم التّطوّر"),
            HandsLocalTargetMatcher.normalizeArabicForMatching("عالم التطور"),
        )
        assertEquals(
            HandsLocalTargetMatcher.normalizeArabicForMatching("أبو حسون"),
            HandsLocalTargetMatcher.normalizeArabicForMatching("ابو حسون"),
        )
        assertEquals(
            "كروب",
            HandsLocalTargetMatcher.bestMatch(
                "افتح جروب",
                listOf(HandsLocalTargetMatcher.Candidate("كروب")),
            )?.label,
        )
    }

    @Test
    fun matchesVisibleArabicConversationAndIgnoresSearch() {
        val candidates = listOf(
            HandsLocalTargetMatcher.Candidate("البحث في المحادثات"),
            HandsLocalTargetMatcher.Candidate("أبو حسون"),
            HandsLocalTargetMatcher.Candidate("كروب حل مشاكل"),
        )
        assertEquals("أبو حسون", HandsLocalTargetMatcher.bestMatch("فوت على أبو حسون", candidates)?.label)
        assertEquals("كروب حل مشاكل", HandsLocalTargetMatcher.bestMatch("ادخل على حل اشاكل", candidates)?.label)
    }

    @Test
    fun rejectsAmbiguousOrSearchOnlyTargets() {
        val search = listOf(HandsLocalTargetMatcher.Candidate("البحث في المحادثات"))
        assertNull(HandsLocalTargetMatcher.bestMatch("افتح حسون", search))
        assertNull(
            HandsLocalTargetMatcher.bestMatch(
                "اضغط على أدوات",
                listOf(
                    HandsLocalTargetMatcher.Candidate("أدوات بايثون"),
                    HandsLocalTargetMatcher.Candidate("أدوات صور"),
                ),
            ),
        )
    }
}
