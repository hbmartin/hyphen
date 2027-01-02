package com.denser.hyphen.state

import androidx.compose.ui.text.TextRange
import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.testing.Edit
import com.denser.hyphen.testing.EditScript
import com.denser.hyphen.testing.EditorDriver
import com.denser.hyphen.testing.EditorRules
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A quote holds lines of its own. What follows its `>` is a line as it would be without
 * the quote: a paragraph, a list item, a task item, a heading. Those are drawn as what
 * they are, and every key and toggle treats them as it does outside a quote, after the
 * quote's markers.
 */
class QuotedBlocksTest {

    private fun styles(source: String): List<String> =
        HyphenTextState(source).spans
            .filter { BlockStyleManager.isBlockStyle(it.style) || it.style in com.denser.hyphen.model.StyleSets.allHeadings }
            .sortedWith(compareBy({ it.start }, { it.end }))
            .map { "${it.style::class.simpleName}@${it.start}..${it.end}" }

    /** Opens [source], runs [script], checks every rule on the way, and returns what would be saved. */
    private fun saved(source: String, vararg script: String): String {
        val edits = script.map(EditScript::decode)
        assertNull(EditorRules.checkScript(source, edits), "$source ${script.toList()}")
        val state = HyphenTextState(source)
        val driver = EditorDriver(state)
        edits.forEach(driver::apply)
        return state.toMarkdown()
    }

    // ---- the markers of a quote ------------------------------------------------------------

    @Test
    fun theMarkersOfAQuoteAreItsGreaterThanSignsAndOneSpaceEach() {
        fun lead(line: String) = BlockStyleManager.quoteLeadLength(line, 0, line.length)
        assertEquals(2, lead("> text"))
        assertEquals(1, lead(">"))
        assertEquals(2, lead("> "))
        assertEquals(2, lead(">   indented"), "more spaces are the indent of what follows")
        assertEquals(4, lead("> > deep"))
        assertEquals(3, lead("> >deep"))
        assertEquals(5, lead("> >> x"))
        assertEquals(0, lead(">text"), "drawn as it is written, so it has no markers to step over")
        assertEquals(0, lead(">> x"))
        assertEquals(0, lead("text > more"))
        assertEquals(0, lead(" > indented quote"))
        assertEquals(0, lead(""))
        assertEquals(2, BlockStyleManager.quoteLeadLength("a\n> b\n", 2, 5))
        assertEquals(0, BlockStyleManager.quoteLeadLength("a\n> b\n", 2, 2))
    }

    // ---- reading ---------------------------------------------------------------------------

    @Test
    fun aListInAQuoteIsAList() {
        assertEquals(
            listOf("Blockquote@0..5", "BulletList@2..5", "Blockquote@6..13", "BulletList@8..13", "Blockquote@14..20", "OrderedList@16..20"),
            styles("> - a\n>   - b\n> 1. c\n"),
        )
        assertEquals(
            listOf("Blockquote@0..9", "CheckboxUnchecked@2..9", "Blockquote@10..20", "CheckboxChecked@12..20"),
            styles("> - [ ] a\n> 1. [x] b\n"),
        )
    }

    @Test
    fun aHeadingInAQuoteIsAHeading() {
        val state = HyphenTextState("> ## Title\n> text\n")
        assertEquals("> Title\n> text\n", state.text)
        assertEquals(listOf("Blockquote@0..7", "H2@2..7", "Blockquote@8..14"), styles("> ## Title\n> text\n"))
        assertEquals("> ## Title\n> text\n", state.toMarkdownRewritingEveryBlock())

        val closed = HyphenTextState("> # *a* b #\n")
        assertEquals("> a b\n", closed.text)
        assertEquals("> # *a* b #\n", closed.toMarkdownRewritingEveryBlock())
    }

    @Test
    fun aHeadingInAListItemInAQuoteIsAHeading() {
        val state = HyphenTextState("> - ### Title\n")
        assertEquals("> - Title\n", state.text)
        assertEquals(listOf("Blockquote@0..9", "BulletList@2..9", "H3@4..9"), styles("> - ### Title\n"))
        assertEquals("> - ### Title\n", state.toMarkdownRewritingEveryBlock())
    }

    @Test
    fun whatTheEditorDoesNotDrawAsAQuoteIsLeftAsItIsWritten() {
        for (source in listOf(">- item\n", ">## title\n", "- a\n  > - b\n  > ## c\n")) {
            val state = HyphenTextState(source)
            assertEquals(source, state.text, source)
            assertTrue(state.spans.none { it.style in com.denser.hyphen.model.StyleSets.allHeadings }, source)
            assertEquals(source, state.toMarkdownRewritingEveryBlock(), source)
        }
    }

    @Test
    fun spacesBeforeTheHashesOfAQuotedHeadingAreKeptForTheFile() {
        val state = HyphenTextState(">   ## spaced\n")
        assertEquals("> spaced\n", state.text)
        assertEquals(">   ## spaced\n", state.toMarkdownRewritingEveryBlock())
        assertNull(EditorRules.checkScript(">   ## spaced\n", listOf(Edit.Insert(4, "x"), Edit.Enter(5))))
    }

    @Test
    fun aQuoteInAQuoteHoldsBlocksToo() {
        val source = "> > - deep\n> > ## title\n"
        val state = HyphenTextState(source)
        assertEquals("> > - deep\n> > title\n", state.text)
        assertTrue(state.spans.any { it == MarkupStyleRange(MarkupStyle.BulletList, 4, 10) })
        assertTrue(state.spans.any { it.style == MarkupStyle.H2 && it.start == 15 && it.end == 20 })
        assertEquals(source, state.toMarkdownRewritingEveryBlock())
    }

    @Test
    fun everyFileShapeIsSavedAsItWasInBothModes() {
        val sources = listOf(
            "> - a\n> - b\n",
            "> 1. a\n> 2. b\n",
            "> 1) [ ] a\n> 2) [x] b\n",
            "> ## Title ##\n>\n> - **bold** item\n>   - nested `code`\n",
            "> + plus\n> * star\n",
            "> > - deep\n> > 1. one\n",
            "> #### Four\n> text\n> ###### Six\n",
            "> - [ ] ## task with a heading\n",
        )
        for (source in sources) {
            val state = HyphenTextState(source)
            assertEquals(source, state.toMarkdown(), source)
            assertEquals(source, state.toMarkdownRewritingEveryBlock(), source)
            assertEquals(SaveCheck.Matches, state.checkSave(), source)
        }
    }

    // ---- marker-like text that is no marker ---------------------------------------------------

    @Test
    fun whatLooksLikeAMarkerAtTheStartOfStyledTextInAQuoteIsText() {
        // In the file a style's own marker stands before the number, the star or the
        // hashes, so they start nothing, and typing in the line must not make them.
        val cases = listOf(
            "> **1. bold**\n" to "> 1. bold\n",
            "> ~1. struck~\n" to "> 1. struck\n",
            "> [* link](u)\n" to "> * link\n",
            "> ==- marked==\n" to "> - marked\n",
            "> *# not a heading*\n" to "> # not a heading\n",
            "> - **1. in an item**\n" to "> - 1. in an item\n",
        )
        for ((source, shown) in cases) {
            val state = HyphenTextState(source)
            assertEquals(shown, state.text, source)
            val before = styles(source)
            val driver = EditorDriver(state)
            driver.apply(Edit.Insert(shown.length - 2, "x"))
            assertEquals(before.size, driver.state.spans.count {
                BlockStyleManager.isBlockStyle(it.style) || it.style in com.denser.hyphen.model.StyleSets.allHeadings
            }, "no list item or heading appears: $source")
            assertNull(EditorRules.checkScript(source, listOf(Edit.Insert(shown.length - 2, "x"), Edit.Backspace(shown.length - 1))), source)
        }
    }

    @Test
    fun aStyleOnQuotedTextThatStartsLikeAMarkerIsWrittenAroundIt() {
        // No list item here, so the bold is not moved behind the number.
        val state = HyphenTextState("> **1. bold**\n")
        assertEquals("> **1. bold**\n", state.toMarkdownRewritingEveryBlock())
        // A list item: the bold goes after the item's marker, as outside a quote.
        assertEquals("> 1. **bold**\n", HyphenTextState("> 1. **bold**\n").toMarkdownRewritingEveryBlock())
    }

    @Test
    fun aLinkThatStartsWithAStarKeepsItWhenALineIsSplitInAQuote() {
        assertNull(
            EditorRules.checkScript(
                "> a\n> [* b](/p) c\n\n> d\n>\n> - e\n",
                listOf(Edit.Delete(11, 22), Edit.Enter(8)),
            ),
        )
    }

    // ---- Enter -------------------------------------------------------------------------------

    @Test
    fun enterInAQuotedListMakesTheNextItemInTheQuote() {
        assertEquals("> - a\n> - \n", saved("> - a\n", "enter 5"))
        assertEquals("> 1. a\n> 2. \n", saved("> 1. a\n", "enter 6"))
        assertEquals("> 7) a\n> 8) \n", saved("> 7) a\n", "enter 6"))
        assertEquals("> - [x] a\n> - [ ] \n", saved("> - [x] a\n", "enter 9"))
        assertEquals("> * a\n>   * b\n>   * \n", saved("> * a\n>   * b\n", "enter 13"))
        assertEquals("> > - a\n> > - \n", saved("> > - a\n", "enter 7"))
    }

    @Test
    fun enterOnAnEmptyItemInAQuoteEndsTheListAndKeepsTheQuote() {
        assertEquals("> - a\n> \n", saved("> - a\n> - \n", "enter 10"))
        assertEquals("> 1. a\n> \n", saved("> 1. a\n> 2. \n", "enter 12"))
        assertEquals("> - [ ] a\n> \n", saved("> - [ ] a\n> - [ ] \n", "enter 18"))
        // The next Enter, on the empty quote line, ends the quote.
        assertEquals("> - a\n\n", saved("> - a\n> - \n", "enter 10", "enter 8"))
    }

    @Test
    fun enterInAQuoteKeepsEveryLevelOfIt() {
        assertEquals("> > a\n> > \n", saved("> > a\n", "enter 5"))
        assertEquals("> a\n> \n", saved("> a\n", "enter 3"))
        assertEquals("\n", saved("> \n", "enter 2"))
    }

    @Test
    fun enterAmongTheMarkersIsAnOrdinaryLineBreak() {
        val driver = EditorDriver("> - item\n")
        driver.apply(Edit.Enter(1))
        assertEquals(">\n - item\n", driver.state.text)
        assertNull(EditorRules.checkScript("> - item\n", listOf(Edit.Enter(1))))
        assertNull(EditorRules.checkScript("> - item\n", listOf(Edit.Enter(3))))
    }

    @Test
    fun enterInAQuotedHeadingSplitsIt() {
        assertEquals("> ## he\n> ## ad\n", saved("> ## head\n", "enter 4"))
    }

    // ---- toggles -----------------------------------------------------------------------------

    @Test
    fun aListStyleOnAQuoteLineGoesInsideTheQuote() {
        assertEquals("> - text\n", saved("> text\n", "style 3 3 BulletList"))
        assertEquals("> text\n", saved("> text\n", "style 3 3 BulletList", "style 3 3 BulletList"))
        assertEquals("> 1. text\n", saved("> text\n", "style 3 3 OrderedList"))
        assertEquals("> - [ ] text\n", saved("> text\n", "style 3 3 Checkbox"))
        assertEquals("> 1. text\n", saved("> - [ ] text\n", "style 3 3 OrderedList"))
        assertEquals("> text\n", saved("> - [x] text\n", "style 3 3 Checkbox"))
        assertEquals("> * [ ] text\n", saved("> * text\n", "style 3 3 Checkbox"))
        assertEquals("> 1. text\n", saved("> 1. [ ] text\n", "style 3 3 Checkbox"))
    }

    @Test
    fun aQuoteGoesAroundWhatTheLineAlreadyIs() {
        assertEquals("> - item\n", saved("- item\n", "style 3 3 Blockquote"))
        assertEquals("- item\n", saved("- item\n", "style 3 3 Blockquote", "style 3 3 Blockquote"))
        assertEquals("> ## head\n", saved("## head\n", "style 2 2 Blockquote"))
        assertEquals("## head\n", saved("> ## head\n", "style 3 3 Blockquote"))
        assertEquals("> - a\n>   - b\n", saved("- a\n  - b\n", "style 0 9 Blockquote"))
        assertEquals("> text\n", saved("> > text\n", "style 5 5 Blockquote"), "one level is taken off")
        assertEquals("\n", saved(">\n", "style 0 0 Blockquote"))
    }

    @Test
    fun aQuoteOverLinesThatPartlyAreQuotesQuotesTheOthers() {
        assertEquals("> a\n> b\n", saved("a\n> b\n", "style 0 5 Blockquote"))
    }

    @Test
    fun numbersInAQuotedListCountOn() {
        assertEquals("> 1. a\n> 2. b\n> 3. c\n", saved("> a\n> b\n> c\n", "style 2 10 OrderedList"))
        assertEquals("> 1) a\n> 2) b\n> 3) c\n", saved("> 1) a\n> b\n> 3) c\n", "style 9 9 OrderedList"))
        // The list outside the quote and the one inside it are two lists.
        assertEquals("1. x\n> 1. a\n", saved("1. x\n> a\n", "style 8 8 OrderedList"))
        assertEquals("> 1. a\n>\n> 1. b\n", saved("> 1. a\n>\n> b\n", "style 12 12 OrderedList"))
        assertEquals("> > 1. a\n> 1. b\n", saved("> > 1. a\n> b\n", "style 12 12 OrderedList"))
    }

    @Test
    fun aHeadingCanBePutOnAQuotedLineAndOnAQuotedItem() {
        assertEquals("> ## text\n", saved("> text\n", "style 3 3 H2"))
        assertEquals("> text\n", saved("> text\n", "style 3 3 H2", "style 3 3 H2"))
        assertEquals("> ### text\n", saved("> ## text\n", "style 3 3 H3"))
        assertEquals("> - ### item\n", saved("> - item\n", "style 5 5 H3"))
        assertEquals("> - [ ] # item\n", saved("> - [ ] item\n", "style 9 9 H1"))
    }

    @Test
    fun theToolbarSeesAListInAQuote() {
        val text = "> - a\n> 1. b\n> - [x] c\n> d\n"
        fun has(offset: Int, style: MarkupStyle) = BlockStyleManager.hasBlockStyle(text, TextRange(offset), style)
        assertTrue(has(4, MarkupStyle.BulletList))
        assertTrue(has(4, MarkupStyle.Blockquote))
        assertTrue(has(10, MarkupStyle.OrderedList))
        assertFalse(has(10, MarkupStyle.BulletList))
        assertTrue(has(20, MarkupStyle.CheckboxChecked))
        assertFalse(has(20, MarkupStyle.BulletList), "a task item is not also a bullet")
        assertFalse(has(26, MarkupStyle.BulletList))
        assertTrue(has(26, MarkupStyle.Blockquote))
    }

    // ---- checkbox, Tab, Backspace -----------------------------------------------------------

    @Test
    fun aCheckboxInAQuoteIsTicked() {
        assertEquals("> - [x] a\n> - [ ] b\n", saved("> - [ ] a\n> - [ ] b\n", "checkbox 3"))
        assertEquals("> 1. [ ] a\n", saved("> 1. [X] a\n", "checkbox 5"))
    }

    @Test
    fun tabInAQuoteIndentsAfterTheQuoteMarker() {
        assertEquals(">   - item\n", saved("> - item\n", "tab 4"))
        assertEquals("> - a\n> - b\n", saved("> - a\n>   - b\n", "shifttab 10"))
        assertEquals("> - a\n>   - b\n", saved("> - a\n> - b\n", "tab 9"))
        assertEquals(">   text\n", saved("> text\n", "tab 3"))
        assertEquals("> text\n", saved("> text\n", "shifttab 3"), "nothing to take away")
        assertEquals("> ## head\n", saved("> ## head\n", "tab 3"), "a heading is not indented")
    }

    @Test
    fun backspaceOnTheMarkersTakesThemApart() {
        assertEquals("> - a\n- b\n", saved("> - a\n> - b\n", "backspace 8"))
        assertEquals("- a\n> - b\n", saved("> - a\n> - b\n", "backspace 2"))
        assertEquals(">  a\n", saved("> - a\n", "backspace 3"))
    }

    @Test
    fun aQuotedItemThatStopsBeingOneChangesTheLinesBelowIt() {
        // An empty item cannot start a list right below a paragraph, so once the quoted
        // line is a paragraph the `- ` below it is a line of that paragraph.
        assertEquals("> -x a\n- \n- c\n", saved("> - a\n- \n- c\n", "insert 3 \"x\""))
        assertEquals("> - a\n- \n- c\n", saved("> -x a\n- \n- c\n", "backspace 4"))
    }

    // ---- headings and the lines around them ---------------------------------------------------

    @Test
    fun aStyleDoesNotRunOnFromAQuotedHeading() {
        // The heading ends at the end of its line, so the bold is closed there.
        val state = HyphenTextState("> ## head\n> more\n")
        val driver = EditorDriver(state)
        driver.apply(Edit.ToggleStyle(2, 13, com.denser.hyphen.testing.StyleName.Bold))
        assertEquals("> ## **head**\n> **more**\n", state.toMarkdown())
        assertEquals(SaveCheck.Matches, state.checkSave())
    }

    @Test
    fun anEditElsewhereLeavesAQuotedHeadingAsItWasWritten() {
        assertEquals("ixntro\n\n> ### Heading inside\n>\n> text\n", saved("intro\n\n> ### Heading inside\n>\n> text\n", "insert 1 \"x\""))
    }
}
