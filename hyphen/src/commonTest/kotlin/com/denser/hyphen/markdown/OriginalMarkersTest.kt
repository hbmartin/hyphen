package com.denser.hyphen.markdown

import kotlin.test.assertTrue
import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.model.SpanOrigin
import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.state.SaveCheck
import com.denser.hyphen.state.SpanManager
import com.denser.hyphen.testing.Edit
import com.denser.hyphen.testing.EditorDriver
import com.denser.hyphen.testing.EditorRules
import com.denser.hyphen.testing.StyleName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * A style keeps the markers it was written with in the file (review faults 4 and 5), so
 * saving does not turn `__bold__` into `**bold**` or drop a link's title.
 */
class OriginalMarkersTest {

    private fun saved(source: String): String = HyphenTextState(source).toMarkdown()

    private fun originOf(source: String, style: MarkupStyle): SpanOrigin? =
        HyphenTextState(source).spans.single { it.style == style }.origin

    private fun assertSavedAsWritten(vararg sources: String) {
        for (source in sources) assertEquals(source, saved(source))
    }

    // ---- what is recorded ----------------------------------------------------------

    @Test
    fun theEditorsOwnMarkersNeedNoRecord() {
        assertNull(originOf("**bold**", MarkupStyle.Bold))
        assertNull(originOf("*italic*", MarkupStyle.Italic))
        assertNull(originOf("~~gone~~", MarkupStyle.Strikethrough))
        assertNull(originOf("`code`", MarkupStyle.InlineCode))
        assertNull(originOf("# Title", MarkupStyle.H1))
        assertNull(originOf("[text](/url)", MarkupStyle.Link("/url")))
        assertNull(originOf("``a`b``", MarkupStyle.InlineCode), "the fence the editor would choose")
    }

    @Test
    fun otherMarkersAreRecorded() {
        assertEquals(SpanOrigin("__", "__"), originOf("__bold__", MarkupStyle.Bold))
        assertEquals(SpanOrigin("_", "_"), originOf("_italic_", MarkupStyle.Italic))
        assertEquals(SpanOrigin("``", "``"), originOf("``code``", MarkupStyle.InlineCode))
        assertEquals(SpanOrigin("` ", " `"), originOf("` code `", MarkupStyle.InlineCode))
        assertEquals(SpanOrigin("#\t", ""), originOf("#\tTitle", MarkupStyle.H1))
        assertEquals(SpanOrigin("## ", " ##"), originOf("## Title ##", MarkupStyle.H2))
        assertEquals(
            SpanOrigin("[", "](/url \"title\")"),
            originOf("[text](/url \"title\")", MarkupStyle.Link("/url")),
        )
        assertEquals(SpanOrigin("[", "](</my url>)"), originOf("[text](</my url>)", MarkupStyle.Link("/my url")))
        assertEquals(
            SpanOrigin("<", ">"),
            originOf("<https://example.com>", MarkupStyle.Link("https://example.com")),
        )
    }

    // ---- saved as written ----------------------------------------------------------

    @Test
    fun emphasisKeepsItsMarkers() = assertSavedAsWritten(
        "__a__ and _b_\n",
        "_foo __bar__ baz_\n",
        "foo-_(bar)_\n",
        "*a* and _b_ and **c** and __d__\n",
    )

    @Test
    fun headingsKeepTheirSpacingAndClosingHashes() = assertSavedAsWritten(
        "#\tFoo\n",
        "#                  foo                     \n",
        " ### foo\n  ## foo\n   # foo\n",
        "## foo ##\n  ###   bar    ###\n",
        "# foo ##################################\n##### foo ##\n",
        "### foo ###     \n",
    )

    @Test
    fun aHeadingsMarkerIsItsHashesAndOneSpace() {
        fun heading(source: String) = HyphenTextState(source).let { state ->
            val span = state.spans.single { it.style == MarkupStyle.H2 }
            Triple(state.text, "${span.start}..${span.end}", span.origin)
        }
        assertEquals(Triple("a", "0..1", null), heading("## a"))
        assertEquals(Triple("  a", "0..3", null), heading("##   a"), "spaces after the first are text")
        assertEquals(Triple("a  ", "0..3", null), heading("## a  "))
        assertEquals(Triple("\ta", "0..2", null), heading("## \ta"))
        assertEquals(Triple(" a", "0..2", SpanOrigin("##\t", "")), heading("##\t a"))
        assertEquals(Triple("a", "0..1", SpanOrigin("## ", " ##")), heading("## a ##"))
        assertEquals(Triple("a  ", "0..3", SpanOrigin("## ", " ##")), heading("## a   ##"), "one space belongs to the closing hashes")
        assertEquals(Triple("a", "0..1", SpanOrigin("## ", " ##  ")), heading("## a ##  "))
        assertEquals(Triple(" a ", "0..3", SpanOrigin("## ", " #")), heading("##  a  #"))
        assertEquals(Triple("-  a", "2..4", null), heading("- ##  a"), "in a list item, after the item's marker")
    }

    @Test
    fun aSpaceTypedAtTheStartOfAHeadingIsThereWhenTheFileIsOpenedAgain() {
        val driver = EditorDriver("## a\n")
        driver.apply(Edit.Insert(0, " "))
        assertEquals(" a\n", driver.state.text)
        assertEquals("##  a\n", driver.state.toMarkdown())
        assertEquals(" a\n", HyphenTextState(driver.state.toMarkdown()).text)
        assertEquals(SaveCheck.Matches, driver.state.checkSave())
    }

    @Test
    fun enterBeforeASpaceInAHeadingKeepsTheSpace() {
        val driver = EditorDriver("## a b\n")
        driver.apply(Edit.Enter(1))
        assertEquals("a\n b\n", driver.state.text)
        assertEquals("## a\n##  b\n", driver.state.toMarkdown())
        assertEquals(SaveCheck.Matches, driver.state.checkSave())
    }

    @Test
    fun aHeadingMadeOfAnIndentedLineKeepsItsSpaces() {
        val driver = EditorDriver("    code\n\npara\n")
        driver.apply(Edit.ToggleStyle(0, 8, StyleName.H2))
        assertEquals("    code\n\npara\n", driver.state.text)
        assertEquals("##     code\n\npara\n", driver.state.toMarkdown())
        assertEquals(SaveCheck.Matches, driver.state.checkSave())
    }

    @Test
    fun aSpaceTypedBeforeClosingHashesKeepsTheHashes() {
        val driver = EditorDriver("## a ##\n")
        driver.apply(Edit.Insert(1, " "))
        assertEquals("a \n", driver.state.text)
        assertEquals("## a  ##\n", driver.state.toMarkdown())
        assertEquals(SaveCheck.Matches, driver.state.checkSave())
        assertNull(EditorRules.checkScript("## a ##\n", listOf(Edit.Insert(1, " "), Edit.Undo, Edit.Redo)))
    }

    @Test
    fun codeSpansKeepTheirBackticksAndPadding() = assertSavedAsWritten(
        "``code``\n",
        "`` foo ` bar ``\n",
        "` `` `\n",
        "`  ``  `\n",
        "``\nfoo\n``\n",
        "`foo``bar``\n",
    )

    @Test
    fun linksKeepTheirTitleAndBrackets() = assertSavedAsWritten(
        "[a](https://example.com \"Title\")\n",
        "[link](/url 'title')\n[link](/url (title))\n",
        "[a](</my uri>)\n",
        "[link](<>)\n",
        "[link](\\(foo\\))\n",
        "[link](   /uri\n  \"title\"  )\n",
        "<https://example.com>\n",
        "<MAILTO:FOO@BAR.BAZ>\n",
    )

    // ---- nesting -------------------------------------------------------------------

    @Test
    fun stylesOverTheSameTextAreSavedInTheOrderTheyWereWritten() = assertSavedAsWritten(
        "_**foo**_\n",
        "**_foo_**\n",
        "~~**foo**~~\n",
        "**~~foo~~**\n",
        "~~**_`this`_**~~\n",
    )

    @Test
    fun aStyleThatEndsWhereItsParentEndsClosesFirst() = assertSavedAsWritten(
        "[link *foo **bar** `#`*](/uri)\n",
        "*[link](/uri) foo*\n",
        "**foo [*bar*](/url)**\n",
        "*foo **bar***\n",
        "***foo** bar*\n",
    )

    @Test
    fun aStyleWrittenInsideItselfIsKept() {
        assertSavedAsWritten(
            "*(*foo*)*\n",
            "_foo _bar_ baz_\n",
            "**foo **bar****\n",
            "*foo **bar *baz* bim** bop*\n",
            "******foo******\n",
            "__foo, __bar__, baz__\n",
        )
        val spans = HyphenTextState("*(*foo*)*").spans
        assertEquals(
            listOf(
                MarkupStyleRange(MarkupStyle.Italic, 0, 5),
                MarkupStyleRange(MarkupStyle.Italic, 1, 4, SpanOrigin("*", "*")),
            ),
            spans,
        )
    }

    // ---- after an edit -------------------------------------------------------------

    @Test
    fun typingInsideAStyleKeepsItsMarkers() {
        val driver = EditorDriver("a __bold__ b\n")
        driver.apply(Edit.Insert(4, "X"))
        assertEquals("a __boXld__ b\n", driver.state.toMarkdown())
    }

    @Test
    fun typingElsewhereInTheParagraphKeepsEveryMarker() {
        val driver = EditorDriver("## Title ##\n\n_a_ [b](/c \"t\") ``d`` <https://e.org>\n")
        driver.apply(Edit.Insert(driver.state.text.length - 1, " more"))
        assertEquals("## Title ##\n\n_a_ [b](/c \"t\") ``d`` <https://e.org> more\n", driver.state.toMarkdown())
    }

    @Test
    fun typedMarkersAreKeptToo() {
        val driver = EditorDriver("")
        for (char in "__bold__ ") driver.apply(Edit.Insert(driver.state.text.length, char.toString()))
        assertEquals("__bold__ ", driver.state.toMarkdown())
    }

    @Test
    fun aCodeSpanGetsNewBackticksWhenItsOwnNoLongerFit() {
        val state = HyphenTextState("``code``")
        val span = state.spans.single()
        assertEquals("``co`de``", MarkdownSerializer.serialize("co`de", listOf(span.copy(end = 5))))
        assertEquals("```co``de```", MarkdownSerializer.serialize("co``de", listOf(span.copy(end = 6))))
        // Padding is added or kept only where reading strips it again.
        assertEquals("`` `code ``", MarkdownSerializer.serialize("`code", listOf(span.copy(end = 5))))
        val padded = HyphenTextState("` code `").spans.single()
        assertEquals("`  `", MarkdownSerializer.serialize("  ", listOf(padded.copy(end = 2))))
    }

    @Test
    fun anAddressInBracketsBecomesAnOrdinaryLinkWhenItsTextChanges() {
        val span = HyphenTextState("<mailto:a@b.c>").spans.single()
        assertEquals("<mailto:a@b.c>", MarkdownSerializer.serialize("mailto:a@b.c", listOf(span)))
        assertEquals(
            "[mail a@b.c](mailto:a@b.c)",
            MarkdownSerializer.serialize("mail a@b.c", listOf(span.copy(end = 10))),
        )
    }

    @Test
    fun typingNextToAnAddressInBracketsKeepsTheBrackets() {
        val driver = EditorDriver("see <https://e.org>\n")
        driver.apply(Edit.Insert(driver.state.text.length - 1, "x"))
        assertEquals("see <https://e.org>x\n", driver.state.toMarkdown())
        driver.apply(Edit.Insert(4, "y"))
        assertEquals("see y<https://e.org>x\n", driver.state.toMarkdown())
    }

    @Test
    fun typingInsideAnAddressInBracketsMakesItABareAddress() {
        val driver = EditorDriver("see <https://e.org>\n")
        driver.apply(Edit.Insert(driver.state.text.length - 2, "x"))
        assertEquals("see https://e.orxg\n", driver.state.toMarkdown())
        assertEquals(MarkupStyle.Link("https://e.orxg"), driver.state.spans.single().style)
    }

    // ── markers around a line end ──────────────────────────────────────────────

    @Test
    fun markersTheFileHadAroundALineEndAreWrittenThereAgain() {
        for (source in listOf("``\nfoo\n``\n", "a ``\nfoo\n`` b\n", "[ab\n](u \"t\")\npara\n", "``\nfoo \n``\n")) {
            val state = HyphenTextState(source)
            assertEquals(source, state.toMarkdownRewritingEveryBlock(), source)
            assertTrue(state.spans.single().origin!!.aroundLineEnds, source)
        }
        assertEquals(false, HyphenTextState("[ab](u \"t\")\n").spans.single().origin!!.aroundLineEnds)
    }

    @Test
    fun aLineEndAnEditPutsAtTheEndOfALinkIsNotInsideItsMarkers() {
        // The link keeps its title, so it keeps the record of its markers. Written exactly
        // around its text, the closing characters landed on the empty line below and the
        // two paragraphs were one in the file.
        val driver = EditorDriver("* [ab cd](u \"t\") x\n\npara\n\n* z\n")
        driver.apply(Edit.Replace(4, 10, "\n"))
        assertEquals("* ab\n\npara\n\n* z\n", driver.state.text)
        assertEquals("* [ab](u \"t\")\n\npara\n\n* z\n", driver.state.toMarkdown())
        assertEquals(SaveCheck.Matches, driver.state.checkSave())
    }

    @Test
    fun aLineEndAnEditPutsAtTheEndOfCodeIsNotInsideItsMarkers() {
        val driver = EditorDriver("* ``ab cd`` x\n\npara\n")
        driver.apply(Edit.Replace(4, 10, "\n"))
        assertEquals("* ``ab``\n\npara\n", driver.state.toMarkdown())
        assertEquals(SaveCheck.Matches, driver.state.checkSave())
    }

    @Test
    fun deletingTheLastLineOfALinksTextLeavesTheEmptyLineEmpty() {
        val driver = EditorDriver("[ab\ncd](u \"t\")\npara\n")
        driver.apply(Edit.Delete(3, 5))
        assertEquals("ab\n\npara\n", driver.state.text)
        assertEquals("[ab](u \"t\")\n\npara\n", driver.state.toMarkdown())
    }

    @Test
    fun editingInsideMarkersAroundALineEndKeepsThemThere() {
        val driver = EditorDriver("``\nfoo\n``\nbar\n")
        driver.apply(Edit.Insert(2, "x"))
        assertEquals("``\nfxoo\n``\nbar\n", driver.state.toMarkdown())
    }

    @Test
    fun theRecordOfALineEndIsDroppedWithTheLineEnd() {
        val text = "ab"
        val span = MarkupStyleRange(MarkupStyle.InlineCode, 0, 2, SpanOrigin("`", "`", aroundLineEnds = true))
        assertNull(MarkdownSerializer.withEffectiveOrigin(span, text).origin, "the editor's own markers need no record")
        val titled = MarkupStyleRange(MarkupStyle.Link("u"), 0, 2, SpanOrigin("[", "](u \"t\")", aroundLineEnds = true))
        assertEquals(SpanOrigin("[", "](u \"t\")"), MarkdownSerializer.withEffectiveOrigin(titled, text).origin)
        val kept = MarkupStyleRange(MarkupStyle.InlineCode, 0, 3, SpanOrigin("`", "`", aroundLineEnds = true))
        assertEquals(kept, MarkdownSerializer.withEffectiveOrigin(kept, "ab\n"))
    }


    @Test
    fun aLinkWhoseTextLooksLikeAnAddressKeepsItsOwnAddress() {
        // Typing elsewhere re-reads the paragraph, and the re-read sees an address in the
        // link's text. The link's real address is not in the text and must not be replaced.
        val driver = EditorDriver("[https://a.example](https://b.example) tail\n")
        driver.apply(Edit.Insert(driver.state.text.length - 1, "s"))
        assertEquals("[https://a.example](https://b.example) tails\n", driver.state.toMarkdown())
        driver.apply(Edit.Insert(0, "x "))
        assertEquals("x [https://a.example](https://b.example) tails\n", driver.state.toMarkdown())
    }

    @Test
    fun anAddressInALinksTextIsNotASecondLink() {
        val spans = HyphenTextState("[see https://a.example](https://b.example)").spans
        assertEquals(listOf(MarkupStyle.Link("https://b.example")), spans.map { it.style })
        // Outside a link it is one.
        val bare = HyphenTextState("see https://a.example").spans
        assertEquals(listOf(MarkupStyle.Link("https://a.example")), bare.map { it.style })
    }

    @Test
    fun savingPartOfAStyleKeepsItsMarkers() {
        val state = HyphenTextState("a __bold__ b")
        assertEquals("__ol__", state.toMarkdown(3, 5))
    }

    // ---- merging spans -------------------------------------------------------------

    @Test
    fun aSpanJoinedWithNothingIsKeptAsItIs() {
        val bold = MarkupStyleRange(MarkupStyle.Bold, 0, 4, SpanOrigin("__", "__"))
        val italic = MarkupStyleRange(MarkupStyle.Italic, 6, 8, SpanOrigin("_", "_"))
        val result = SpanManager.consolidateSpans(listOf(bold, italic))
        assertSame(bold, result[0])
        assertSame(italic, result[1])
    }

    @Test
    fun joinedSpansStandWhereTheFirstStoodAndLoseTheirMarkers() {
        val link = MarkupStyleRange(MarkupStyle.Link("/u"), 0, 2)
        val first = MarkupStyleRange(MarkupStyle.Bold, 0, 4, SpanOrigin("__", "__"))
        val italic = MarkupStyleRange(MarkupStyle.Italic, 0, 9)
        val second = MarkupStyleRange(MarkupStyle.Bold, 4, 9)
        assertEquals(
            listOf(link, MarkupStyleRange(MarkupStyle.Bold, 0, 9), italic),
            SpanManager.consolidateSpans(listOf(link, first, italic, second)),
        )
    }

    @Test
    fun aSpanThatSwallowsAnUnmarkedOneKeepsItsMarkers() {
        val outer = MarkupStyleRange(MarkupStyle.Bold, 0, 9, SpanOrigin("__", "__"))
        val inner = MarkupStyleRange(MarkupStyle.Bold, 2, 5)
        assertEquals(listOf(outer), SpanManager.consolidateSpans(listOf(inner, outer)))
    }

    @Test
    fun aMarkedSpanInsideItsOwnStyleIsKeptApart() {
        val outer = MarkupStyleRange(MarkupStyle.Italic, 0, 9)
        val inner = MarkupStyleRange(MarkupStyle.Italic, 2, 5, SpanOrigin("_", "_"))
        val same = MarkupStyleRange(MarkupStyle.Italic, 0, 9, SpanOrigin("*", "*"))
        assertEquals(listOf(outer, inner, same), SpanManager.consolidateSpans(listOf(outer, inner, same)))
        // Once it reaches outside the span around it, it is an ordinary overlap again.
        val overlapping = MarkupStyleRange(MarkupStyle.Italic, 5, 12, SpanOrigin("_", "_"))
        assertEquals(
            listOf(MarkupStyleRange(MarkupStyle.Italic, 0, 12)),
            SpanManager.consolidateSpans(listOf(outer, overlapping)),
        )
    }

    @Test
    fun repeatedLinksAreDroppedWhateverTheirMarkers() {
        val link = MarkupStyleRange(MarkupStyle.Link("/u"), 0, 2, SpanOrigin("[", "](/u \"t\")"))
        assertEquals(listOf(link), SpanManager.consolidateSpans(listOf(link, link.copy(origin = null))))
    }

    @Test
    fun emptySpansAreDroppedAndBlockStylesKeepTheirPlace() {
        val list = MarkupStyleRange(MarkupStyle.BulletList, 0, 5)
        val empty = MarkupStyleRange(MarkupStyle.Bold, 3, 3)
        val bold = MarkupStyleRange(MarkupStyle.Bold, 2, 4)
        assertEquals(listOf(bold, list), SpanManager.consolidateSpans(listOf(bold, empty, list)))
    }
}
