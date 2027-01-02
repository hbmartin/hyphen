package com.denser.hyphen.state

import com.denser.hyphen.model.MarkupStyle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Two things a state answers about the note as a whole: whether its text starts the
 * note, which is where front matter may stand, and which of its raw blocks are tables.
 */
class NoteStartAndTablesTest {

    private fun raw(state: HyphenTextState): List<String> =
        state.spans.mapNotNull { (it.style as? MarkupStyle.Passthrough)?.rawMarkdown }

    @Test
    fun frontMatterIsReadOnlyWhereTheNoteStarts() {
        val source = "---\na: b\n---\n\nx\n"
        val state = HyphenTextState(source)
        assertEquals(listOf("---\na: b\n---"), raw(state))

        // The same text further down a note is two rules around a line of text.
        state.setStartsNote(false)
        assertEquals(listOf("---", "---"), raw(state))
        assertEquals(source, state.text)
        assertEquals(source, state.toMarkdown())

        state.setStartsNote(true)
        assertEquals(listOf("---\na: b\n---"), raw(state))
        assertEquals(source, state.toMarkdown())
    }

    @Test
    fun sayingTheSameAgainOrForTextWithoutDashesReadsNothingAgain() {
        val state = HyphenTextState("plain *text*\n")
        val before = state.spans
        state.setStartsNote(false)
        assertEquals(before, state.spans)
        state.setStartsNote(false)
        assertEquals(before, state.spans)
        assertEquals("plain *text*\n", state.toMarkdown())
    }

    @Test
    fun theTablesOfANoteAreListedInOrderWithWhereTheyStand() {
        val source = "x\n\n| a | b |\n| - | - |\n| 1 | 2 |\n\n```\n| no | table |\n| - | - |\n```\n\n| c |\n| - |\n"
        val state = HyphenTextState(source)
        val tables = state.tables
        assertEquals(listOf(3 to 32, 68 to 79), tables.map { it.start to it.end })
        assertEquals("| a | b |\n| - | - |\n| 1 | 2 |", state.text.substring(tables[0].start, tables[0].end))
        assertEquals("| c |\n| - |", state.text.substring(tables[1].start, tables[1].end))
        assertEquals(listOf(2, 1), tables.map { it.table.columnCount })
    }

    @Test
    fun aNoteWithoutTablesListsNone() {
        assertTrue(HyphenTextState("plain").tables.isEmpty())
        assertTrue(HyphenTextState("```\n| a |\n| - |\n```\n").tables.isEmpty())
        assertTrue(HyphenTextState("").tables.isEmpty())
    }

    @Test
    fun aRuleIsPutOnALineOfItsOwn() {
        fun withRuleAt(source: String, at: Int): String {
            val state = HyphenTextState(source)
            state.moveCaretTo(at)
            state.insertHorizontalRule()
            assertEquals(state.text.indexOf("---\n") + 4, state.selection.start, source)
            assertTrue(state.canUndo, source)
            return state.text
        }
        assertEquals("---\n", withRuleAt("", 0))
        assertEquals("---\nab", withRuleAt("ab", 0))
        assertEquals("ab\n\n---\n", withRuleAt("ab", 2))
        assertEquals("a\n\n---\nb", withRuleAt("ab", 1))
        // Right under a line of text: one more line end, so the rule is no underline.
        assertEquals("ab\n\n---\n", withRuleAt("ab\n", 3))
        assertEquals("ab\n\n---\ncd", withRuleAt("ab\ncd", 3))
        // Under an empty line, or one that holds only spaces: nothing more.
        assertEquals("ab\n\n---\n", withRuleAt("ab\n\n", 4))
        assertEquals("ab\n  \n---\ncd", withRuleAt("ab\n  \ncd", 6))
        assertEquals("ab\n\t\n---\ncd", withRuleAt("ab\n\t\ncd", 5))
    }
}
