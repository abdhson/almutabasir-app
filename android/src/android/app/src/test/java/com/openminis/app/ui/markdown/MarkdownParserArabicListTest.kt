package com.openminis.app.ui.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownParserArabicListTest {
    @Test
    fun `asterisk bullets remain a list for Arabic text`() {
        val blocks = MarkdownParser.parse("* البند الأول\n* البند الثاني")

        assertEquals(1, blocks.size)
        val list = blocks.single() as? MarkdownParser.Block.BulletList
        assertTrue("expected an Arabic bullet list, got $blocks", list != null)
        assertEquals(listOf("البند الأول", "البند الثاني"), list?.items?.map { it.content })
    }
}
