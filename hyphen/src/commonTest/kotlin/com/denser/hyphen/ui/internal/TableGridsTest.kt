package com.denser.hyphen.ui.internal

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.ui.style.HyphenStyleConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a table's grid needs that is not drawing: where the caret goes, the text of a cell, the columns shown. */
class TableGridsTest {

    private val config = HyphenStyleConfig()

    // "above" is 0..5, the empty line is at 6, the table is 7..36, the empty line under it is at 37.
    private val note = "above\n\n| a | b |\n| - | - |\n| 1 | 2 |\n\nbelow\n"

    private fun move(source: String, before: TextRange, after: TextRange): TextRange? {
        val state = HyphenTextState(source)
        return TableGrids.stepOver(state.text, state.spans, before, after)
    }

    private fun move(source: String, before: Int, after: Int) = move(source, TextRange(before), TextRange(after))

    @Test
    fun theNoteHasItsTableWhereTheTestsSayItIs() {
        val table = HyphenTextState(note).tables.single()
        assertEquals(7, table.start)
        assertEquals(36, table.end)
    }

    @Test
    fun aMoveIntoATableFromAboveLandsOnTheLineUnderIt() {
        assertEquals(TextRange(37), move(note, 6, 7), "onto its first character")
        assertEquals(TextRange(37), move(note, 6, 20), "into the middle of it")
        assertEquals(TextRange(37), move(note, 0, 36), "onto its last character")
    }

    @Test
    fun aMoveIntoATableFromBelowLandsAtTheEndOfTheLineOverIt() {
        assertEquals(TextRange(6), move(note, 37, 36))
        assertEquals(TextRange(6), move(note, 40, 20))
        assertEquals(TextRange(6), move(note, 37, 7))
    }

    @Test
    fun aMoveThatStaysOutsideStands() {
        assertNull(move(note, 0, 3))
        assertNull(move(note, 6, 37))
        assertNull(move(note, 37, 6))
        assertNull(move(note, 3, 40))
    }

    @Test
    fun onceTheSelectionTouchesTheTableEveryMoveStands() {
        assertNull(move(note, 7, 8), "from its first character")
        assertNull(move(note, 20, 30))
        assertNull(move(note, 36, 20), "from its last character")
        assertNull(move(note, TextRange(3, 20), TextRange(20)), "from a selection that reached into it")
    }

    @Test
    fun aSelectionThatReachesIntoATableFromOutsideStands() {
        assertNull(move(note, TextRange(3), TextRange(3, 20)))
        assertNull(move(note, TextRange(40), TextRange(20, 40)))
        assertNull(move(note, TextRange(3), TextRange(3, 40)), "across the whole of it")
    }

    @Test
    fun aSelectionMadeInsideATableFromOutsideIsACaretOutsideIt() {
        // A double click on a grid would select a word of the source under it.
        assertEquals(TextRange(37), move(note, TextRange(3), TextRange(9, 10)))
        assertEquals(TextRange(6), move(note, TextRange(40), TextRange(9, 10)))
    }

    @Test
    fun atTheStartAndTheEndOfTheTextTheCaretLandsOnTheTablesEdge() {
        val first = "| a |\n| - |\n\nbelow"
        assertEquals(TextRange(0), move(first, 14, 3), "there is no line over it")
        val last = "above\n\n| a |\n| - |"
        assertEquals(TextRange(last.length), move(last, 2, 9), "there is no line under it")
    }

    @Test
    fun onlyATableIsSteppedOver() {
        assertNull(move("above\n\n```\ncode\n```\n\nbelow", 2, 12), "a code block")
        assertNull(move("above\n\n| not | a table |\n| just | text |\n\nbelow", 2, 12), "lines with pipes and no row of dashes")
        assertNull(move("above\n\n<div>\n| a |\n| - |\n</div>\n\nbelow", 2, 16), "a table written inside HTML is HTML")
    }

    // ---- the text of a cell -----------------------------------------------------------

    private fun cell(source: String, header: Boolean = false): AnnotatedString = TableGrids.cellText(source, config, header)

    private fun AnnotatedString.styled(): List<String> =
        spanStyles.map { text.substring(it.start, it.end) }

    @Test
    fun aCellShowsItsMarkdownRead() {
        val bold = cell("**bold** and *it*")
        assertEquals("bold and it", bold.text)
        assertEquals(listOf("bold", "it"), bold.styled())
        assertEquals(config.inline.bold, bold.spanStyles[0].item)
        assertEquals(config.inline.italic, bold.spanStyles[1].item)

        val code = cell("`x | y`")
        assertEquals("x | y", code.text)
        assertEquals(config.code.inlineStyle, code.spanStyles.single().item)

        val link = cell("see [the page](https://example.com)")
        assertEquals("see the page", link.text)
        assertEquals(listOf("the page"), link.styled())
        assertEquals(config.link, link.spanStyles.single().item)

        assertEquals("gone", cell("~~gone~~").text)
        assertEquals(config.inline.strikethrough, cell("~~gone~~").spanStyles.single().item)
    }

    @Test
    fun aCellWithoutMarkdownIsItsText() {
        assertEquals("plain text", cell("plain text").text)
        assertTrue(cell("plain text").spanStyles.isEmpty())
        assertEquals("", cell("").text)
        assertEquals("12.50", cell("12.50").text)
    }

    @Test
    fun whatStartsABlockElsewhereIsTextInACell() {
        for (source in listOf("# not a heading", "- not an item", "1. not an item", "> not a quote", "---", "- [ ] not a task")) {
            assertEquals(source, cell(source).text, source)
        }
        assertEquals("# bold", cell("# **bold**").text, "and the Markdown after it is still read")
    }

    @Test
    fun aBackslashBeforeAMarkerIsNotShown() {
        assertEquals("a * b", cell("a \\* b").text)
        assertEquals("*not italic*", cell("\\*not italic\\*").text)
    }

    @Test
    fun whatTheEditorKeepsAsSourceIsShownAsWritten() {
        assertEquals("one<br>two", cell("one<br>two").text, "HTML is text")
        val image = cell("see ![alt](pic.png)")
        assertEquals("see ![alt](pic.png)", image.text)
        assertEquals(listOf("![alt](pic.png)"), image.styled())
        assertEquals(config.code.inlineStyle, image.spanStyles.single().item)
    }

    @Test
    fun aHeaderCellHasTheHeaderStyleUnderItsOwn() {
        val header = cell("Name *here*", header = true)
        assertEquals("Name here", header.text)
        assertEquals(config.tables.headerStyle, header.spanStyles.first().item)
        assertEquals(0, header.spanStyles.first().start)
        assertEquals(header.text.length, header.spanStyles.first().end)
        assertEquals(listOf("Name here", "here"), header.styled())
        assertTrue(cell("", header = true).spanStyles.isEmpty())
    }

    @Test
    fun everyCellOfATableGetsItsText() {
        val table = assertNotNull(HyphenTextState("| A | B |\n| - | - |\n| **1** |\n| 3 | `4` |\n").tables.singleOrNull()).table
        val texts = TableGrids.cellTexts(table, config)
        assertEquals(listOf(listOf("A", "B"), listOf("1", ""), listOf("3", "4")), texts.map { row -> row.map { it.text } })
    }

    @Test
    fun aTableIsReadOnceWhileItsSourceStays() {
        val cache = TableGrids.Cache()
        val source = "| a |\n| - |\n| 1 |"
        val table = assertNotNull(cache.tableOf(source))
        assertTrue(table === cache.tableOf(source))
        assertNull(cache.tableOf("| a |\n| 1 |"), "no row of dashes")
        assertNull(cache.tableOf("```\n| a |\n| - |\n```"), "a code block with a table in it")
        assertNull(cache.tableOf("---\n---"), "empty front matter")
        assertNull(cache.tableOf("Title\n---"), "a heading with a line of dashes under it")
    }

    // ---- the columns shown ------------------------------------------------------------

    private val widths = floatArrayOf(50f, 60f, 70f, 80f, 90f)

    @Test
    fun allColumnsAreShownWhenTheyFit() {
        assertTrue(TableColumns.fit(widths, 350f))
        assertTrue(TableColumns.fit(widths, 1000f))
        assertTrue(!TableColumns.fit(widths, 349f))
        assertEquals(5, TableColumns.endFrom(widths, 0, 350f))
    }

    @Test
    fun asManyColumnsAsFitAreShownAndAtLeastOne() {
        assertEquals(3, TableColumns.endFrom(widths, 0, 180f), "50 + 60 + 70")
        assertEquals(2, TableColumns.endFrom(widths, 0, 179f))
        assertEquals(1, TableColumns.endFrom(widths, 0, 10f), "one column even when it does not fit")
        assertEquals(5, TableColumns.endFrom(widths, 3, 170f), "80 + 90")
        assertEquals(4, TableColumns.endFrom(widths, 3, 169f))
        assertEquals(5, TableColumns.endFrom(widths, 4, 10f))
        assertEquals(5, TableColumns.endFrom(widths, 5, 100f), "past the last column")
    }

    @Test
    fun thePageBeforeEndsWhereThisOneStarts() {
        assertEquals(0, TableColumns.previousFirst(widths, 0, 180f))
        assertEquals(0, TableColumns.previousFirst(widths, 3, 180f), "50 + 60 + 70")
        assertEquals(1, TableColumns.previousFirst(widths, 3, 179f), "60 + 70")
        assertEquals(2, TableColumns.previousFirst(widths, 3, 10f), "one column even when it does not fit")
        assertEquals(3, TableColumns.previousFirst(widths, 5, 170f), "80 + 90")
    }

    @Test
    fun pagingOnAndBackComesToTheSamePages() {
        val available = 180f
        val starts = ArrayList<Int>()
        var first = 0
        while (first < widths.size) {
            starts += first
            first = TableColumns.endFrom(widths, first, available)
        }
        assertEquals(listOf(0, 3), starts)
        assertEquals(0, TableColumns.previousFirst(widths, 3, available))
    }
}
