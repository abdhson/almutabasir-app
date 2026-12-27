package com.openminis.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class ToolDetailPresentationTest {
    @Test
    fun `stale pager index is clamped when the tool list shrinks`() {
        assertEquals(3, ToolDetailPresentation.clampIndex(index = 4, itemCount = 4))
        assertEquals(0, ToolDetailPresentation.clampIndex(index = 4, itemCount = 0))
    }

    @Test
    fun `supervisor block sentinel is hidden from displayed tool output`() {
        assertEquals(
            "توقف قبل التنفيذ",
            ToolDetailPresentation.visibleOutput("<supervisor-block>توقف قبل التنفيذ"),
        )
    }

    @Test
    fun `value wrapper tags are removed from tool titles for display only`() {
        assertEquals(
            "قراءة الملف",
            ToolDetailPresentation.sanitizeTitle("<value#5e2c3703>\nقراءة الملف\n</value#5e2c3703>"),
        )
        assertEquals("Read file", ToolDetailPresentation.sanitizeTitle("Read file"))
    }
}
