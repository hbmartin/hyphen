package com.denser.hyphen.state

import com.denser.hyphen.testing.Edit
import com.denser.hyphen.testing.EditorDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Which keys start an undo step of their own. The first change does, and so does every
 * key that ends a word: a space typed, a space deleted, a character swapped for a space.
 * Letters in between join the step before them, for as long as they follow each other
 * quickly; that part goes by the clock and is not tested here.
 */
class UndoStopsTest {

    /** For each of [edits] on [source]: whether it asked for an undo step of its own. */
    private fun stops(source: String, vararg edits: Edit, history: Boolean = true): List<Boolean> {
        val driver = EditorDriver(source)
        driver.state.historyEnabled = history
        val asked = ArrayList<Boolean>()
        driver.state.onCheckpoint = { _, force -> asked.add(force) }
        return edits.map { edit ->
            asked.clear()
            driver.apply(edit)
            assertTrue(asked.isNotEmpty(), "$edit reported no checkpoint")
            asked.any { it }
        }
    }

    @Test
    fun theFirstKeyAndEveryKeyThatEndsAWordStartAStep() {
        for (space in listOf(" ", "\u00A0", "\t", "\n")) {
            assertEquals(
                listOf(true, false, true, false, false),
                stops("", Edit.Insert(0, "a"), Edit.Insert(1, "b"), Edit.Insert(2, space), Edit.Insert(3, "c"), Edit.Insert(4, "d")),
                "typing '$space'",
            )
        }
    }

    @Test
    fun lettersAndPunctuationJoinTheStepBeforeThem() {
        assertEquals(
            listOf(true, false, false, false),
            stops("", Edit.Insert(0, "a"), Edit.Insert(1, "."), Edit.Insert(2, "c"), Edit.Insert(3, "-")),
        )
    }

    @Test
    fun deletingASpaceStartsAStepAndDeletingALetterDoesNot() {
        // "ab cde", then e, d and c go, then the space, then b.
        assertEquals(
            listOf(true, false, false, false, true, false),
            stops(
                "ab cd",
                Edit.Insert(5, "e"), Edit.Backspace(6), Edit.Backspace(5), Edit.Backspace(4), Edit.Backspace(3), Edit.Backspace(2),
            ),
        )
    }

    @Test
    fun deletingTheSpaceBeforeTheCaretCountsNotTheOneAfterIt() {
        // The caret stands after `b`; the character that goes is `b`, and a space follows it.
        assertEquals(listOf(true, false), stops("ab cd", Edit.Insert(5, "e"), Edit.Backspace(2)))
        // Here the character that goes is the space, and letters stand on both sides.
        assertEquals(listOf(true, true), stops("ab cd", Edit.Insert(5, "e"), Edit.Backspace(3)))
    }

    @Test
    fun aCharacterSwappedForASpaceStartsAStep() {
        assertEquals(listOf(true, true, false), stops("abXcd", Edit.Insert(5, "e"), Edit.Replace(2, 3, " "), Edit.Insert(3, "z")))
        assertEquals(listOf(true, false, false), stops("abXcd", Edit.Insert(5, "e"), Edit.Replace(2, 3, "Y"), Edit.Insert(3, "z")))
        // The space that counts is the one put in, not one that stands before it.
        assertEquals(listOf(true, false), stops("a Xcd", Edit.Insert(5, "e"), Edit.Replace(2, 3, "Y")))
    }

    @Test
    fun aSpaceAlreadyInTheTextDoesNotMakeTheNextLetterAStep() {
        assertEquals(listOf(true, false, false), stops("a b", Edit.Insert(3, "c"), Edit.Insert(2, "x"), Edit.Insert(1, "y")))
    }

    @Test
    fun withoutAHistoryOfItsOwnTheFirstChangeIsStillAStep() {
        assertEquals(
            listOf(true, false, true, false),
            stops("", Edit.Insert(0, "a"), Edit.Insert(1, "b"), Edit.Insert(2, " "), Edit.Insert(3, "c"), history = false),
        )
    }

    @Test
    fun withoutAHistoryOfItsOwnNothingCanBeUndoneHere() {
        val driver = EditorDriver("")
        assertTrue(driver.state.historyEnabled)
        driver.state.historyEnabled = false
        assertFalse(driver.state.historyEnabled)
        driver.apply(Edit.Insert(0, "a"))
        driver.apply(Edit.Insert(1, " "))
        driver.apply(Edit.Insert(2, "b"))
        assertFalse(driver.state.canUndo)
        assertEquals("a b", driver.state.text)
    }

    @Test
    fun withoutAHistoryAndWithoutAListenerNoCheckpointIsMade() {
        val state = HyphenTextState("ab")
        state.historyEnabled = false
        state.saveSnapshot(force = true)
        assertFalse(state.canUndo)
        state.historyEnabled = true
        state.saveSnapshot(force = true)
        assertTrue(state.canUndo)
    }

    @Test
    fun theListenersAreTheOnesThatWereSet() {
        val state = HyphenTextState("ab")
        assertNull(state.onCheckpoint)
        assertNull(state.onUndo)
        assertNull(state.onRedo)
        val checkpoint: (HyphenSnapshot, Boolean) -> Unit = { _, _ -> }
        val undo: () -> Unit = {}
        val redo: () -> Unit = {}
        state.onCheckpoint = checkpoint
        state.onUndo = undo
        state.onRedo = redo
        assertSame(checkpoint, state.onCheckpoint)
        assertSame(undo, state.onUndo)
        assertSame(redo, state.onRedo)
    }

    @Test
    fun aCheckpointCarriesTheTextAsItWasBeforeTheKey() {
        val driver = EditorDriver("ab")
        val seen = ArrayList<HyphenSnapshot>()
        driver.state.onCheckpoint = { snapshot, _ -> seen.add(snapshot) }
        driver.apply(Edit.Insert(2, "c"))
        assertEquals(1, seen.size)
        assertEquals("ab", seen[0].data.text)
    }
}
