package com.denser.hyphen.state

import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.testing.Edit
import com.denser.hyphen.testing.EditorDriver
import com.denser.hyphen.testing.StyleName
import kotlin.test.Test
import kotlin.test.assertEquals

/** Line starts and ends, including the first line of a text that begins with a line break. */
class LineBoundsTest {

    @Test
    fun lineStartOfEveryOffset() {
        val text = "\nab\n\ncd"
        //          0 12 3 4 56   offsets; lines start at 0, 1, 4, 5
        val expected = listOf(0, 1, 1, 1, 4, 5, 5, 5)
        assertEquals(expected, (0..text.length).map { BlockStyleManager.lineStartAt(text, it) })
    }

    @Test
    fun lineStartNeverComesAfterTheOffset() {
        for (text in listOf("", "\n", "\n\n", "a", "a\n", "\na", "ab\ncd\n")) {
            for (index in 0..text.length) {
                val start = BlockStyleManager.lineStartAt(text, index)
                val end = BlockStyleManager.lineEndAt(text, index)
                assertEquals(true, start <= index && index <= end, "\"$text\" at $index: $start..$end")
            }
        }
    }

    @Test
    fun headingOnAnEmptyFirstLineDoesNotThrow() {
        // The text is one line break; the caret is on the empty first line.
        val driver = EditorDriver("")
        driver.apply(Edit.Enter(0))
        driver.apply(Edit.ToggleStyle(0, 0, StyleName.H5))
        driver.apply(Edit.Insert(0, "title"))
        assertEquals("##### title\n", driver.state.toMarkdown())
    }

    @Test
    fun headingAfterDeletingEverythingButALineBreakDoesNotThrow() {
        val driver = EditorDriver("https://example.com/a_b\n---\n")
        driver.apply(Edit.Delete(0, 27))
        driver.apply(Edit.ToggleStyle(0, 0, StyleName.H4))
        assertEquals(emptyList(), driver.state.spans.filter { it.style is MarkupStyle.H4 })
    }

    @Test
    fun typingOnAnEmptyFirstLineStaysOnThatLine() {
        val driver = EditorDriver("\n# heading\n")
        driver.apply(Edit.Insert(0, "x"))
        assertEquals("x\n# heading\n", driver.state.toMarkdown())
    }
}
