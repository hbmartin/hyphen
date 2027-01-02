package com.denser.hyphen.state

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.text.TextRange
import com.denser.hyphen.model.MarkupStyle
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals

/** The signal to save by: one for each change of the note, none for a caret that moves. */
class EditsFlowTest {

    /** Runs [steps], each followed by a chance for the flow to see it, and counts the signals after each. */
    private fun signals(state: HyphenTextState, vararg steps: () -> Unit): List<Int> = runBlocking {
        var seen = 0
        val job = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            state.editsFlow.collect { seen++ }
        }
        val counts = ArrayList<Int>()
        for (step in steps) {
            step()
            // What was written is told to those who watch, as a frame would.
            Snapshot.sendApplyNotifications()
            repeat(3) { yield() }
            counts += seen
        }
        job.cancelAndJoin()
        counts
    }

    private fun HyphenTextState.caret(at: Int) = textFieldState.edit { selection = TextRange(at) }

    private fun HyphenTextState.type(at: Int, text: String) {
        textFieldState.edit {
            replace(at, at, text)
            selection = TextRange(at + text.length)
        }
    }

    @Test
    fun theMarkdownFlowStartsWithTheNoteAsItWouldBeSaved() = runBlocking {
        val state = HyphenTextState("Some __bold__ text.\n")
        assertEquals("Some __bold__ text.\n", state.markdownFlow.first())
    }

    @Test
    fun nothingIsSignalledForANoteThatIsOnlyOpened() {
        val state = HyphenTextState("Some **bold** text.\n")
        assertEquals(listOf(0), signals(state, { }))
    }

    @Test
    fun aCaretThatMovesIsNoEdit() {
        val state = HyphenTextState("Some **bold** text.\n")
        assertEquals(
            listOf(0, 0, 0),
            signals(state, { state.caret(3) }, { state.caret(9) }, { state.textFieldState.edit { selection = TextRange(2, 7) } }),
        )
    }

    @Test
    fun eachChangeOfTheTextIsSignalledOnce() {
        val state = HyphenTextState("Some **bold** text.\n")
        assertEquals(
            listOf(1, 2, 2, 3),
            signals(
                state,
                { state.type(4, "x") },
                { state.type(5, "yz") },
                { state.caret(0) },
                { state.textFieldState.edit { replace(0, 1, "") } },
            ),
        )
    }

    @Test
    fun aChangeOfStyleAloneIsSignalled() {
        val state = HyphenTextState("Some plain text.\n")
        val counts = signals(
            state,
            { state.textFieldState.edit { selection = TextRange(5, 10) } },
            { state.toggleStyle(MarkupStyle.Bold) },
            { state.toggleStyle(MarkupStyle.Bold) },
        )
        assertEquals(0, counts[0], "selecting is no edit")
        assertEquals(1, counts[1], "bold on")
        assertEquals(2, counts[2], "bold off")
        assertEquals("Some plain text.\n", state.toMarkdown())
    }

    @Test
    fun undoAndACheckboxAreSignalled() {
        val state = HyphenTextState("- [ ] task\n")
        val counts = signals(
            state,
            { state.toggleCheckbox(0) },
            { state.undo() },
        )
        assertEquals(1, counts[0])
        assertEquals(2, counts[1])
        assertEquals("- [ ] task\n", state.toMarkdown())
    }

    @Test
    fun textPutBackAsItWasIsStillTwoEdits() {
        // The file may have been saved in between: the signal says "look again", not "differs".
        val state = HyphenTextState("abc\n")
        assertEquals(listOf(1, 2), signals(state, { state.type(1, "x") }, { state.textFieldState.edit { replace(1, 2, "") } }))
        assertEquals("abc\n", state.toMarkdown())
    }
}
