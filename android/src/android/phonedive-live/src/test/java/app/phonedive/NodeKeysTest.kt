package app.phonedive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NodeKeysTest {
    private fun edit(text: String, start: Int, end: Int, key: String) = NodeKeys.edit(FieldText(text, start, end), key)

    @Test fun deletesAtTheCaretOrTheSelection() {
        assertEquals(FieldText("helo", 2, 2), edit("hello", 3, 3, "backspace"))
        assertEquals(FieldText("helo", 3, 3), edit("hello", 3, 3, "delete"))
        assertEquals(FieldText("ho", 1, 1), edit("hello", 4, 1, "backspace"))
        assertEquals(FieldText("ho", 1, 1), edit("hello", 1, 4, "delete"))
        assertEquals(FieldText("مرحب", 4, 4), edit("مرحبا", 5, 5, "backspace"))
        assertEquals(FieldText("hi", 2, 2), edit("hi😀", 4, 4, "backspace"))
    }

    @Test fun staysInsideTheText() {
        assertEquals(FieldText("", 0, 0), edit("", 0, 0, "backspace"))
        assertEquals(FieldText("ab", 0, 0), edit("ab", 0, 0, "backspace"))
        assertEquals(FieldText("ab", 2, 2), edit("ab", 2, 2, "delete"))
        assertEquals(FieldText("ab", 0, 0), edit("ab", 0, 0, "left"))
        assertEquals(FieldText("ab", 2, 2), edit("ab", 2, 2, "right"))
        // The app does not tell where the caret is.
        assertEquals(FieldText("a", 1, 1), edit("ab", -1, -1, "backspace"))
        assertEquals(FieldText("a", 1, 1), edit("ab", 0, 9, "backspace"))
    }

    @Test fun movesTheCaret() {
        assertEquals(FieldText("hello", 2, 2), edit("hello", 3, 3, "left"))
        assertEquals(FieldText("hello", 1, 1), edit("hello", 1, 3, "left"))
        assertEquals(FieldText("hello", 3, 3), edit("hello", 1, 3, "right"))
        assertEquals(FieldText("one\ntwo\nsix", 4, 4), edit("one\ntwo\nsix", 6, 6, "home"))
        assertEquals(FieldText("one\ntwo\nsix", 7, 7), edit("one\ntwo\nsix", 5, 5, "end"))
        assertEquals(FieldText("one", 0, 0), edit("one", 0, 0, "home"))
        assertEquals(FieldText("one", 0, 3), edit("one", 1, 1, "select_all"))
        assertNull(edit("one", 1, 1, "undo"))
    }
}
