package com.denser.hyphen.markdown

import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.model.SpanOrigin
import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.state.SaveCheck
import com.denser.hyphen.testing.Edit
import com.denser.hyphen.testing.EditorDriver
import com.denser.hyphen.testing.StyleName
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Where a style's markers are written. Markdown has rules the editor's styles do not:
 * `**bold **` is not bold, and no inline style runs across a paragraph break, a list item
 * or a heading. Saving places the markers where they work.
 */
class MarkerPlacementTest {

    private fun span(style: MarkupStyle, start: Int, end: Int, origin: SpanOrigin? = null) =
        MarkupStyleRange(style, start, end, origin)

    private fun save(text: String, vararg spans: MarkupStyleRange) = MarkdownSerializer.serialize(text, spans.toList())

    private fun saveEveryLine(text: String, vararg spans: MarkupStyleRange) =
        MarkdownSerializer.serialize(
            text, spans.toList(), MarkdownSerializer.Markers.Checked, MarkdownSerializer.Placement.EveryLine,
        )

    private fun saveAsStyled(text: String, vararg spans: MarkupStyleRange) =
        MarkdownSerializer.serialize(
            text, spans.toList(), MarkdownSerializer.Markers.Checked, MarkdownSerializer.Placement.AsStyled,
        )

    // ---- spaces at the ends --------------------------------------------------------

    @Test
    fun spacesAtTheEndsStayOutsideTheMarkers() {
        assertEquals("*it* ", save("it ", span(MarkupStyle.Italic, 0, 3)))
        assertEquals(" **it**", save(" it", span(MarkupStyle.Bold, 0, 3)))
        assertEquals("a  ~~b~~\t c", save("a  b\t c", span(MarkupStyle.Strikethrough, 1, 6)))
        assertEquals("==a b==", save("a b", span(MarkupStyle.Highlight, 0, 3)))
        assertEquals("a\u00A0**b**", save("a\u00A0b", span(MarkupStyle.Bold, 1, 3)))
    }

    @Test
    fun aStyleOverNothingButSpaceHasNoMarkers() {
        assertEquals("a   b", save("a   b", span(MarkupStyle.Bold, 1, 4)))
        assertEquals("a\n\nb", save("a\n\nb", span(MarkupStyle.Italic, 1, 3)))
    }

    @Test
    fun underlineCodeAndLinksKeepTheirSpaces() {
        assertEquals("<u>it </u>", save("it ", span(MarkupStyle.Underline, 0, 3)))
        assertEquals("`it `", save("it ", span(MarkupStyle.InlineCode, 0, 3)))
        assertEquals("[it ](u)", save("it ", span(MarkupStyle.Link("u"), 0, 3)))
    }

    @Test
    fun theFilesOwnMarkersMoveWithTheText() {
        assertEquals("__it__ ", save("it ", span(MarkupStyle.Bold, 0, 3, SpanOrigin("__", "__"))))
    }

    // ---- line ends -----------------------------------------------------------------

    @Test
    fun aStyleRunsOnAcrossALineEndInsideAParagraph() {
        assertEquals("**one\ntwo**", save("one\ntwo", span(MarkupStyle.Bold, 0, 7)))
        assertEquals("a *one\ntwo* b", save("a one\ntwo b", span(MarkupStyle.Italic, 2, 9)))
    }

    @Test
    fun aStyleIsClosedAndOpenedAgainAroundAnEmptyLine() {
        assertEquals("**one**\n\n**two**", save("one\n\ntwo", span(MarkupStyle.Bold, 0, 8)))
        assertEquals("a *b*\n \n*c* d", save("a b\n \nc d", span(MarkupStyle.Italic, 2, 7)))
        assertEquals("<u>one</u>\n\n<u>two</u>", save("one\n\ntwo", span(MarkupStyle.Underline, 0, 8)))
        assertEquals("`one`\n\n`two`", save("one\n\ntwo", span(MarkupStyle.InlineCode, 0, 8)))
        assertEquals("[one](u)\n\n[two](u)", save("one\n\ntwo", span(MarkupStyle.Link("u"), 0, 8)))
    }

    @Test
    fun aStyleOverListItemsIsWrittenInEachItemAfterItsMarker() {
        val text = "- one\n- two"
        assertEquals(
            "- **one**\n- **two**",
            save(text, span(MarkupStyle.BulletList, 0, 5), span(MarkupStyle.BulletList, 6, 11), span(MarkupStyle.Bold, 0, 11)),
        )
        val numbered = "1. one\n2. two"
        assertEquals(
            "1. *one*\n2. *two*",
            save(numbered, span(MarkupStyle.OrderedList, 0, 6), span(MarkupStyle.OrderedList, 7, 13), span(MarkupStyle.Italic, 0, 13)),
        )
        val boxes = "- [ ] one\n- [x] two"
        assertEquals(
            "- [ ] ~~one~~\n- [x] ~~two~~",
            save(
                boxes,
                span(MarkupStyle.CheckboxUnchecked, 0, 9), span(MarkupStyle.CheckboxChecked, 10, 19),
                span(MarkupStyle.Strikethrough, 0, 19),
            ),
        )
    }

    @Test
    fun aStyleOverQuoteLinesStartsAfterTheQuoteMarker() {
        val text = "> one\n> two"
        assertEquals(
            "> **one**\n> **two**",
            save(text, span(MarkupStyle.Blockquote, 0, 11), span(MarkupStyle.Bold, 0, 11)),
        )
    }

    @Test
    fun aLineThatOnlyLooksLikeAListItemKeepsItsMarkersWhereTheStyleStarts() {
        // No list style on the line: the text is the editor's, markers go where the style is.
        assertEquals("[- a](u)", save("- a", span(MarkupStyle.Link("u"), 0, 3)))
    }

    @Test
    fun aStyleIsClosedBeforeAHeadingAndOpenedAgainInIt() {
        val text = "one\nHead\ntwo"
        assertEquals(
            "**one**\n# **Head**\n**two**",
            save(text, span(MarkupStyle.Bold, 0, 12), span(MarkupStyle.H1, 4, 8)),
        )
    }

    @Test
    fun aHeadingsMarkerComesBeforeAnyOtherAtTheStartOfItsLine() {
        assertEquals("## **Head**", save("Head", span(MarkupStyle.Bold, 0, 4), span(MarkupStyle.H2, 0, 4)))
        assertEquals("## **Head**", save("Head", span(MarkupStyle.H2, 0, 4), span(MarkupStyle.Bold, 0, 4)))
        assertEquals(
            "## **Head** ##",
            save("Head", span(MarkupStyle.Bold, 0, 4), span(MarkupStyle.H2, 0, 4, SpanOrigin("## ", " ##"))),
        )
    }

    @Test
    fun everyLineEndCanBeMadeToCloseAStyle() {
        assertEquals("**one**\n**two**", saveEveryLine("one\ntwo", span(MarkupStyle.Bold, 0, 7)))
        assertEquals("**one\ntwo**", save("one\ntwo", span(MarkupStyle.Bold, 0, 7)))
    }

    @Test
    fun markersCanBeWrittenExactlyWhereAStyleIs() {
        assertEquals("*it *", saveAsStyled("it ", span(MarkupStyle.Italic, 0, 3)))
        assertEquals("**one\n\ntwo**", saveAsStyled("one\n\ntwo", span(MarkupStyle.Bold, 0, 8)))
        // A code span the file wrote with line ends inside it is kept whole that way.
        assertEquals(
            "`\nfoo\n`",
            saveAsStyled("\nfoo\n", span(MarkupStyle.InlineCode, 0, 5, SpanOrigin("`", "`", aroundLineEnds = true))),
        )
    }

    @Test
    fun markersKeptFromAFileAreNotWrittenAroundALineEndTheFileDidNotHaveThere() {
        // The link keeps its title from the file. Its text got the line end from an edit.
        val titled = SpanOrigin("[", "](u \"t\")")
        assertEquals("[ex](u \"t\")\n\nab", saveAsStyled("ex\n\nab", span(MarkupStyle.Link("u"), 0, 3, titled)))
        assertEquals("``ex``\n\nab", saveAsStyled("ex\n\nab", span(MarkupStyle.InlineCode, 0, 3, SpanOrigin("``", "``"))))
        assertEquals(
            "[ex\n](u \"t\")\nab",
            saveAsStyled("ex\n\nab", span(MarkupStyle.Link("u"), 0, 3, titled.copy(aroundLineEnds = true))),
            "the file had it so",
        )
    }

    @Test
    fun aStyleMadeInTheEditorIsNeverWrittenAroundALineEnd() {
        // The closing marker on the empty line below would make one paragraph of two.
        assertEquals("<u>ex</u>\n\nab", saveAsStyled("ex\n\nab", span(MarkupStyle.Underline, 0, 3)))
        assertEquals("`ex`\n\nab", saveAsStyled("ex\n\nab", span(MarkupStyle.InlineCode, 0, 3)))
        assertEquals("ab\n\n<u>ex</u>", saveAsStyled("ab\n\nex", span(MarkupStyle.Underline, 3, 6)))
        assertEquals("<u>ex</u>\n\nab", save("ex\n\nab", span(MarkupStyle.Underline, 0, 3)))
        assertEquals("**ex**\n\nab", save("ex\n\nab", span(MarkupStyle.Bold, 0, 3)))
    }

    @Test
    fun stylesStillNestWhenTheyAreCut() {
        val text = "one\n\ntwo"
        assertEquals(
            "***one***\n\n***two***",
            save(text, span(MarkupStyle.Bold, 0, 8), span(MarkupStyle.Italic, 0, 8)),
        )
    }

    // ---- comparing -----------------------------------------------------------------

    @Test
    fun stylesAreComparedTheWayTheyAreSaved() {
        val text = "- one \n- two"
        val spans = listOf(
            span(MarkupStyle.BulletList, 0, 6), span(MarkupStyle.BulletList, 7, 12), span(MarkupStyle.Bold, 0, 12),
        )
        assertEquals(
            listOf(
                span(MarkupStyle.BulletList, 0, 6), span(MarkupStyle.BulletList, 7, 12),
                span(MarkupStyle.Bold, 2, 5), span(MarkupStyle.Bold, 9, 12),
            ),
            MarkdownSerializer.asSaved(spans, text),
        )
        // Nothing to cut: the list itself comes back.
        val plain = listOf(span(MarkupStyle.Bold, 1, 3))
        assertEquals(plain, MarkdownSerializer.asSaved(plain, "abcd"))
    }

    @Test
    fun whereALinesTextStarts() {
        assertEquals(2, MarkdownSerializer.contentStartOfLine("- a", 0))
        assertEquals(2, MarkdownSerializer.contentStartOfLine("* a", 0))
        assertEquals(2, MarkdownSerializer.contentStartOfLine("+ a", 0))
        assertEquals(4, MarkdownSerializer.contentStartOfLine("12. a", 0))
        assertEquals(3, MarkdownSerializer.contentStartOfLine("1) a", 0))
        assertEquals(6, MarkdownSerializer.contentStartOfLine("- [ ] a", 0))
        assertEquals(6, MarkdownSerializer.contentStartOfLine("- [X] a", 0))
        assertEquals(2, MarkdownSerializer.contentStartOfLine("> a", 0))
        assertEquals(6, MarkdownSerializer.contentStartOfLine("> > - a", 0))
        assertEquals(4, MarkdownSerializer.contentStartOfLine("  - a", 0))
        assertEquals(0, MarkdownSerializer.contentStartOfLine("a - b", 0))
        assertEquals(0, MarkdownSerializer.contentStartOfLine("-a", 0))
        assertEquals(0, MarkdownSerializer.contentStartOfLine("1.a", 0))
        assertEquals(2, MarkdownSerializer.contentStartOfLine("- [y] a", 0))
        assertEquals(6, MarkdownSerializer.contentStartOfLine("x\n  - a\ny", 2))
    }

    // ---- in the editor -------------------------------------------------------------

    @Test
    fun typingASpaceAtTheEndOfAStyleSavesItOutside() {
        val driver = EditorDriver("*it*\n")
        driver.apply(Edit.Insert(2, " "))
        assertEquals("*it* \n", driver.state.toMarkdown())
    }

    @Test
    fun boldOverTwoParagraphsReadsBackAsBoldInBoth() {
        val driver = EditorDriver("one\n\ntwo\n")
        driver.apply(Edit.ToggleStyle(0, 8, StyleName.Bold))
        assertEquals("**one**\n\n**two**\n", driver.state.toMarkdown())
        val reopened = HyphenTextState(driver.state.toMarkdown())
        assertEquals(
            listOf(span(MarkupStyle.Bold, 0, 3), span(MarkupStyle.Bold, 5, 8)),
            reopened.spans.toList(),
        )
    }

    @Test
    fun boldOverAListReadsBackAsBoldInEveryItem() {
        val driver = EditorDriver("- one\n- two\n")
        driver.apply(Edit.ToggleStyle(0, 11, StyleName.Bold))
        assertEquals("- **one**\n- **two**\n", driver.state.toMarkdown())
    }

    // ---- code and the styles around it ----------------------------------------------

    private fun code(start: Int, end: Int) = MarkupStyleRange(MarkupStyle.InlineCode, start, end)
    private fun boldOver(start: Int, end: Int) = MarkupStyleRange(MarkupStyle.Bold, start, end)

    @Test
    fun codeIsCutWhereAnotherStyleStartsAndEndsInsideIt() {
        val text = "code with bold inside"
        val spans = listOf(code(0, 21), boldOver(10, 14))
        assertEquals("`code with `**`bold`**` inside`", MarkdownSerializer.serialize(text, spans))
    }

    @Test
    fun codeGoesInsideAStyleOverTheSameText() {
        // Whichever comes first in the list: stars inside backticks would be two stars.
        assertEquals("**`x`**", MarkdownSerializer.serialize("x", listOf(code(0, 1), boldOver(0, 1))))
        assertEquals("**`x`**", MarkdownSerializer.serialize("x", listOf(boldOver(0, 1), code(0, 1))))
    }

    @Test
    fun aStyleThatCrossesOneEndOfCodeCutsItOnce() {
        assertEquals("**ab`cd`**`ef`", MarkdownSerializer.serialize("abcdef", listOf(boldOver(0, 4), code(2, 6))))
        assertEquals("`ab`**`cd`ef**", MarkdownSerializer.serialize("abcdef", listOf(code(0, 4), boldOver(2, 6))))
    }

    @Test
    fun aStyleAroundAllOfTheCodeDoesNotCutIt() {
        assertEquals("**a `b` c**", MarkdownSerializer.serialize("a b c", listOf(boldOver(0, 5), code(2, 3))))
        assertEquals("**`abc`**", MarkdownSerializer.serialize("abc", listOf(boldOver(0, 3), code(0, 3))))
    }

    @Test
    fun aFileWithStyledCodeInsideCodeIsRewrittenAsItWas() {
        val source = "please add  `add_gtest(`**`your_unittest`**` `**`your_unittest_unittest.cc`**` )`\n"
        val state = HyphenTextState(source)
        assertEquals("please add  add_gtest(your_unittest your_unittest_unittest.cc )\n", state.text)
        assertEquals(source, state.toMarkdownRewritingEveryBlock())
    }

    @Test
    fun boldAppliedToPartOfACodeSpanIsSavedAndReadBack() {
        val driver = EditorDriver("`code with bold inside`\n")
        driver.apply(Edit.ToggleStyle(10, 14, StyleName.Bold))
        val saved = driver.state.toMarkdown()
        assertEquals(SaveCheck.Matches, driver.state.checkSave())
        val reopened = HyphenTextState(saved)
        assertEquals(driver.state.text, reopened.text)
    }
}
