package app.phonedive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CommandsTest {
    @Test
    fun parsesDeterministicToolCommandsAndAliases() {
        val c1 = Grammar.parse("""tap "Send"""")
        assertNotNull(c1); assertEquals("tap", c1!!.verb); assertEquals("Send", c1.text)

        val c2 = Grammar.parse("tap #3")
        assertNotNull(c2); assertEquals("tap", c2!!.verb); assertEquals(3, c2.ref)

        val c3 = Grammar.parse("tap 500 300")
        assertNotNull(c3); assertEquals(listOf(500, 300), c3!!.nums)

        val c4 = Grammar.parse("tap Settings")
        assertNotNull(c4); assertEquals("Settings", c4!!.text)

        val c5 = Grammar.parse("""long "مرحبا"""")
        assertNotNull(c5); assertEquals("long", c5!!.verb); assertEquals("مرحبا", c5.text)

        val c6 = Grammar.parse("""double "Like"""")
        assertNotNull(c6); assertEquals("double", c6!!.verb); assertEquals("Like", c6.text)

        val c7 = Grammar.parse("""open "WhatsApp" -> "Chats"""")
        assertNotNull(c7); assertEquals("open", c7!!.verb); assertEquals("WhatsApp", c7.text); assertEquals("Chats", c7.word)

        val c8 = Grammar.parse("open Google Maps")
        assertNotNull(c8); assertEquals("open", c8!!.verb); assertEquals("Google Maps", c8.text)

        val c9 = Grammar.parse("""appsearch "Almosafer" -> "Riyadh"""")
        assertNotNull(c9); assertEquals("appsearch", c9!!.verb); assertEquals("Almosafer", c9.text); assertEquals("Riyadh", c9.word)

        // Regression test (#8): unquoted appsearch must extract token text, never Token.toString()
        val c10 = Grammar.parse("appsearch Almosafer -> Riyadh")
        assertNotNull(c10); assertEquals("appsearch", c10!!.verb); assertEquals("Almosafer", c10.text); assertEquals("Riyadh", c10.word)

        val c11 = Grammar.parse("""search "Dubai hotels"""")
        assertNotNull(c11); assertEquals("search", c11!!.verb); assertEquals("Dubai hotels", c11.text)

        val c12 = Grammar.parse("""replace "Almosafer" #2""")
        assertNotNull(c12); assertEquals("replace", c12!!.verb); assertEquals("Almosafer", c12.text); assertEquals(2, c12.ref)

        val c13 = Grammar.parse("""type_enter "Amman flights" -> "Search"""")
        assertNotNull(c13); assertEquals("type_enter", c13!!.verb); assertEquals("Amman flights", c13.text); assertEquals("Search", c13.word)

        val c14 = Grammar.parse("""scroll_until "Privacy" down""")
        assertNotNull(c14); assertEquals("scroll_until", c14!!.verb); assertEquals("Privacy", c14.text); assertEquals("down", c14.word)

        val c15 = Grammar.parse("""wait_for "Results" 5000""")
        assertNotNull(c15); assertEquals("wait_for", c15!!.verb); assertEquals("Results", c15.text); assertEquals(listOf(5000), c15.nums)

        val c16 = Grammar.parse("""whatsapp "+962791234567" "مرحبا كيفك"""")
        assertNotNull(c16); assertEquals("whatsapp", c16!!.verb); assertEquals("+962791234567", c16.text); assertEquals("مرحبا كيفك", c16.word)

        val c17 = Grammar.parse("""mail "omar@example.com" "Demo" "Ready now"""")
        assertNotNull(c17); assertEquals("mail", c17!!.verb); assertEquals("omar@example.com", c17.text); assertEquals("Demo", c17.word); assertEquals("Ready now", c17.extra)

        val c18 = Grammar.parse("""call "+962791234567"""")
        assertNotNull(c18); assertEquals("call", c18!!.verb); assertEquals("+962791234567", c18.text)

        val c19 = Grammar.parse("""set_clip "123456"""")
        assertNotNull(c19); assertEquals("set_clip", c19!!.verb); assertEquals("123456", c19.text)

        assertEquals("hide_keyboard", Grammar.parse("hide_keyboard")?.verb)
        assertEquals("device_info", Grammar.parse("device_info")?.verb)
        assertEquals("device_info", Grammar.parse("status")?.verb)
        assertEquals("list_apps", Grammar.parse("list_apps")?.verb)
        assertEquals("", Grammar.parse("list_apps")?.text)
        assertEquals("المسافر", Grammar.parse("""list_apps "المسافر"""")?.text)
        assertEquals("mute", Grammar.parse("volume mute")?.text)
        assertEquals("scroll_until", Grammar.parse("""find "Battery" up""")?.verb)
        assertEquals("replace", Grammar.parse("""rewrite "Fixed" #3""")?.verb)
        assertEquals("mail", Grammar.parse("""email "a@b.com" "Subj"""")?.verb)
        assertEquals("back", Grammar.parse("back")?.verb)
        assertEquals("screenshot", Grammar.parse("screenshot")?.verb)
        assertEquals("screenshot", Grammar.parse("take_screenshot")?.verb)
        assertEquals("screenshot", Grammar.parse("capture_screen")?.verb)
    }

    @Test
    fun rejectsProseSentencesAndTrailingGarbage() {
        assertNull(Grammar.parse("open WhatsApp and send hi"))
        assertNull(Grammar.parse("""open "WhatsApp" and say hello"""))
        assertNull(Grammar.parse("open Almosafer to book a flight"))
        assertNull(Grammar.parse("tap the blue button please"))
        assertNull(Grammar.parse("tap #3 then type hello"))
        assertNull(Grammar.parse("back to the home screen"))
        assertNull(Grammar.parse("scroll down until you see it"))
        assertNull(Grammar.parse("type hello and press enter"))
        assertNull(Grammar.parse("call +962791234567 and tell him hi"))
        assertNull(Grammar.parse("appsearch Almosafer"))
    }
}
