package com.denser.hyphen.ui

import androidx.compose.ui.text.TextRange
import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.ui.internal.VisualEditCache
import com.denser.hyphen.ui.internal.VisualTransform
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/** The visual edits of a text are worked out once and kept until the text or its styles change. */
class VisualEditCacheTest {

    private fun VisualEditCache.show(state: HyphenTextState, bullet: Char? = null) =
        update(state.textFieldState.text, state.spans, state.spansVersion, bullet)

    @Test
    fun theEditsAreThoseTheTextAndStylesAskFor() {
        val state = HyphenTextState("# Head\n\n- item \n- [ ] todo\n> quote")
        val cache = VisualEditCache()

        cache.show(state, bullet = '•')

        assertEquals(VisualTransform.buildEdits(state.text, state.spans, '•'), cache.edits)
        for (offset in 0..state.text.length) {
            assertEquals(VisualTransform.VisualOffsetIndex(cache.edits).toVisual(offset), cache.index.toVisual(offset))
        }
        assertEquals(1, cache.builds)
    }

    @Test
    fun aMoveOfTheCaretAsksForNothingNew() {
        val state = HyphenTextState("- one\n- two\n")
        val cache = VisualEditCache()
        cache.show(state)
        val edits = cache.edits
        val index = cache.index

        state.textFieldState.edit { selection = TextRange(3) }
        cache.show(state)
        state.textFieldState.edit { selection = TextRange(1, 4) }
        cache.show(state)

        assertEquals(1, cache.builds)
        assertSame(edits, cache.edits)
        assertSame(index, cache.index)
    }

    @Test
    fun aChangeOfTheTextIsWorkedOutAgain() {
        val state = HyphenTextState("- one \n- two\n")
        val cache = VisualEditCache()
        cache.show(state)

        // The same length and the same styles, other characters.
        state.textFieldState.edit { replace(2, 5, "eno") }
        cache.show(state)

        assertEquals(2, cache.builds)
        assertEquals(VisualTransform.buildEdits(state.text, state.spans, null), cache.edits)
    }

    @Test
    fun aChangeOfTheStylesIsWorkedOutAgain() {
        val state = HyphenTextState("one\ntwo\n")
        val cache = VisualEditCache()
        cache.show(state)

        state.textFieldState.edit { selection = TextRange(0) }
        state.toggleStyle(MarkupStyle.Blockquote)
        cache.show(state)

        assertEquals(2, cache.builds)
        assertEquals(VisualTransform.buildEdits(state.text, state.spans, null), cache.edits)
    }

    @Test
    fun anotherBulletIsWorkedOutAgain() {
        val state = HyphenTextState("- one\n")
        val cache = VisualEditCache()

        cache.show(state, bullet = null)
        cache.show(state, bullet = '•')
        cache.show(state, bullet = '•')
        cache.show(state, bullet = null)

        assertEquals(3, cache.builds)
        assertEquals(VisualTransform.buildEdits(state.text, state.spans, null), cache.edits)
    }

    @Test
    fun anEmptyTextHasNoEdits() {
        val cache = VisualEditCache()
        assertEquals(emptyList(), cache.edits)
        assertEquals(7, cache.index.toVisual(7))

        cache.show(HyphenTextState(""))

        assertEquals(emptyList(), cache.edits)
        assertEquals(1, cache.builds)
    }
}
