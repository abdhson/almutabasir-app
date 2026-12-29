package com.openminis.app

import com.openminis.app.agent.SoulMetadata
import com.openminis.app.data.UpdateChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnerLinksTest {
    @Test
    fun `identity and owner links use ALMUTABASIR destinations`() {
        assertEquals("ALMUTABASIR", SoulMetadata.DEFAULT.name)
        assertTrue(OwnerLinks.TELEGRAM.startsWith("https://t.me/"))
        assertEquals("https://t.me/master_abdo", OwnerLinks.TELEGRAM)
        assertEquals("https://www.tiktok.com/@abdlsamea", OwnerLinks.TIKTOK)
        assertEquals("https://www.facebook.com/bdalsmyhajmhmd", OwnerLinks.FACEBOOK)
        assertEquals(OwnerLinks.TELEGRAM, UpdateChecker.RELEASES_URL)
        listOf(OwnerLinks.TELEGRAM, OwnerLinks.TIKTOK, OwnerLinks.FACEBOOK).forEach { link ->
            assertFalse(link.contains("nanomuse.cn", ignoreCase = true))
            assertFalse(link.contains("github.com", ignoreCase = true))
        }
    }
}
