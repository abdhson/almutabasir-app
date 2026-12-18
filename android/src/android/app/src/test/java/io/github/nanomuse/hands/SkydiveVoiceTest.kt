package io.github.nanomuse.hands

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SkydiveVoiceTest {
    @Test fun `fast path maps back home volume and app launch without a model`() {
        assertEquals("back", SkydiveVoiceController.fastIntent("رجوع")?.type)
        assertEquals("home", SkydiveVoiceController.fastIntent("الشاشة الرئيسية")?.type)
        assertEquals("volume_up", SkydiveVoiceController.fastIntent("ارفع الصوت")?.type)
        assertEquals("volume_down", SkydiveVoiceController.fastIntent("volume down")?.type)
        assertEquals("volume_mute", SkydiveVoiceController.fastIntent("mute")?.type)
        assertEquals("خرائط", SkydiveVoiceController.fastIntent("افتح خرائط")?.app)
        assertNull(SkydiveVoiceController.fastIntent("ابحث عن مطعم قريب"))
    }

    @Test fun `compact JSON action chain is parsed with ids and ordered steps`() {
        val steps = SkydiveVoiceController.parseActions(
            """{"actions":[{"type":"tap","id":2},{"type":"type","id":5,"text":"hello"},{"type":"wait"}]}""",
        )
        assertEquals(3, steps.size)
        assertEquals(SkydiveVoiceController.Step("tap", id = 2), steps[0])
        assertEquals("hello", steps[1].text)
        assertEquals("wait", steps[2].type)
    }

    @Test fun `single JSON action is accepted but unsupported and oversized chains are rejected`() {
        assertEquals("home", SkydiveVoiceController.parseActions("""{"type":"home"}""").single().type)
        assertThrows(IllegalArgumentException::class.java) {
            SkydiveVoiceController.parseActions("""{"actions":[{"type":"pay"}]}""")
        }
        val tooMany = (1..9).joinToString(",") { "{\"type\":\"back\"}" }
        assertThrows(IllegalArgumentException::class.java) {
            SkydiveVoiceController.parseActions("{\"actions\":[$tooMany]}")
        }
    }
}
