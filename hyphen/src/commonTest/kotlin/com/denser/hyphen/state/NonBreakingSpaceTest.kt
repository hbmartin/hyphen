package com.denser.hyphen.state

import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.testing.Edit
import com.denser.hyphen.testing.EditorDriver
import com.denser.hyphen.ui.internal.VisualEdit
import com.denser.hyphen.ui.internal.VisualTransform
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * A non-breaking space in a file is the file's own character (review fault 7). The editor
 * used to keep one of its own at the end of a line and to turn every one into a space on
 * save. Now the space at the end of a line stays a space, and is only drawn as a
 * non-breaking one.
 */
class NonBreakingSpaceTest {

    private val nbsp = '\u00A0'

    // ---- the file's own ------------------------------------------------------------

    @Test
    fun aNonBreakingSpaceIsSavedAsItIs() {
        for (source in listOf(
            "10${nbsp}km\n",
            "end of line$nbsp\nnext\n",
            "- item$nbsp\n- other\n",
            "`${nbsp}b$nbsp`\n",
            "*${nbsp}a$nbsp*\n",
            "[link](/url$nbsp\"title\")\n",
            "# Title$nbsp\n",
            "> quote$nbsp\n",
        )) {
            assertEquals(source, HyphenTextState(source).toMarkdown())
        }
    }

    @Test
    fun itStaysInTheTextOnScreen() {
        assertEquals("10${nbsp}km\n", HyphenTextState("10${nbsp}km\n").text)
        assertEquals("Title$nbsp\n", HyphenTextState("# Title$nbsp\n").text)
        assertEquals("- item$nbsp\n", HyphenTextState("- item$nbsp\n").text)
    }

    @Test
    fun theTextPropertyShowsIt() {
        assertEquals("10${nbsp}km", HyphenTextState("10${nbsp}km").text)
    }

    @Test
    fun movingTheCaretChangesNothing() {
        val driver = EditorDriver("a${nbsp}b c$nbsp\nnext$nbsp")
        val before = driver.state.text
        for (position in 0..before.length) {
            driver.apply(Edit.Select(position, position))
            assertEquals(before, driver.state.text)
        }
        assertEquals("a${nbsp}b c$nbsp\nnext$nbsp", driver.state.toMarkdown())
    }

    @Test
    fun typingNextToOneKeepsIt() {
        val driver = EditorDriver("10${nbsp}km\n")
        driver.apply(Edit.Insert(5, "s"))
        driver.apply(Edit.Insert(0, "x"))
        assertEquals("x10${nbsp}kms\n", driver.state.toMarkdown())
    }

    // ---- the editor's own spaces ---------------------------------------------------

    @Test
    fun enterLeavesAPlainSpaceAtTheEndOfTheLine() {
        val driver = EditorDriver("- item")
        driver.apply(Edit.Enter(6))
        assertEquals("- item\n- ", driver.state.textFieldState.text.toString())
        assertFalse(driver.state.textFieldState.text.contains(nbsp))
        assertEquals("- item\n- ", driver.state.toMarkdown())
    }

    @Test
    fun aTypedSpaceAtTheEndOfALineStaysASpace() {
        val driver = EditorDriver("one\ntwo")
        driver.apply(Edit.Insert(3, " "))
        driver.apply(Edit.Insert(8, " "))
        assertEquals("one \ntwo ", driver.state.textFieldState.text.toString())
        assertEquals("one \ntwo ", driver.state.toMarkdown())
    }

    // ---- what is drawn -------------------------------------------------------------

    private fun lineEndEdits(text: String, spans: List<MarkupStyleRange> = emptyList()): List<VisualEdit> =
        VisualTransform.buildEdits(text, spans).filter { it.replacement == "\u00A0" }

    @Test
    fun aSpaceAtTheEndOfALineIsDrawnAsANonBreakingSpace() {
        assertEquals(
            listOf(VisualEdit(3, 4, "\u00A0"), VisualEdit(8, 9, "\u00A0")),
            lineEndEdits("one \ntwo "),
        )
        // Only the last of several, and no other space.
        assertEquals(listOf(VisualEdit(4, 5, "\u00A0")), lineEndEdits("a b  \nc d"))
        assertEquals(emptyList(), lineEndEdits("a b\nc d"))
        assertEquals(emptyList(), lineEndEdits(""))
        assertEquals(listOf(VisualEdit(0, 1, "\u00A0")), lineEndEdits(" "))
        assertEquals(listOf(VisualEdit(0, 1, "\u00A0"), VisualEdit(2, 3, "\u00A0")), lineEndEdits(" \n "))
    }

    @Test
    fun theEditsStayInOrderAmongTheOthers() {
        val state = HyphenTextState("# Title \n- item \n> \nlast ")
        val text = state.text
        assertEquals("Title \n- item \n> \nlast ", text)
        val edits = VisualTransform.buildEdits(text, state.spans, bulletMarker = '•')
        assertEquals(edits.sortedBy { it.start }.map { it.start }, edits.map { it.start })
        // After "Title", after "item" and after "last"; the quote's own space is hidden.
        assertEquals(listOf(5, 13, 22), edits.filter { it.replacement == "\u00A0" }.map { it.start })
    }

    @Test
    fun aSpaceAnotherEditReplacesIsLeftToIt() {
        // The space of an empty quote line is hidden with its marker; the space that ends an
        // empty task item is part of the drawn checkbox.
        val quote = "> "
        assertEquals(
            emptyList(),
            lineEndEdits(quote, listOf(MarkupStyleRange(MarkupStyle.Blockquote, 0, 2))),
        )
        val task = "- [ ] \nnext"
        assertEquals(
            emptyList(),
            lineEndEdits(task, listOf(MarkupStyleRange(MarkupStyle.CheckboxUnchecked, 0, 6))),
        )
    }
}
