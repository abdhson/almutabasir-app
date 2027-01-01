package app.phonedive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class ConversationMemoryTest {
    private val now = 1_000_000_000L

    @Test
    fun keepsTheLastTwelveTurnsOldestFirst() {
        val m = ConversationMemory()
        for (i in 1..20) m.record(ConversationTurn("request $i", "App", "open \"App\"", "Done", now + i))
        val block = m.promptBlock(now + 30)
        assertEquals(12, m.size)
        assertFalse(block.contains("request 8\""))
        assertTrue(block.indexOf("request 9\"") in 0 until block.indexOf("request 20\""))
    }

    @Test
    fun longTurnsStayUnderTheSizeLimit() {
        val m = ConversationMemory()
        for (i in 1..12) m.record(ConversationTurn("$i " + "u".repeat(900), "App", "a".repeat(900), "s".repeat(900), now + i))
        val block = m.promptBlock(now + 30)
        assertTrue(block.length < ConversationMemory.MAX_CHARS + 200)
        assertTrue(block.contains("\"12 u"))
    }

    @Test
    fun oldTurnsAreNotUsed() {
        val m = ConversationMemory()
        m.record(ConversationTurn("request", "App", "open", null, now))
        assertEquals("", m.promptBlock(now + ConversationMemory.MAX_AGE_MS + 1))
    }

    @Test
    fun experimental24hPersistsAcrossSessionsAndExpiresAfterOneDay() {
        val dir = createTempDirectory("pd-mem-test").toFile()
        try {
            val file = ConversationMemory.storeFile(dir)
            var currentNow = now
            val writer = ConversationMemory(storeFile = file, is24hEnabled = { true }, clock = { currentNow })
            writer.record(ConversationTurn("book dentist", "Calendar", "created event", "Booked for 5pm", currentNow))
            currentNow += 6 * 60 * 60_000L // +6h
            writer.record(ConversationTurn("remind me", "Notes", "saved note", "Saved", currentNow))
            assertTrue(file.exists())

            // Simulate fresh app/service session 12h after first turn (still within 24h)
            val at12h = now + 12 * 60 * 60_000L
            val reader = ConversationMemory(storeFile = file, is24hEnabled = { true }, clock = { at12h })
            val block = reader.promptBlock(at12h)
            assertTrue(block.contains("book dentist"))
            assertTrue(block.contains("[12h ago]"))
            assertTrue(block.contains("remind me"))
            assertEquals(2, ConversationMemory.countStored(dir, at12h))

            // 25h after first turn (19h after second): first expired, second kept
            val at25h = now + 25 * 60 * 60_000L
            val afterExpiry = ConversationMemory(storeFile = file, is24hEnabled = { true }, clock = { at25h })
            val block25 = afterExpiry.promptBlock(at25h)
            assertFalse(block25.contains("book dentist"))
            assertTrue(block25.contains("remind me"))

            // Clearing removes both in-memory and disk store
            afterExpiry.clear()
            assertEquals(0, afterExpiry.size)
            assertFalse(file.exists())
            assertEquals(0, ConversationMemory.countStored(dir, at25h))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun disabled24hModeDoesNotWriteOrUseOldTurns() {
        val dir = createTempDirectory("pd-mem-off-test").toFile()
        try {
            val file = ConversationMemory.storeFile(dir)
            val m = ConversationMemory(storeFile = file, is24hEnabled = { false }, clock = { now })
            m.record(ConversationTurn("quick check", "Settings", "opened", "Done", now))
            assertFalse(file.exists())
            assertEquals("", m.promptBlock(now + ConversationMemory.MAX_AGE_MS + 1000L))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aConfirmAnswerStaysInItsLiveTurn() {
        val m = ConversationMemory()
        val r = LiveTurnRecorder()
        r.begin(nowMs = now)
        r.heard("install the coffee app")
        assertNull(r.turn(""))
        r.did("open \"App Store\"\ntap \"Search\"")
        m.record(r.turn("App Store")!!)
        r.begin(isConfirmAnswer = true, nowMs = now + 5)
        r.heard("yes")
        r.did("tap \"Get\"")
        val t = r.turn("App Store")!!
        m.record(t)
        assertEquals(1, m.size)
        assertEquals("install the coffee app", t.userText)
        assertEquals("open \"App Store\"; tap \"Search\"; tap \"Get\"", t.summary)
        r.begin(nowMs = now + 9)
        r.heard("open it")
        r.did("tap \"Open\"")
        m.record(r.turn("")!!)
        assertEquals(2, m.size)
    }

    @Test
    fun splitsCommandsOutsideQuotes() {
        assertEquals(listOf("back", "tap 951 525", "type \"a | b; c\""), Grammar.splitCommands("back | tap 951 525\ntype \"a | b; c\""))
    }
}
