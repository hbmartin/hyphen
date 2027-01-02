package com.denser.hyphen.state

import androidx.compose.ui.text.TextRange
import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.TriggerConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * A finished mention is one thing to the caret: the caret steps over it, and a selection
 * that ends inside it grows to take all of it.
 */
class MentionSelectionTest {

    private val triggers = listOf(TriggerConfig(trigger = "@", scheme = "mention"))

    /** `Hello @JohnDoe!` with the mention at 6 to 14. */
    private fun note() = HyphenTextState("Hello [@JohnDoe](mention:123)!", triggers).also { state ->
        state.isFocused = true
        val mention = state.spans.single { it.style is MarkupStyle.Mention }
        assertEquals(6, mention.start)
        assertEquals(14, mention.end)
    }

    private fun HyphenTextState.moveTo(start: Int, end: Int = start): TextRange {
        textFieldState.edit { selection = TextRange(start, end) }
        updateSelection(TextRange(start, end))
        return selection
    }

    @Test
    fun aCaretThatComesFromTheLeftJumpsToTheEndOfTheMention() {
        for (from in listOf(0, 5, 6)) {
            val state = note()
            state.moveTo(from)
            assertEquals(TextRange(14), state.moveTo(7), "from $from")
        }
    }

    @Test
    fun aCaretThatComesFromTheRightJumpsToTheStartOfTheMention() {
        for (from in listOf(15, 14)) {
            val state = note()
            state.moveTo(from)
            assertEquals(TextRange(6), state.moveTo(13), "from $from")
        }
    }

    @Test
    fun theCaretCanStandAtEitherEdgeOfTheMention() {
        val state = note()
        assertEquals(TextRange(6), state.moveTo(6))
        assertEquals(TextRange(14), state.moveTo(14))
        assertEquals(TextRange(5), state.moveTo(5))
        assertEquals(TextRange(15), state.moveTo(15))
    }

    @Test
    fun afterAJumpTheNextStepIsCountedFromWhereTheCaretLanded() {
        val state = note()
        state.moveTo(0)
        assertEquals(TextRange(14), state.moveTo(7))
        // One step left from the end goes into the mention again, and jumps to its start.
        assertEquals(TextRange(6), state.moveTo(13))
        // And one step right from the start jumps to its end.
        assertEquals(TextRange(14), state.moveTo(7))
    }

    @Test
    fun aCaretThatWasInsideGoesToTheNearerEdge() {
        fun landed(caret: Int): TextRange {
            val state = HyphenTextState("Hello world!", triggers)
            state.isFocused = true
            state.moveTo(8)
            // The mention is put over the place where the caret last was.
            state.textFieldState.edit { selection = TextRange(6, 11) }
            state.insertMention("@JohnDoe", "mention", "1")
            assertEquals("Hello @JohnDoe!", state.text)
            return state.moveTo(caret)
        }

        assertEquals(TextRange(6), landed(7))
        assertEquals(TextRange(6), landed(9))
        assertEquals(TextRange(14), landed(10))
        assertEquals(TextRange(14), landed(13))
    }

    @Test
    fun aSelectionThatEndsInsideAMentionGrowsToTakeAllOfIt() {
        assertEquals(TextRange(3, 14), note().moveTo(3, 8))
        assertEquals(TextRange(6, 15), note().moveTo(8, 15))
        assertEquals(TextRange(6, 14), note().moveTo(7, 13))
        assertEquals(TextRange(6, 14), note().moveTo(6, 10))
        assertEquals(TextRange(6, 14), note().moveTo(10, 14))
    }

    @Test
    fun aSelectionMadeBackwardsStaysBackwards() {
        assertEquals(TextRange(14, 3), note().moveTo(8, 3))
        assertEquals(TextRange(15, 6), note().moveTo(15, 8))
    }

    @Test
    fun aSelectionThatEndsAtTheEdgesOfAMentionIsLeftAlone() {
        assertEquals(TextRange(6, 14), note().moveTo(6, 14))
        assertEquals(TextRange(0, 6), note().moveTo(0, 6))
        assertEquals(TextRange(14, 15), note().moveTo(14, 15))
        assertEquals(TextRange(2, 5), note().moveTo(2, 5))
        assertEquals(TextRange(3, 15), note().moveTo(3, 15))
    }

    @Test
    fun aSelectionCountsAsTheLastPlaceOfTheCaret() {
        val state = note()
        // A selection that starts right of the mention: the caret then comes from the right.
        state.moveTo(14, 15)
        assertEquals(TextRange(6), state.moveTo(13))
    }

    @Test
    fun aMentionStillBeingTypedDoesNotHoldTheCaret() {
        val state = HyphenTextState("Hello ", triggers)
        state.isFocused = true
        for ((at, typed) in listOf(6 to "@", 7 to "J", 8 to "o")) {
            state.textFieldState.edit {
                replace(at, at, typed)
                selection = TextRange(at + 1)
                state.processInput(this)
            }
        }
        assertNotNull(state.activeTrigger)
        state.moveTo(6)

        assertEquals(TextRange(7), state.moveTo(7))
        assertEquals(TextRange(6, 8), state.moveTo(6, 8))
        assertEquals(TextRange(7, 8), state.moveTo(7, 8))
    }

    // ---- the open trigger -----------------------------------------------------------

    /** `Hi @ab xyz` with a trigger open at 3 and `ab` typed after it. */
    private fun typing(focused: Boolean = true): HyphenTextState {
        val state = HyphenTextState("Hi  xyz", triggers)
        state.isFocused = true
        for ((at, typed) in listOf(3 to "@", 4 to "a", 5 to "b")) {
            state.textFieldState.edit {
                replace(at, at, typed)
                selection = TextRange(at + 1)
                state.processInput(this)
            }
        }
        assertEquals("Hi @ab xyz", state.text)
        assertEquals(3, state.activeTrigger?.startIndex)
        assertEquals("ab", state.activeTrigger?.query)
        state.isFocused = focused
        return state
    }

    @Test
    fun theTriggerStaysOpenWhileTheCaretIsInOrRightAfterWhatWasTyped() {
        for (caret in listOf(3, 4, 6, 7)) {
            val state = typing()
            state.updateSelection(TextRange(caret))
            assertNotNull(state.activeTrigger, "caret at $caret")
        }
    }

    @Test
    fun theTriggerClosesWhenTheCaretLeavesWhatWasTyped() {
        for (caret in listOf(0, 2, 8, 10)) {
            val state = typing()
            state.updateSelection(TextRange(caret))
            assertNull(state.activeTrigger, "caret at $caret")
        }
    }

    @Test
    fun theTriggerStaysOpenWhileTheFieldHasNoFocus() {
        val state = typing(focused = false)
        state.updateSelection(TextRange(0))
        assertNotNull(state.activeTrigger)
    }
}
