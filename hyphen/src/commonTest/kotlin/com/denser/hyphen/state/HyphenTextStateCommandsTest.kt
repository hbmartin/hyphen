package com.denser.hyphen.state

import androidx.compose.ui.text.TextRange
import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The commands a toolbar calls and the questions it asks: insert text, make a link, insert
 * a rule, rename a code block's language, clear styles, and "is this style on here".
 */
class HyphenTextStateCommandsTest {

    private fun HyphenTextState.select(start: Int, end: Int = start) {
        textFieldState.edit { selection = TextRange(start, end) }
        updateSelection(TextRange(start, end))
    }

    private fun HyphenTextState.spansOf(style: MarkupStyle): List<MarkupStyleRange> = spans.filter { it.style == style }

    private val anyLink = MarkupStyle.Link("")

    // ---- insertText -----------------------------------------------------------------

    @Test
    fun insertTextReplacesTheSelectionAndPutsTheCaretAfterIt() {
        val state = HyphenTextState("one two three")
        state.select(4, 7)

        state.insertText("2")

        assertEquals("one 2 three", state.text)
        assertEquals(TextRange(5), state.selection)
        assertEquals("one 2 three", state.toMarkdown())
    }

    @Test
    fun insertTextAtTheCaretKeepsWhatIsAround() {
        val state = HyphenTextState("ab")
        state.select(1)

        state.insertText("xyz")

        assertEquals("axyzb", state.text)
        assertEquals(TextRange(4), state.selection)
    }

    @Test
    fun insertedMarkdownIsReadAsMarkdown() {
        val state = HyphenTextState("a ")
        state.select(2)

        state.insertText("**b**")

        assertEquals("a b", state.text)
        assertEquals(listOf(MarkupStyleRange(MarkupStyle.Bold, 2, 3)), state.spansOf(MarkupStyle.Bold))
    }

    @Test
    fun insertTextCanBeUndoneInOneStep() {
        val state = HyphenTextState("ab")
        state.select(1)
        assertFalse(state.canUndo)

        state.insertText("xyz")
        assertTrue(state.canUndo)
        state.undo()

        assertEquals("ab", state.text)
    }

    // ---- toggleLink -----------------------------------------------------------------

    @Test
    fun aLinkOverASelectionCoversExactlyTheSelectionAndOpensForEditing() {
        val state = HyphenTextState("see the docs now")
        state.select(8, 12)

        state.toggleLink()

        val link = state.spans.single { it.style is MarkupStyle.Link }
        assertEquals(MarkupStyleRange(MarkupStyle.Link(""), 8, 12), link)
        assertEquals(link, state.activeLinkForEditing)
        assertEquals("see the docs now", state.text)
        assertTrue(state.canUndo)
    }

    @Test
    fun aLinkOverASelectionCanBeUndone() {
        val state = HyphenTextState("see the docs now")
        state.select(8, 12)

        state.toggleLink()
        state.undo()

        assertTrue(state.spans.none { it.style is MarkupStyle.Link })
        assertEquals("see the docs now", state.text)
    }

    @Test
    fun aLinkAtTheCaretInsertsAPlaceholderAndOpensItForEditing() {
        val state = HyphenTextState("ab **cd**")
        state.select(1)

        state.toggleLink()

        assertEquals("alinkb cd", state.text)
        val link = state.spans.single { it.style is MarkupStyle.Link }
        assertEquals(MarkupStyleRange(MarkupStyle.Link(""), 1, 5), link)
        assertEquals(link, state.activeLinkForEditing)
        // The bold text further on moved with the text.
        assertEquals(listOf(MarkupStyleRange(MarkupStyle.Bold, 7, 9)), state.spansOf(MarkupStyle.Bold))
        assertTrue(state.canUndo)
    }

    @Test
    fun aLinkPlaceholderCanBeUndone() {
        val state = HyphenTextState("ab")
        state.select(1)

        state.toggleLink()
        state.undo()

        assertEquals("ab", state.text)
        assertTrue(state.spans.none { it.style is MarkupStyle.Link })
    }

    @Test
    fun toggleLinkInsideALinkOpensThatLinkAndChangesNothing() {
        val state = HyphenTextState("a [docs](https://example.com) b")
        val link = state.spans.single { it.style is MarkupStyle.Link }
        assertEquals(2, link.start)
        assertEquals(6, link.end)

        for (caret in listOf(2, 4, 6)) {
            state.dismissLinkEdit()
            state.select(caret)
            state.toggleLink()
            assertEquals(link, state.activeLinkForEditing, "caret at $caret")
            assertEquals("a docs b", state.text)
            assertEquals(1, state.spans.count { it.style is MarkupStyle.Link })
        }
    }

    @Test
    fun toggleLinkRightOutsideALinkMakesANewOne() {
        val state = HyphenTextState("a [docs](https://example.com) b")
        state.select(1)

        state.toggleLink()

        assertEquals("alink docs b", state.text)
        assertEquals(2, state.spans.count { it.style is MarkupStyle.Link })
        assertEquals(MarkupStyleRange(MarkupStyle.Link(""), 1, 5), state.activeLinkForEditing)
    }

    // ---- hasStyle -------------------------------------------------------------------

    @Test
    fun aLinkMadeRightBeforeOneWithoutAnAddressIsALinkOfItsOwnAndTheOneThatOpens() {
        val state = HyphenTextState("ab")
        state.select(1, 2)
        state.toggleLink()
        state.dismissLinkEdit()
        assertNull(state.activeLinkForEditing)

        state.select(0, 1)
        state.toggleLink()

        // Two links that touch are two links, in a file as well: `[a]()[b]()`.
        val first = MarkupStyleRange(MarkupStyle.Link(""), 0, 1)
        val second = MarkupStyleRange(MarkupStyle.Link(""), 1, 2)
        assertEquals(setOf(first, second), state.spans.filter { it.style is MarkupStyle.Link }.toSet())
        assertEquals(first, state.activeLinkForEditing)
    }

    @Test
    fun aHeadingIsNotPutOnALineOfNothingButSpaces() {
        val state = HyphenTextState("a\n\n  \n\nb")
        state.select(4)
        assertFalse(state.toggleStyle(MarkupStyle.H2))
        assertTrue(state.spans.isEmpty())
        assertEquals("a\n\n  \n\nb", state.toMarkdown())
        // On a line with text it is put, and says so.
        state.select(0)
        assertTrue(state.toggleStyle(MarkupStyle.H2))
        assertEquals("## a\n\n  \n\nb", state.toMarkdown())
    }

    @Test
    fun whatTheHostSetsIsWhatItReadsBack() {
        val state = HyphenTextState("ab")
        assertEquals(0, state.suggestionSelectedIndex)
        state.suggestionSelectedIndex = 3
        assertEquals(3, state.suggestionSelectedIndex)
        // What is drawn only while the field has the focus goes by this.
        assertFalse(state.hasFocus)
        state.isFocused = true
        assertTrue(state.hasFocus)
        state.isFocused = false
        assertFalse(state.hasFocus)
    }

    @Test
    fun aLinkIsOnFromItsFirstCharacterToRightAfterItsLast() {
        val state = HyphenTextState("a [docs](https://example.com) b")

        val on = (0..8).filter { caret ->
            state.select(caret)
            state.hasStyle(anyLink)
        }

        assertEquals(listOf(2, 3, 4, 5, 6), on)
    }

    @Test
    fun aLinkIsOnForASelectionOnlyWhenItCoversAllOfIt() {
        val state = HyphenTextState("a [docs](https://example.com) b")

        fun on(start: Int, end: Int): Boolean {
            state.select(start, end)
            return state.hasStyle(anyLink)
        }

        assertTrue(on(2, 6))
        assertTrue(on(3, 5))
        assertFalse(on(1, 6))
        assertFalse(on(2, 7))
        assertFalse(on(0, 1))
    }

    @Test
    fun aStyleAtTheCaretIsOnAfterItsFirstCharacterAndRightAfterItsLast() {
        val state = HyphenTextState("a **bcd** e")

        val on = (0..7).filter { caret ->
            state.select(caret)
            state.hasStyle(MarkupStyle.Bold)
        }

        // Right before the bold text, typing is not bold; right after it, it is.
        assertEquals(listOf(3, 4, 5), on)
    }

    @Test
    fun aStyleIsOnForASelectionOnlyWhenItCoversAllOfIt() {
        val state = HyphenTextState("a **bcd** e")

        fun on(start: Int, end: Int): Boolean {
            state.select(start, end)
            return state.hasStyle(MarkupStyle.Bold)
        }

        assertTrue(on(2, 5))
        assertTrue(on(2, 3))
        assertTrue(on(4, 5))
        assertFalse(on(1, 5))
        assertFalse(on(2, 6))
        assertFalse(on(5, 6))
    }

    @Test
    fun aStyleSwitchedOnOrOffAtTheCaretAnswersBeforeAnythingIsTyped() {
        val state = HyphenTextState("a **bcd** e")

        state.select(0)
        assertFalse(state.hasStyle(MarkupStyle.Bold))
        state.toggleStyle(MarkupStyle.Bold)
        assertTrue(state.hasStyle(MarkupStyle.Bold))

        state.select(4)
        assertTrue(state.hasStyle(MarkupStyle.Bold))
        state.toggleStyle(MarkupStyle.Bold)
        assertFalse(state.hasStyle(MarkupStyle.Bold))
    }

    @Test
    fun aHeadingIsOnOnlyWhenEveryLineOfTheSelectionHasIt() {
        val state = HyphenTextState("# one\n# two\nthree")

        fun on(start: Int, end: Int = start): Boolean {
            state.select(start, end)
            return state.hasStyle(MarkupStyle.H1)
        }

        assertTrue(on(0))
        assertTrue(on(3))
        assertTrue(on(5))
        assertTrue(on(1, 2))
        assertFalse(on(9))
        assertFalse(on(2, 6))
        assertFalse(on(5, 9))
        assertFalse(on(1, 2).not())
    }

    // ---- clearAllStyles -------------------------------------------------------------

    @Test
    fun clearingStylesOverASelectionTakesTheStylesOffThatTextOnly() {
        val state = HyphenTextState("**abcd** *ef*")
        state.select(1, 3)

        state.clearAllStyles()

        assertEquals("abcd ef", state.text)
        assertEquals(
            listOf(MarkupStyleRange(MarkupStyle.Bold, 0, 1), MarkupStyleRange(MarkupStyle.Bold, 3, 4)),
            state.spansOf(MarkupStyle.Bold).sortedBy { it.start },
        )
        assertEquals(listOf(MarkupStyleRange(MarkupStyle.Italic, 5, 7)), state.spansOf(MarkupStyle.Italic))
        assertEquals("**a**bc**d** *ef*", state.toMarkdown())
        assertTrue(state.canUndo)
    }

    @Test
    fun clearingStylesTakesOffHeadingsAndKeepsListsAndRawBlocks() {
        val state = HyphenTextState("# **ab**\n\n- **cd**\n\n```\n**ef**\n```\n")
        state.select(0, state.text.length)

        state.clearAllStyles()

        assertTrue(state.spans.none { it.style == MarkupStyle.Bold })
        assertEquals("ab\n\n- cd\n\n```\n**ef**\n```\n", state.toMarkdown())
    }

    @Test
    fun clearingStylesAtTheCaretSwitchesThemOffForWhatIsTypedNext() {
        val state = HyphenTextState("**ab** [cd](https://example.com)")
        state.select(1)
        assertTrue(state.hasStyle(MarkupStyle.Bold))

        state.clearAllStyles()

        assertFalse(state.hasStyle(MarkupStyle.Bold))
        assertEquals("ab cd", state.text)
        assertEquals(listOf(MarkupStyleRange(MarkupStyle.Bold, 0, 2)), state.spansOf(MarkupStyle.Bold))
        assertFalse(state.canUndo)
    }

    @Test
    fun clearingStylesKeepsABareAddressALink() {
        val state = HyphenTextState("see https://example.com now")
        state.select(0, state.text.length)

        state.clearAllStyles()

        assertEquals(1, state.spans.count { it.style is MarkupStyle.Link })
        assertEquals("see https://example.com now", state.toMarkdown())
    }

    // ---- insertHorizontalRule -------------------------------------------------------

    @Test
    fun aRuleInTheMiddleOfALineGetsAnEmptyLineBeforeIt() {
        val state = HyphenTextState("ab")
        state.select(2)

        state.insertHorizontalRule()

        assertEquals("ab\n\n---\n", state.toMarkdown())
        assertEquals(TextRange(state.text.length), state.selection)
        assertTrue(state.canUndo)
    }

    @Test
    fun aRuleAtTheStartOfTheTextGetsNothingBeforeIt() {
        val state = HyphenTextState("")

        state.insertHorizontalRule()

        assertEquals("---\n", state.toMarkdown())
    }

    @Test
    fun aRuleOnTheLineRightUnderTextGetsOneLineEndBeforeIt() {
        val state = HyphenTextState("ab\n")
        state.select(3)

        state.insertHorizontalRule()

        assertEquals("ab\n\n---\n", state.toMarkdown())
    }

    @Test
    fun aRuleUnderAnEmptyLineGetsNothingBeforeIt() {
        val state = HyphenTextState("ab\n\n")
        state.select(4)

        state.insertHorizontalRule()

        assertEquals("ab\n\n---\n", state.toMarkdown())
    }

    @Test
    fun aRuleReplacesTheSelection() {
        val state = HyphenTextState("ab\n\ncd")
        state.select(4, 6)

        state.insertHorizontalRule()

        assertEquals("ab\n\n---\n", state.toMarkdown())
    }

    // ---- updateCodeFenceLanguage ----------------------------------------------------

    @Test
    fun theLanguageOfACodeBlockCanBeChanged() {
        val state = HyphenTextState("a\n\n```kotlin\nval x = 1\n```\n\n**b**\n")
        val fence = state.spans.single { it.style is MarkupStyle.Passthrough }
        state.select(state.text.length - 1)

        state.updateCodeFenceLanguage(fence, "js")

        assertEquals("a\n\n```js\nval x = 1\n```\n\n**b**\n", state.toMarkdown())
        val updated = state.spans.single { it.style is MarkupStyle.Passthrough }
        assertEquals(fence.start, updated.start)
        assertEquals(fence.end - 4, updated.end)
        assertEquals(state.text.substring(updated.start, updated.end), (updated.style as MarkupStyle.Passthrough).rawMarkdown)
        // What comes after the block moved with it, the caret too.
        val bold = state.spansOf(MarkupStyle.Bold).single()
        assertEquals("b", state.text.substring(bold.start, bold.end))
        assertEquals(TextRange(state.text.length - 1), state.selection)
        assertTrue(state.canUndo)
    }

    @Test
    fun aLongerLanguageMovesTheCaretInTheBlockWithTheCode() {
        val state = HyphenTextState("```c\nab\n```\n")
        val fence = state.spans.single { it.style is MarkupStyle.Passthrough }
        state.select(6)

        state.updateCodeFenceLanguage(fence, "kotlin")

        assertEquals("```kotlin\nab\n```\n", state.toMarkdown())
        assertEquals(TextRange(11), state.selection)
    }

    @Test
    fun aCaretOnTheOpeningLineStaysOnIt() {
        val state = HyphenTextState("x\n```kotlin\nab\n```\n")
        val fence = state.spans.single { it.style is MarkupStyle.Passthrough }
        state.select(11)

        state.updateCodeFenceLanguage(fence, "c")

        assertEquals("x\n```c\nab\n```\n", state.toMarkdown())
        assertEquals(TextRange(6), state.selection)
    }

    @Test
    fun aCaretBeforeTheBlockStaysWhereItIs() {
        val state = HyphenTextState("x\n```kotlin\nab\n```\n")
        val fence = state.spans.single { it.style is MarkupStyle.Passthrough }
        state.select(1)

        state.updateCodeFenceLanguage(fence, "c")

        assertEquals(TextRange(1), state.selection)
    }

    @Test
    fun theSameLanguageOrAnUnknownBlockChangesNothing() {
        val state = HyphenTextState("```kotlin\nab\n```\n\n<div>\nx\n</div>\n")
        val fence = state.spans.first { it.style is MarkupStyle.Passthrough }
        val html = state.spans.last { it.style is MarkupStyle.Passthrough }

        state.updateCodeFenceLanguage(fence, "kotlin")
        state.updateCodeFenceLanguage(html, "js")
        state.updateCodeFenceLanguage(fence.copy(start = fence.start + 1), "js")

        assertEquals("```kotlin\nab\n```\n\n<div>\nx\n</div>\n", state.toMarkdown())
        assertFalse(state.canUndo)
    }

    // ---- link editing ---------------------------------------------------------------

    @Test
    fun updatingALinkChangesItsTextAndAddress() {
        val state = HyphenTextState("a [docs](https://example.com) **b**")
        val link = state.spans.single { it.style is MarkupStyle.Link }

        state.updateLink(link, "manual", "https://example.org")

        assertEquals("a [manual](https://example.org) **b**", state.toMarkdown())
        assertNull(state.activeLinkForEditing)
        assertNotNull(state.spans.singleOrNull { it.style == MarkupStyle.Link("https://example.org") })
    }
}
