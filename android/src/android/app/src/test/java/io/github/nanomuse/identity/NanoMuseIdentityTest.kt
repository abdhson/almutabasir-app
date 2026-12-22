package io.github.nanomuse.identity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NanoMuseIdentityTest {
    @Test fun `legacy default brand names are normalized without touching custom names`() {
        val legacy = "nano" + "Muse"
        assertTrue(NanoMuseIdentity.isLegacyDefaultName(legacy))
        assertTrue(NanoMuseIdentity.isLegacyDefaultName("  " + legacy.lowercase() + "  "))
        assertFalse(NanoMuseIdentity.isLegacyDefaultName("المُتَبَصِّر"))
        assertFalse(NanoMuseIdentity.isLegacyDefaultName("مساعدي الخاص"))

        assertEquals("المُتَبَصِّر", NanoMuseIdentity.displayName(legacy, "المُتَبَصِّر"))
        assertEquals("المُتَبَصِّر", NanoMuseIdentity.displayName("   ", "المُتَبَصِّر"))
        assertEquals("مساعدي الخاص", NanoMuseIdentity.displayName("مساعدي الخاص", "المُتَبَصِّر"))
    }

    @Test fun `default English personality body localizes to Arabic without altering custom text`() {
        val localized = NanoMuseIdentity.localizeDefaultBody(NanoMuseIdentity.DEFAULT_BODY_EN, "ar")
        assertEquals(NanoMuseIdentity.DEFAULT_BODY_AR, localized)

        val custom = "أجب باختصار شديد."
        assertEquals(custom, NanoMuseIdentity.localizeDefaultBody(custom, "ar"))
        assertEquals(NanoMuseIdentity.DEFAULT_BODY_EN, NanoMuseIdentity.localizeDefaultBody(NanoMuseIdentity.DEFAULT_BODY_EN, "en"))
    }
}
