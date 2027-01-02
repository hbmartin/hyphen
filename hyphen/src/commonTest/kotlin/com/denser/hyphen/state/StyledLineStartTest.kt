package com.denser.hyphen.state

import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.testing.Edit
import com.denser.hyphen.testing.EditorDriver
import com.denser.hyphen.testing.StyleName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The editor shows text without its markers, and reads a line again after each edit. Text
 * that stands at the start of a heading or of bold text can look like a marker of its own:
 * the heading `## 1. Introduction` shows `1. Introduction`. It is text, and stays text.
 */
class StyledLineStartTest {

    private fun edited(source: String, vararg edits: Edit): HyphenTextState {
        val driver = EditorDriver(source)
        edits.forEach(driver::apply)
        return driver.state
    }

    private fun blockStyles(state: HyphenTextState): List<MarkupStyle> =
        state.spans.map { it.style }.filter { BlockStyleManager.isBlockStyle(it) }

    private fun assertSavesAsShown(state: HyphenTextState) {
        assertEquals(SaveCheck.Matches, state.checkSave(), "saved: ${state.toMarkdown()}")
    }

    // ---- typing in a line that starts with styled text ------------------------------------

    @Test
    fun typingInANumberedHeadingKeepsItAHeading() {
        val state = edited("## 1. Introduction\n", Edit.Insert(15, "s"))
        assertEquals("1. Introductions\n", state.text)
        assertEquals("## 1. Introductions\n", state.toMarkdown())
        assertEquals(emptyList(), blockStyles(state))
        assertSavesAsShown(state)
    }

    @Test
    fun aNumberedHeadingInANoteStaysOneWhileTheNoteIsEdited() {
        val source = "intro\n\n## 2. Methods\n\ntext\n"
        val state = edited(source, Edit.Insert(10, "x"), Edit.Insert(0, "y"), Edit.Enter(25))
        assertEquals(emptyList(), blockStyles(state))
        assertTrue(state.toMarkdown().contains("## 2. xMethods"), state.toMarkdown())
        assertSavesAsShown(state)
    }

    @Test
    fun aHeadingThatShowsADashAQuoteMarkOrARuleStaysAHeading() {
        for (source in listOf("# - dash\n", "# > quote\n", "# ---\n", "### * star\n", "# 1) one\n")) {
            val state = edited(source, Edit.Insert(HyphenTextState(source).text.length - 1, "s"))
            assertEquals(emptyList(), blockStyles(state), source)
            assertTrue(state.spans.none { it.style is MarkupStyle.Passthrough }, source)
            assertSavesAsShown(state)
        }
    }

    @Test
    fun boldTextThatStartsLikeAListStaysAParagraph() {
        val state = edited("**1. Introduction**\n", Edit.Insert(15, "s"))
        assertEquals("**1. Introductions**\n", state.toMarkdown())
        assertEquals(emptyList(), blockStyles(state))
    }

    @Test
    fun italicTextThatStartsLikeAnItemOnTheSecondLineOfAParagraph() {
        val state = edited("para one\n*- not* a list\n", Edit.Insert(3, "x"), Edit.Insert(14, "y"))
        assertEquals("parxa one\n*- noyt* a list\n", state.toMarkdown())
        assertEquals(emptyList(), blockStyles(state))
    }

    @Test
    fun underlinedTextThatStartsLikeAnItemStaysTextAfterEnter() {
        val state = edited(" <u>* </u>", Edit.Enter(0))
        assertEquals("\n <u>* </u>", state.toMarkdown())
        assertEquals(emptyList(), blockStyles(state))
    }

    @Test
    fun aListItemThatStartsWithBoldIsStillAListItem() {
        val state = edited("1. **Bold start** item\n2. two\n", Edit.Insert(8, "x"))
        assertEquals("1. **Bold xstart** item\n2. two\n", state.toMarkdown())
        assertEquals(listOf<MarkupStyle>(MarkupStyle.OrderedList, MarkupStyle.OrderedList), blockStyles(state))
    }

    @Test
    fun aListItemWhoseBoldTextStartsLikeAnItemIsOneItem() {
        val state = edited("- **- x**\n", Edit.Insert(3, "y"))
        assertEquals("- **-y x**\n", state.toMarkdown())
        assertEquals(1, blockStyles(state).size)
        assertSavesAsShown(state)
    }

    @Test
    fun aMarkerTypedInFrontOfBoldTextIsAMarker() {
        // The caret is before the bold text, so the dash and the space are not bold.
        val state = edited("**Bold**\n", Edit.Insert(0, "-"), Edit.Insert(1, " "))
        assertEquals("- **Bold**\n", state.toMarkdown())
        assertEquals(listOf<MarkupStyle>(MarkupStyle.BulletList), blockStyles(state))
    }

    @Test
    fun aHeadingMarkerTypedInFrontOfBoldTextMakesAHeading() {
        val state = edited("**Bold**\n", Edit.Insert(0, "#"), Edit.Insert(1, " "))
        assertEquals("# **Bold**\n", state.toMarkdown())
        assertEquals("Bold\n", state.text)
    }

    // ---- list and quote toggles on such lines --------------------------------------------

    @Test
    fun aListToggledOnANumberedHeadingKeepsTheNumber() {
        val bullet = edited("## 1. Introduction\n", Edit.ToggleStyle(3, 3, StyleName.BulletList))
        assertEquals("- 1. Introduction\n", bullet.text)
        assertEquals("- ## 1. Introduction\n", bullet.toMarkdown())
        assertSavesAsShown(bullet)

        val ordered = edited("## 1. Introduction\n", Edit.ToggleStyle(3, 3, StyleName.OrderedList))
        assertEquals("1. 1. Introduction\n", ordered.text)
        assertEquals("1. ## 1. Introduction\n", ordered.toMarkdown())
        assertEquals(1, blockStyles(ordered).size)
        assertSavesAsShown(ordered)
    }

    @Test
    fun aListToggledOnAnEscapedDashKeepsTheDash() {
        val state = edited("\\- not a list\n", Edit.ToggleStyle(3, 3, StyleName.BulletList))
        assertEquals("- \\- not a list\n", state.toMarkdown())
        val off = edited(
            "\\- not a list\n",
            Edit.ToggleStyle(3, 3, StyleName.OrderedList),
            Edit.ToggleStyle(3, 3, StyleName.OrderedList),
        )
        assertEquals("\\- not a list\n", off.toMarkdown())
    }

    @Test
    fun aCheckboxToggledOnBoldTextThatStartsWithADashKeepsTheDash() {
        val state = edited("**- x**\n", Edit.ToggleStyle(1, 1, StyleName.Checkbox))
        assertEquals("- [ ] **- x**\n", state.toMarkdown())
        assertEquals(1, blockStyles(state).size)
        assertSavesAsShown(state)
    }

    @Test
    fun aListItemStyledFromItsMarkerOnIsStillToggledOff() {
        val state = edited(
            "- item\n",
            Edit.ToggleStyle(0, 6, StyleName.Bold),
            Edit.ToggleStyle(3, 3, StyleName.BulletList),
        )
        assertEquals("**item**\n", state.toMarkdown())
    }

    // ---- headings on list and quote lines -------------------------------------------------

    @Test
    fun typingInAHeadingInsideAListItemKeepsTheItem() {
        val state = edited("- ## item\n", Edit.Insert(6, "x"))
        assertEquals("- ## itemx\n", state.toMarkdown())
        val numbered = edited("1. # x\n", Edit.Insert(4, "y"))
        assertEquals("1. # xy\n", numbered.toMarkdown())
    }

    @Test
    fun aHeadingPutOnAListItemGoesAfterItsMarker() {
        assertEquals("- ## item", edited("- item", Edit.ToggleStyle(2, 4, StyleName.H2)).toMarkdown())
        assertEquals("- [ ] ### box", edited("- [ ] box", Edit.ToggleStyle(7, 7, StyleName.H3)).toMarkdown())
        assertEquals("  - # deep\n", edited("  - deep\n", Edit.ToggleStyle(5, 5, StyleName.H1)).toMarkdown())
    }

    @Test
    fun aHeadingOverSeveralLinesIsPutOnEachInItsPlace() {
        val state = edited("a\n- b\n> c\nd", Edit.ToggleStyle(0, 11, StyleName.H2))
        assertEquals("## a\n- ## b\n> ## c\n## d", state.toMarkdown())
        assertSavesAsShown(state)
    }

    @Test
    fun aHeadingOnAQuoteLineGoesAfterTheQuoteMarker() {
        val driver = EditorDriver("> quote")
        driver.state.textFieldState.edit { selection = androidx.compose.ui.text.TextRange(3) }
        driver.state.updateSelection(androidx.compose.ui.text.TextRange(3))
        assertTrue(driver.state.toggleStyle(MarkupStyle.H2))
        assertEquals("> ## quote", driver.state.toMarkdown())
        assertEquals("> quote", driver.state.text)
        assertSavesAsShown(driver.state)
        assertTrue(driver.state.toggleStyle(MarkupStyle.H2))
        assertEquals("> quote", driver.state.toMarkdown())
        assertTrue(driver.state.spans.none { it.style == MarkupStyle.H2 })
    }

    @Test
    fun anEmptyListItemGetsNoHeading() {
        val state = edited("\n- ", Edit.ToggleStyle(0, 3, StyleName.H1))
        assertEquals("\n- ", state.toMarkdown())
    }

    // ---- Tab -----------------------------------------------------------------------------

    @Test
    fun tabOnAListItemKeepsTheItemFromItsLineStart() {
        val state = edited("- a\n- b\n", Edit.Tab(5))
        assertEquals("- a\n  - b\n", state.toMarkdown())
        val fresh = HyphenTextState("- a\n  - b\n")
        assertEquals(fresh.spans.map { it.start to it.end }, state.spans.map { it.start to it.end })
        val back = edited("- a\n- b\n", Edit.Tab(5), Edit.Tab(6, shift = true))
        assertEquals("- a\n- b\n", back.toMarkdown())
        assertEquals(HyphenTextState("- a\n- b\n").spans.map { it.start to it.end }, back.spans.map { it.start to it.end })
    }

    @Test
    fun tabReadsTheLinesAgain() {
        // Four spaces in, "2. two" is text of the first item and no item of its own.
        val state = edited("1. one\n2. two\n", Edit.Tab(8), Edit.Tab(8))
        assertEquals("1. one\n    2. two\n", state.toMarkdown())
        assertSavesAsShown(state)
        // A quote marker that is moved in is not read as a quote.
        assertSavesAsShown(edited("> q\n", Edit.Tab(0)))
    }

    @Test
    fun tabLeavesAHeadingLineWhereItIs() {
        val state = edited("# head\n", Edit.Tab(0))
        assertEquals("head\n", state.text)
        assertEquals("# head\n", state.toMarkdown())
    }

    // ---- styles Markdown cannot write ------------------------------------------------------

    @Test
    fun aStyleMarkdownCannotWriteIsNotPutOn() {
        for ((source, start, end, style) in listOf(
            Case(".c", 0, 1, MarkupStyle.Strikethrough),
            Case("s//", 1, 3, MarkupStyle.Italic),
            Case("*t", 0, 1, MarkupStyle.Highlight),
            Case("(note)s and more", 0, 6, MarkupStyle.Bold),
        )) {
            val state = HyphenTextState(source)
            state.textFieldState.edit { selection = androidx.compose.ui.text.TextRange(start, end) }
            state.updateSelection(androidx.compose.ui.text.TextRange(start, end))
            assertFalse(state.toggleStyle(style), "$style on $source")
            assertEquals(source, state.toMarkdown())
            assertTrue(state.spans.none { it.style == style }, source)
            assertFalse(state.canUndo, "a change that was not made leaves nothing to undo")
        }
    }

    @Test
    fun theSameStyleOnTheWholeWordIsPutOn() {
        val state = HyphenTextState("(note)s and more")
        state.textFieldState.edit { selection = androidx.compose.ui.text.TextRange(0, 7) }
        state.updateSelection(androidx.compose.ui.text.TextRange(0, 7))
        assertTrue(state.toggleStyle(MarkupStyle.Bold))
        assertEquals("**(note)s** and more", state.toMarkdown())
        assertTrue(state.canUndo)
    }

    @Test
    fun takingAStyleOffPartOfAWordIsNotDoneWhenTheRestCouldNotBeWritten() {
        // Bold "a." followed by a plain "b" has no Markdown: "**a.**b" is not bold.
        val state = HyphenTextState("**a.b** c")
        state.textFieldState.edit { selection = androidx.compose.ui.text.TextRange(2, 3) }
        state.updateSelection(androidx.compose.ui.text.TextRange(2, 3))
        assertFalse(state.toggleStyle(MarkupStyle.Bold))
        assertEquals("**a.b** c", state.toMarkdown())
    }

    @Test
    fun ordinaryStyleChangesAreMade() {
        val state = edited(
            "word here",
            Edit.ToggleStyle(0, 4, StyleName.Bold),
            Edit.ToggleStyle(0, 4, StyleName.Italic),
            Edit.ToggleStyle(0, 4, StyleName.Bold),
        )
        assertEquals("*word* here", state.toMarkdown())
        val list = edited("x\n\n- item one\n- item two", Edit.ToggleStyle(5, 20, StyleName.Bold))
        assertEquals("x\n\n- **item one**\n- **item** two", list.toMarkdown())
    }

    @Test
    fun aPendingStyleIsAlwaysSet() {
        val state = HyphenTextState(".c")
        state.textFieldState.edit { selection = androidx.compose.ui.text.TextRange(1) }
        state.updateSelection(androidx.compose.ui.text.TextRange(1))
        assertTrue(state.toggleStyle(MarkupStyle.Bold))
    }

    private data class Case(val source: String, val start: Int, val end: Int, val style: MarkupStyle)
}
