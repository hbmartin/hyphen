package com.denser.hyphen.state

import androidx.compose.ui.text.TextRange
import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.model.TriggerConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What a command leaves behind. Three things are kept between keys: a style switched on
 * for the next character, the selection the field had before a toolbar took the focus,
 * and a dialog that is open on a link or a code block. A command that changes the text
 * under them has to drop them, or the next key acts on text that is no longer there.
 */
class HyphenTextStateHousekeepingTest {

    private val triggers = listOf(TriggerConfig(trigger = "@", scheme = "mention"))

    private fun HyphenTextState.select(start: Int, end: Int = start) {
        textFieldState.edit { selection = TextRange(start, end) }
        updateSelection(TextRange(start, end))
    }

    /** Switches bold on for the next character typed at [at]. */
    private fun HyphenTextState.pendBoldAt(at: Int) {
        select(at)
        toggleStyle(MarkupStyle.Bold)
        assertEquals(mapOf<MarkupStyle, Boolean>(MarkupStyle.Bold to true), pendingOverrides)
    }

    /**
     * True when the field still remembers a selection from before it lost the focus: a
     * style toggled now, with only a caret, would land on that selection.
     */
    private fun HyphenTextState.remembersASelection(): Boolean {
        isFocused = false
        textFieldState.edit { selection = TextRange(0) }
        val before = spans.count { it.style == MarkupStyle.Highlight }
        toggleStyle(MarkupStyle.Highlight)
        return spans.count { it.style == MarkupStyle.Highlight } != before
    }

    private fun focused(source: String) = HyphenTextState(source, triggers).also { it.isFocused = true }

    private fun HyphenTextState.type(at: Int, text: String) {
        textFieldState.edit {
            replace(at, at, text)
            selection = TextRange(at + text.length)
            processInput(this)
        }
    }

    // ---- the remembered selection ---------------------------------------------------

    @Test
    fun aSelectionIsRememberedWhenTheFieldLosesTheFocus() {
        val state = focused("one two three")
        state.select(4, 7)

        assertTrue(state.remembersASelection())
        assertEquals(listOf(MarkupStyleRange(MarkupStyle.Highlight, 4, 7)), state.spans)
    }

    @Test
    fun aStyleToggledOnTheRememberedSelectionUsesItUp() {
        val state = focused("one two three")
        state.select(4, 7)
        state.isFocused = false
        state.textFieldState.edit { selection = TextRange(0) }

        state.toggleStyle(MarkupStyle.Bold)

        assertEquals(listOf(MarkupStyleRange(MarkupStyle.Bold, 4, 7)), state.spans)
        assertFalse(state.remembersASelection())
    }

    @Test
    fun everyCommandThatChangesTheTextForgetsTheRememberedSelection() {
        val commands = mapOf<String, (HyphenTextState) -> Unit>(
            "clearAllStyles" to { it.clearAllStyles() },
            "insertHorizontalRule" to { it.insertHorizontalRule() },
            "toggleCodeBlock" to { it.toggleCodeBlock() },
            "toggleCheckbox" to { it.toggleCheckbox() },
            "toggle a list" to { it.toggleStyle(MarkupStyle.BulletList) },
            "setMarkdown" to { it.setMarkdown("one two three four") },
            "insertMention" to { it.insertMention("@Ann", "mention", "1") },
        )
        for ((name, command) in commands) {
            val state = focused("one **two** three")
            state.select(4, 7)
            command(state)
            assertFalse(state.remembersASelection(), name)
        }
    }

    @Test
    fun editingALinkOrACodeBlockForgetsTheRememberedSelection() {
        val linked = focused("a [docs](https://example.com) b")
        linked.select(0, 1)
        linked.updateLink(linked.spans.single { it.style is MarkupStyle.Link }, "manual", "https://example.org")
        assertFalse(linked.remembersASelection())

        val fenced = focused("a\n\n```kotlin\nx\n```\n")
        fenced.select(0, 1)
        fenced.updateCodeFenceLanguage(fenced.spans.single { it.style is MarkupStyle.Passthrough }, "js")
        assertFalse(fenced.remembersASelection())
    }

    // ---- a style switched on for the next character ---------------------------------

    @Test
    fun commandsThatChangeTheTextForgetAStyleSwitchedOn() {
        val commands = mapOf<String, (HyphenTextState) -> Unit>(
            "insertHorizontalRule" to { it.insertHorizontalRule() },
            "toggleCodeBlock on" to { it.toggleCodeBlock() },
            "setMarkdown" to { it.setMarkdown("other") },
            "insertMention" to { it.insertMention("@Ann", "mention", "1") },
            "clearAllStyles over a selection" to {
                it.textFieldState.edit { selection = TextRange(0, 3) }
                it.clearAllStyles()
            },
        )
        for ((name, command) in commands) {
            val state = focused("one two three")
            state.pendBoldAt(5)
            command(state)
            assertEquals(emptyMap(), state.pendingOverrides, name)
        }
    }

    @Test
    fun takingACodeBlockAwayForgetsAStyleSwitchedOn() {
        val state = focused("```\ncode\n```\n")
        state.select(6)
        state.pendingOverrides = mapOf(MarkupStyle.Bold to true)

        state.toggleCodeBlock()

        assertEquals("code\n", state.text)
        assertEquals(emptyMap(), state.pendingOverrides)
    }

    @Test
    fun editingALinkOrACodeBlockForgetsAStyleSwitchedOn() {
        val linked = focused("a [docs](https://example.com) b")
        linked.pendBoldAt(1)
        linked.updateLink(linked.spans.single { it.style is MarkupStyle.Link }, "manual", "https://example.org")
        assertEquals(emptyMap(), linked.pendingOverrides)

        val fenced = focused("a\n\n```kotlin\nx\n```\n")
        fenced.pendBoldAt(1)
        fenced.updateCodeFenceLanguage(fenced.spans.single { it.style is MarkupStyle.Passthrough }, "js")
        assertEquals(emptyMap(), fenced.pendingOverrides)
    }

    @Test
    fun clearingStylesInsideALinkSwitchesTheLinkOffForWhatIsTypedNext() {
        val state = focused("a [docs](https://example.com) b")
        val link = MarkupStyle.Link("https://example.com")

        fun switchedOffAt(caret: Int): Boolean {
            state.clearPendingOverrides()
            state.select(caret)
            state.clearAllStyles()
            return state.pendingOverrides[link] == false
        }

        // The link covers 2 to 6. Typing at its start is before it; at its end, still in it.
        assertEquals(listOf(3, 4, 5, 6), (0..8).filter { switchedOffAt(it) })
    }

    // ---- open dialogs ---------------------------------------------------------------

    @Test
    fun makingALinkClosesADialogOpenOnAnotherSpan() {
        for (range in listOf(0 to 1, 0 to 0)) {
            val state = focused("ab [docs](https://example.com) cd")
            val link = state.spans.single { it.style is MarkupStyle.Link }
            state.openSpanInteraction(link)
            assertNotNull(state.activeSpanInteraction)

            state.select(range.first, range.second)
            state.toggleLink()

            assertNull(state.activeSpanInteraction, "selection $range")
            assertNotNull(state.activeLinkForEditing)
        }
    }

    @Test
    fun aDialogIsOpenedOnlyOnASpanOfTheNote() {
        val state = focused("a [docs](https://example.com) b")
        val link = state.spans.single { it.style is MarkupStyle.Link }

        state.openSpanInteraction(link.copy(end = link.end + 1))
        assertNull(state.activeSpanInteraction)

        state.openSpanInteraction(link)
        assertEquals(link, state.activeSpanInteraction?.span)
        assertEquals(link.start, state.activeSpanInteraction?.hitOffset)

        state.dismissSpanInteraction()
        assertNull(state.activeSpanInteraction)
    }

    @Test
    fun changingALinkClosesWhatWasOpenOnItAndLeavesOtherDialogsOpen() {
        val source = "[one](https://example.com/1) and [two](https://example.com/2)"
        fun links(state: HyphenTextState) = state.spans.filter { it.style is MarkupStyle.Link }.sortedBy { it.start }

        // Open on the link that is changed: closed.
        val same = focused(source)
        val (first, _) = links(same)
        same.editLink(first)
        same.openSpanInteraction(first)
        same.updateLink(first, "uno", "https://example.com/1")
        assertNull(same.activeLinkForEditing)
        assertNull(same.activeSpanInteraction)
        assertEquals(TextRange(3), same.selection)

        // Open on the other link: left open.
        val other = focused(source)
        val (one, two) = links(other)
        other.editLink(two)
        other.openSpanInteraction(two)
        other.replaceSpanText(one, "one", keepStyle = true)
        assertEquals(two, other.activeLinkForEditing)
        assertEquals(two, other.activeSpanInteraction?.span)
    }

    @Test
    fun replacingTheTextOfASpanKeepsOrDropsItsStyleAsAsked() {
        val kept = focused("a **bold** b")
        kept.replaceSpanText(kept.spans.single(), "strong", keepStyle = true)
        assertEquals("a **strong** b", kept.toMarkdown())
        assertEquals(TextRange(8), kept.selection)

        val dropped = focused("a **bold** b")
        dropped.replaceSpanText(dropped.spans.single(), "plain")
        assertEquals("a plain b", dropped.toMarkdown())
        assertTrue(dropped.spans.isEmpty())

        val emptied = focused("a **bold** b")
        emptied.replaceSpanText(emptied.spans.single(), "", keepStyle = true)
        assertEquals("a  b", emptied.text)
        assertTrue(emptied.spans.isEmpty())

        val unknown = focused("a **bold** b")
        unknown.replaceSpanText(MarkupStyleRange(MarkupStyle.Bold, 0, 1), "x")
        assertEquals("a **bold** b", unknown.toMarkdown())
        assertFalse(unknown.canUndo)
    }

    @Test
    fun changingOrRemovingACodeBlockClosesTheDialogOpenOnIt() {
        val renamed = focused("```kotlin\nx\n```\n\n[docs](https://example.com)")
        val fence = renamed.spans.single { it.style is MarkupStyle.Passthrough }
        renamed.openSpanInteraction(fence)
        renamed.updateCodeFenceLanguage(fence, "js")
        assertNull(renamed.activeSpanInteraction)

        val removed = focused("```kotlin\nx\n```\n\n[docs](https://example.com)")
        val block = removed.spans.single { it.style is MarkupStyle.Passthrough }
        removed.openSpanInteraction(block)
        removed.select(10)
        removed.toggleCodeBlock()
        assertEquals("x\n\ndocs", removed.text)
        assertNull(removed.activeSpanInteraction)
    }

    @Test
    fun aDialogOpenOnAnotherSpanStaysOpenWhenACodeBlockChanges() {
        val renamed = focused("```kotlin\nx\n```\n\n[docs](https://example.com)")
        val link = renamed.spans.single { it.style is MarkupStyle.Link }
        renamed.openSpanInteraction(link)
        renamed.updateCodeFenceLanguage(renamed.spans.single { it.style is MarkupStyle.Passthrough }, "js")
        assertNotNull(renamed.activeSpanInteraction)

        val removed = focused("```kotlin\nx\n```\n\n[docs](https://example.com)")
        removed.openSpanInteraction(removed.spans.single { it.style is MarkupStyle.Link })
        removed.select(10)
        removed.toggleCodeBlock()
        assertNotNull(removed.activeSpanInteraction)
    }

    @Test
    fun loadingANoteClosesTheLinkDialog() {
        val state = focused("a [docs](https://example.com) b")
        state.editLink(state.spans.single { it.style is MarkupStyle.Link })
        assertNotNull(state.activeLinkForEditing)

        state.setMarkdown("other")

        assertNull(state.activeLinkForEditing)
    }

    @Test
    fun onlyALinkOfTheNoteIsOpenedForEditing() {
        val state = focused("a [docs](https://example.com) **b**")
        val link = state.spans.single { it.style is MarkupStyle.Link }

        state.editLink(state.spans.single { it.style == MarkupStyle.Bold })
        assertNull(state.activeLinkForEditing)
        state.editLink(link.copy(start = link.start + 1))
        assertNull(state.activeLinkForEditing)

        state.editLink(link)
        assertEquals(link, state.activeLinkForEditing)
        state.dismissLinkEdit()
        assertNull(state.activeLinkForEditing)
    }

    // ---- an open trigger ------------------------------------------------------------

    @Test
    fun aRuleOrACodeBlockClosesAnOpenTrigger() {
        val commands = mapOf<String, (HyphenTextState) -> Unit>(
            "insertHorizontalRule" to { it.insertHorizontalRule() },
            "toggleCodeBlock" to { it.toggleCodeBlock() },
            "insertMention" to { it.insertMention("@Ann", "mention", "1") },
        )
        for ((name, command) in commands) {
            val state = focused("Hi ")
            state.type(3, "@")
            state.type(4, "a")
            assertNotNull(state.activeTrigger, name)

            command(state)

            assertNull(state.activeTrigger, name)
        }
    }

    // ---- undo points ----------------------------------------------------------------

    @Test
    fun everyCommandCanBeTakenBackInOneStep() {
        val commands = mapOf<String, (HyphenTextState) -> Unit>(
            "a list" to { it.toggleStyle(MarkupStyle.BulletList) },
            "a quote" to { it.toggleStyle(MarkupStyle.Blockquote) },
            "bold" to { it.toggleStyle(MarkupStyle.Bold) },
            "a heading" to { it.toggleStyle(MarkupStyle.H2) },
            "a checkbox" to { it.toggleStyle(MarkupStyle.CheckboxUnchecked) },
            "a code block" to { it.toggleCodeBlock() },
            "a rule" to { it.insertHorizontalRule() },
            "a link" to { it.toggleLink() },
            "a mention" to { it.insertMention("@Ann", "mention", "1") },
            "inserted text" to { it.insertText("xyz") },
            "cleared styles" to { it.clearAllStyles() },
        )
        for ((name, command) in commands) {
            val state = focused("one **two** three\n")
            state.select(4, 7)
            val before = state.toMarkdown()
            assertFalse(state.canUndo, name)

            command(state)

            assertTrue(state.canUndo, name)
            state.undo()
            assertEquals(before, state.toMarkdown(), name)
            assertEquals(listOf(MarkupStyleRange(MarkupStyle.Bold, 4, 7)), state.spans.map { it.copy(origin = null) }, name)
            assertFalse(state.canUndo, name)
            assertTrue(state.canRedo, name)
        }
    }

    @Test
    fun aCheckboxTickedAndACodeBlockLanguageCanBeTakenBack() {
        val ticked = focused("- [ ] todo\n")
        ticked.select(3)
        ticked.toggleCheckbox()
        assertEquals("- [x] todo\n", ticked.toMarkdown())
        ticked.undo()
        assertEquals("- [ ] todo\n", ticked.toMarkdown())

        val renamed = focused("```kotlin\nx\n```\n")
        renamed.updateCodeFenceLanguage(renamed.spans.single(), "js")
        renamed.undo()
        assertEquals("```kotlin\nx\n```\n", renamed.toMarkdown())
    }

    @Test
    fun aCheckboxToggleThatChangesNothingLeavesNoUndoPoint() {
        val state = focused("plain\n")
        state.select(2)

        state.toggleCheckbox()

        assertEquals("plain\n", state.toMarkdown())
        assertFalse(state.canUndo)
    }

    // ---- what newly typed text gets -------------------------------------------------

    @Test
    fun aStyleSwitchedOffAtTheCaretIsNotGivenToWhatIsTypedNext() {
        val state = focused("**ab**")
        state.select(2)
        state.toggleStyle(MarkupStyle.Bold)

        state.type(2, "c")

        assertEquals("**ab**c", state.toMarkdown())
    }

    @Test
    fun aStyleSwitchedOnAtTheCaretIsGivenToWhatIsTypedNext() {
        val state = focused("ab")
        state.pendBoldAt(2)

        state.type(2, "c")

        assertEquals("ab**c**", state.toMarkdown())
    }

    @Test
    fun textTypedRightAfterStyledTextGetsTheStyleAndTextTypedRightBeforeDoesNot() {
        val after = focused("**ab** x")
        after.select(2)
        after.type(2, "c")
        assertEquals("**abc** x", after.toMarkdown())

        val before = focused("x **ab**")
        before.select(2)
        before.type(2, "c")
        assertEquals("x c**ab**", before.toMarkdown())
    }

    @Test
    fun aHeadingSwitchedOnForAnEmptyLineIsGivenToWhatIsTypedThere() {
        val state = focused("one\n")
        state.select(4)
        state.toggleStyle(MarkupStyle.H2)
        assertTrue(state.hasStyle(MarkupStyle.H2))

        state.type(4, "T")

        assertEquals("one\n## T", state.toMarkdown())
    }

    @Test
    fun switchingOnAnotherHeadingSwitchesTheFirstOff() {
        val state = focused("one\n")
        state.select(4)
        state.toggleStyle(MarkupStyle.H2)
        state.toggleStyle(MarkupStyle.H3)

        assertEquals(true, state.pendingOverrides[MarkupStyle.H3])
        assertEquals(false, state.pendingOverrides[MarkupStyle.H2])
        assertTrue(state.hasStyle(MarkupStyle.H3))
        assertFalse(state.hasStyle(MarkupStyle.H2))

        state.type(4, "T")
        assertEquals("one\n### T", state.toMarkdown())
    }

    @Test
    fun aNewLineAfterAHeadingIsNoHeading() {
        val state = focused("# Head")
        state.select(4)
        state.type(4, "\n")
        state.type(5, "x")

        assertEquals("# Head\nx", state.toMarkdown())
    }

    @Test
    fun aNewLineInsideBoldTextKeepsBothLinesBold() {
        val state = focused("**abcd**")
        state.select(2)
        state.type(2, "\n")

        assertEquals("ab\ncd", state.text)
        // One paragraph of two lines: Markdown lets bold run over the line end.
        assertEquals("**ab\ncd**", state.toMarkdown())
        assertEquals(listOf(MarkupStyleRange(MarkupStyle.Bold, 0, 5)), state.spans.map { it.copy(origin = null) })
    }
}
