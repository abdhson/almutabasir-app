package com.openminis.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class AttachmentMetadataXmlTest {
    @Test
    fun `escapes all XML attribute metacharacters and whitespace controls`() {
        assertEquals(
            "a&amp;b&lt;c&gt;&quot;d&apos;e&#9;&#10;&#13;",
            AttachmentMetadataXml.escapeAttribute("a&b<c>\"d'e\t\n\r"),
        )
    }

    @Test
    fun `drops invalid XML 1 point 0 control characters and preserves unicode`() {
        assertEquals("report📎.txt", AttachmentMetadataXml.escapeAttribute("report\u0000📎.txt"))
    }
}
