package com.denser.hyphen.markdown

import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.testing.Edit
import com.denser.hyphen.testing.EditorDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A checkbox needs a space before it and a space (or the end of the line) after it.
 * Anything else is ordinary text, and must neither throw nor change on save.
 */
class CheckboxMarkerTest {

    /**
     * The editor keeps a parser failure and opens the file as plain text. Plain text is
     * what most of these cases expect, so a kept failure has to fail them by itself.
     */
    private fun open(source: String) = HyphenTextState(initialText = source).also {
        assertNull(it.parseFailure, "parser failure on ${source.quoted()}")
    }

    private fun stylesOf(source: String): List<MarkupStyle> = open(source).spans.map { it.style }

    @Test
    fun checkboxTouchingTheMarkerIsPlainText() {
        for (source in listOf(
            "-[ ] milk",
            "-[ ] milk\n",
            "-[x] milk",
            "*[ ] milk",
            "+[X] milk",
            "1.[ ] milk",
            "1)[x] milk",
            "-[ ]",
            "-[ ] ",
            "> -[ ] milk",
            "- -[ ] milk",
            "  -[ ] milk",
            "-[ ] # not a heading",
        )) {
            val state = open(source)
            assertEquals(source, state.text, "text of ${source.quoted()}")
            assertEquals(source, state.toMarkdown(), "save of ${source.quoted()}")
            assertTrue(
                state.spans.none {
                    it.style is MarkupStyle.CheckboxUnchecked || it.style is MarkupStyle.CheckboxChecked
                },
                "no checkbox in ${source.quoted()}",
            )
        }
    }

    @Test
    fun touchingCheckboxIsNotAListItem() {
        // GFM reads the whole line as a paragraph, so "# x" after it is not a heading.
        assertEquals(emptyList(), stylesOf("-[ ] # not a heading"))
    }

    @Test
    fun spacedCheckboxIsStillACheckbox() {
        assertEquals(listOf<MarkupStyle>(MarkupStyle.CheckboxUnchecked), stylesOf("- [ ] milk"))
        assertEquals(listOf<MarkupStyle>(MarkupStyle.CheckboxChecked), stylesOf("- [x] milk"))
        assertEquals(listOf<MarkupStyle>(MarkupStyle.CheckboxChecked), stylesOf("- [X] milk"))
    }

    @Test
    fun checkboxWithoutFollowingSpaceIsAListItemWithText() {
        // GFM: a list item whose text starts with "[ ]milk".
        val state = open("- [ ]milk")
        assertEquals("- [ ]milk", state.toMarkdown())
        assertEquals(listOf<MarkupStyle>(MarkupStyle.BulletList), state.spans.map { it.style })
    }

    @Test
    fun manyLookAlikesOpenAndSaveUnchanged() {
        val source = buildString {
            repeat(200) { append("-[ ] a\n*[x] b\n1.[ ] c\n- [ ]d\n-\t[ ] e\n") }
        }
        assertEquals(source, open(source).toMarkdown())
    }

    @Test
    fun typingATouchingCheckboxDoesNotThrow() {
        val driver = EditorDriver("")
        "-[ ] milk".forEachIndexed { index, ch -> driver.apply(Edit.Insert(index, ch.toString())) }
        assertEquals("-[ ] milk", driver.state.toMarkdown())
    }

    @Test
    fun typingBracketsAfterABulletDoesNotThrow() {
        // The line passes through "- [", "- [ ", "- [ ]" on the way to a checkbox.
        val driver = EditorDriver("")
        "- [ ] milk".forEachIndexed { index, ch -> driver.apply(Edit.Insert(index, ch.toString())) }
        assertEquals("- [ ] milk", driver.state.toMarkdown())
        assertTrue(driver.state.spans.any { it.style is MarkupStyle.CheckboxUnchecked })
    }

    private fun String.quoted(): String = "\"" + replace("\n", "\\n") + "\""
}
