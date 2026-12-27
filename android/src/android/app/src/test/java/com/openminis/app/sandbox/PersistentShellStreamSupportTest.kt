package com.openminis.app.sandbox

import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersistentShellStreamSupportTest {
    @Test
    fun `command output capture is bounded and signals truncation`() {
        val capture = BoundedCommandOutput(maxChars = 256)
        capture.append("A".repeat(300))
        capture.append("TAIL")

        val result = capture.snapshot()
        assertTrue(capture.isTruncated)
        assertTrue(result.length <= 256)
        assertTrue(result.startsWith("A"))
        assertTrue(result.contains("output truncated"))
        assertTrue(result.endsWith("TAIL"))
    }

    @Test
    fun `live output waits for a complete line across reads`() {
        val lines = CompleteLineBuffer(maxLineChars = 128)
        assertTrue(lines.append("API_KEY=secret-part").isEmpty())
        assertEquals(
            listOf("API_KEY=secret-part-two", "done"),
            lines.append("-two\ndone\n"),
        )
        assertTrue(lines.finish().isEmpty())
    }

    @Test
    fun `overlong live line is bounded and replaced by explicit notice`() {
        val lines = CompleteLineBuffer(maxLineChars = 4)
        assertEquals(
            listOf("[Long terminal line omitted from live stream]"),
            lines.append("12345\n"),
        )
        assertFalse(lines.finish().isNotEmpty())
    }

    @Test
    fun `utf8 decoder preserves arabic character split across reads`() {
        val encoded = "ع".toByteArray(StandardCharsets.UTF_8)
        val decoder = StreamingUtf8Decoder()

        assertEquals("", decoder.decode(encoded, 1))
        assertEquals("", decoder.decode(byteArrayOf(), 0))
        assertEquals("ع", decoder.decode(encoded.copyOfRange(1, encoded.size), encoded.size - 1))
        assertEquals("", decoder.finish())
    }
}
