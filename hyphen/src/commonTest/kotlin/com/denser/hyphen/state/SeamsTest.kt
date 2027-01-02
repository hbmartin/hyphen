package com.denser.hyphen.state

import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.model.SpanOrigin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Where a text can be divided into two parts that read the same apart as together. */
class SeamsTest {

    private fun seam(text: String, at: Int) = Seams.isSeamInText(text, at)

    /** The seams of the text an editor shows for [source], with that editor's styles. */
    private fun seamsOf(source: String): List<Int> {
        val state = HyphenTextState(source)
        return Seams.between(state.text, state.spans.sortedBy { it.start }, 0, state.text.length).toList()
    }

    // ---- isSeamInText ---------------------------------------------------------------

    @Test
    fun aSeamComesAfterAnEmptyLineAndBeforeText() {
        //          01 2 34
        val text = "a\n\nb"
        assertTrue(seam(text, 3))
        assertFalse(seam(text, 2))
        assertFalse(seam(text, 1))
        assertFalse(seam(text, 0))
        assertFalse(seam(text, 4))
    }

    @Test
    fun oneLineEndIsNotEnough() {
        assertFalse(seam("a\nb", 2))
        assertFalse(seam("a \nb", 3))
        assertFalse(seam("\nb", 1))
    }

    @Test
    fun theTextAfterASeamStartsAtTheLeftEdge() {
        assertFalse(seam("a\n\n b", 3))
        assertFalse(seam("a\n\n\tb", 3))
        assertFalse(seam("a\n\n\nb", 3))
        assertTrue(seam("a\n\n\nb", 4))
    }

    @Test
    fun theEndOfTheTextIsNoSeam() {
        assertFalse(seam("a\n\n", 3))
        assertFalse(seam("\n\n", 2))
        assertTrue(seam("\n\nb", 2))
    }

    @Test
    fun twoPartsOfAListAreNotDivided() {
        assertFalse(seam("- a\n\n- b", 5))
        assertFalse(seam("1. a\n\n2. b", 6))
        assertFalse(seam("* a\n\n+ b", 5))
        assertFalse(seam("- a\n\n3) b", 5))
        // Text indented under an item belongs to the item.
        assertFalse(seam("- a\n  more\n\n- b", 12))
        // The last line above can be a line of the item's paragraph that is not indented.
        assertFalse(seam("- a\nmore\n\n- b", 10))
    }

    @Test
    fun aListAfterAParagraphAndAParagraphAfterAListAreDivided() {
        assertTrue(seam("para\n\n- b", 6))
        assertTrue(seam("- a\n\npara", 5))
        assertTrue(seam("1. a\n\npara", 6))
    }

    @Test
    fun onlyTheBlockRightAboveCounts() {
        // A list, a paragraph, a list: the paragraph stands between the two lists.
        assertTrue(seam("- a\n\npara\n\n- b", 11))
        // More than one empty line between two items still leaves them one list.
        assertFalse(seam("- a\n\n\n- b", 6))
    }

    @Test
    fun whatOnlyLooksLikeAMarkerIsNoItem() {
        assertTrue(seam("-a\n\n-b", 4))
        assertTrue(seam("1.a\n\n2.b", 5))
        assertTrue(seam("- a\n\n-b", 5))
        assertTrue(seam("- a\n\n12 b", 5))
        assertTrue(seam("- a\n\n1", 5))
    }

    @Test
    fun aMarkerTheCallerSaysIsTextIsNoItem() {
        val text = "- a\n\n- b"
        assertFalse(Seams.isSeamInText(text, 5))
        assertTrue(Seams.isSeamInText(text, 5) { lineStart -> lineStart != 5 })
        assertTrue(Seams.isSeamInText(text, 5) { lineStart -> lineStart != 0 })
        assertFalse(Seams.isSeamInText(text, 5) { true })
    }

    @Test
    fun twoQuotesAroundAnEmptyLineAreNotDivided() {
        assertFalse(seam("> a\n\n> b", 5))
        assertFalse(seam("> a\n> c\n\n> b", 9))
        assertTrue(seam("> a\n\nb", 5))
        assertTrue(seam("a\n\n> b", 3))
        // A quote that goes on without its marker on the last line.
        assertFalse(seam("> a\nlazy\n\n> b", 10))
    }

    // ---- startsListItem -------------------------------------------------------------

    @Test
    fun aListItemStartsWithAMarkerAndASpaceOrTheLineEnd() {
        for (line in listOf("- a", "+ a", "* a", "-", "-\n", "-\ta", "1. a", "12) a", "1.", "7)\n")) {
            assertTrue(Seams.startsListItem(line, 0), line)
        }
        for (line in listOf("-a", "--", "1 a", "1.a", "a. b", ". a", ") a", "1", "", "12")) {
            assertFalse(Seams.startsListItem(line, 0), line)
        }
        assertTrue(Seams.startsListItem("x\n- a", 2))
        assertFalse(Seams.startsListItem("x\n- a", 6))
    }

    // ---- isMarkerBy -----------------------------------------------------------------

    @Test
    fun aLineUnderAListStyleHasAMarker() {
        val spans = listOf(MarkupStyleRange(MarkupStyle.BulletList, 0, 3), MarkupStyleRange(MarkupStyle.Bold, 0, 3))
        assertTrue(Seams.isMarkerBy(spans, 0))
        assertTrue(Seams.isMarkerBy(listOf(MarkupStyleRange(MarkupStyle.OrderedList, 0, 4)), 0))
        assertTrue(Seams.isMarkerBy(listOf(MarkupStyleRange(MarkupStyle.CheckboxChecked, 0, 4)), 0))
        assertTrue(Seams.isMarkerBy(listOf(MarkupStyleRange(MarkupStyle.CheckboxUnchecked, 0, 4)), 0))
    }

    @Test
    fun aLineThatStartsWithStyledTextHasNoMarker() {
        assertFalse(Seams.isMarkerBy(listOf(MarkupStyleRange(MarkupStyle.H1, 0, 3)), 0))
        assertFalse(Seams.isMarkerBy(listOf(MarkupStyleRange(MarkupStyle.Bold, 0, 1)), 0))
        assertFalse(Seams.isMarkerBy(listOf(MarkupStyleRange(MarkupStyle.Escaped, 0, 1)), 0))
        // Styled text further along the line, or on another line, says nothing.
        assertTrue(Seams.isMarkerBy(listOf(MarkupStyleRange(MarkupStyle.Bold, 2, 3)), 0))
        assertTrue(Seams.isMarkerBy(listOf(MarkupStyleRange(MarkupStyle.Bold, 0, 3)), 5))
        assertTrue(Seams.isMarkerBy(listOf(MarkupStyleRange(MarkupStyle.Bold, 0, 5)), 5))
        assertTrue(Seams.isMarkerBy(emptyList(), 0))
    }

    @Test
    fun aRawBlockOrAQuoteAtTheStartOfTheLineSaysNothing() {
        assertTrue(Seams.isMarkerBy(listOf(MarkupStyleRange(MarkupStyle.Passthrough("- a"), 0, 3)), 0))
        assertTrue(Seams.isMarkerBy(listOf(MarkupStyleRange(MarkupStyle.Blockquote, 0, 3)), 0))
    }

    // ---- closesOnTheNextLine --------------------------------------------------------

    @Test
    fun onlyAStyleFromTheFileThatEndsWithALineEndClosesOnTheNextLine() {
        val origin = SpanOrigin("`", "`")
        val text = "ab\ncd"
        assertTrue(Seams.closesOnTheNextLine(MarkupStyleRange(MarkupStyle.InlineCode, 0, 3, origin), text))
        assertFalse(Seams.closesOnTheNextLine(MarkupStyleRange(MarkupStyle.InlineCode, 0, 3), text))
        assertFalse(Seams.closesOnTheNextLine(MarkupStyleRange(MarkupStyle.InlineCode, 0, 2, origin), text))
        assertFalse(Seams.closesOnTheNextLine(MarkupStyleRange(MarkupStyle.InlineCode, 0, 4, origin), text))
        assertFalse(Seams.closesOnTheNextLine(MarkupStyleRange(MarkupStyle.InlineCode, 3, 3, origin), text))
        assertFalse(Seams.closesOnTheNextLine(MarkupStyleRange(MarkupStyle.InlineCode, 0, 9, origin), text))
    }

    // ---- between --------------------------------------------------------------------

    @Test
    fun theSeamsOfANoteAreTheStartsOfItsBlocks() {
        // Shown: "One\n\npara\n\n- a\n- b\n\nlast\n"
        assertEquals(listOf(5, 11, 20), seamsOf("# One\n\npara\n\n- a\n- b\n\nlast\n"))
        assertEquals(emptyList(), seamsOf("one line"))
        assertEquals(emptyList(), seamsOf("a\nb\nc\n"))
        assertEquals(emptyList(), seamsOf(""))
    }

    @Test
    fun severalEmptyLinesMakeOneSeamAfterTheLast() {
        assertEquals(listOf(5), seamsOf("a\n\n\n\nb\n"))
    }

    @Test
    fun noSeamInsideACodeBlockATableOrAListWithEmptyLines() {
        assertEquals(listOf(3, 17), seamsOf("a\n\n```\nx\n\ny\n```\n\nb\n"))
        assertEquals(listOf(3), seamsOf("a\n\n- x\n\n- y\n\n  more\n"))
        assertEquals(listOf(3), seamsOf("a\n\n> x\n\n> y\n"))
    }

    @Test
    fun nothingIsDividedAfterACodeBlockThatWasNeverClosed() {
        assertEquals(listOf(3), seamsOf("a\n\n```\nx\n\ny\n"))
    }

    @Test
    fun aHeadingThatShowsAMarkerIsNoListItem() {
        // Shown: "- a\n\n* b\n": the star is the heading's text.
        val state = HyphenTextState("- a\n\n# * b\n")
        assertEquals("- a\n\n* b\n", state.text)
        assertEquals(listOf(5), Seams.between(state.text, state.spans.sortedBy { it.start }, 0, state.text.length).toList())
        // The same text with no styles reads as one list.
        assertEquals(emptyList(), Seams.between(state.text, emptyList(), 0, state.text.length).toList())
    }

    @Test
    fun aStyleThatRunsAcrossAnEmptyLineHoldsItsTextTogether() {
        val text = "a\n\nb\n\nc"
        val across = listOf(MarkupStyleRange(MarkupStyle.Bold, 0, 4))
        assertEquals(listOf(6), Seams.between(text, across, 0, text.length).toList())
        val upTo = listOf(MarkupStyleRange(MarkupStyle.Bold, 0, 3))
        assertEquals(listOf(3, 6), Seams.between(text, upTo, 0, text.length).toList())
        assertEquals(listOf(3, 6), Seams.between(text, emptyList(), 0, text.length).toList())
    }

    @Test
    fun aCodeSpanFromTheFileThatEndsWithTheLineEndKeepsTheNextLine() {
        // The closing backtick stands on the line below, which is then not empty.
        val text = "ab\n\ncd\n\nef"
        val code = listOf(MarkupStyleRange(MarkupStyle.InlineCode, 0, 3, SpanOrigin("`", "`")))
        assertEquals(listOf(8), Seams.between(text, code, 0, text.length).toList())
        val made = listOf(MarkupStyleRange(MarkupStyle.InlineCode, 0, 3))
        assertEquals(listOf(4, 8), Seams.between(text, made, 0, text.length).toList())
    }

    @Test
    fun onlySeamsStrictlyInsideTheStretchAreGiven() {
        val text = "a\n\nb\n\nc\n\nd"
        assertEquals(listOf(3, 6, 9), Seams.between(text, emptyList(), 0, text.length).toList())
        assertEquals(listOf(6), Seams.between(text, emptyList(), 3, 9).toList())
        assertEquals(listOf(6, 9), Seams.between(text, emptyList(), 4, text.length).toList())
        assertEquals(emptyList(), Seams.between(text, emptyList(), 3, 6).toList())
    }

    @Test
    fun manySeamsAreAllGiven() {
        val text = (1..40).joinToString("\n\n") { "p$it" }
        val seams = Seams.between(text, emptyList(), 0, text.length).toList()
        assertEquals(39, seams.size)
        assertTrue(seams.all { text[it] == 'p' && text[it - 1] == '\n' && text[it - 2] == '\n' })
        assertEquals(seams.sorted(), seams)
    }
}
