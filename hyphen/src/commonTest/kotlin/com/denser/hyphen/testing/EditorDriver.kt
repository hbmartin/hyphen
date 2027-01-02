package com.denser.hyphen.testing

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.text.TextRange
import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.ui.internal.handleEditorKey
import com.denser.hyphen.ui.internal.processMarkdownInput

/**
 * Drives a [HyphenTextState] the way the text field does, with no screen.
 *
 * Text changes go through [processMarkdownInput], the same function the editor's input
 * filter calls, and keys go through [handleEditorKey]. Caret moves go through the input
 * filter too, because the real field runs its filter on every selection change.
 *
 * What this cannot reproduce is the text field itself. In particular it can put the caret
 * inside a marker the field draws as one glyph, where a user cannot. A finding made here
 * is replayed in the real field (`RealFieldReplayTest`) before it is called user-facing.
 */
class EditorDriver(val state: HyphenTextState) {
    constructor(source: String) : this(HyphenTextState(source))

    init {
        state.isFocused = true
    }

    /** Length of the text on screen. */
    val length: Int get() = state.textFieldState.text.length

    /** Maps any integer to a valid caret position. */
    fun position(raw: Int): Int {
        val len = length
        return if (raw in 0..len) raw else raw.mod(len + 1)
    }

    /** The range of on-screen text the edit acts on, before it runs. */
    fun targetRange(edit: Edit): IntRange? = when (edit) {
        is Edit.Insert -> position(edit.at).let { it..it }
        is Edit.Delete -> ordered(edit.start, edit.end)
        is Edit.Replace -> ordered(edit.start, edit.end)
        is Edit.ImeReplace -> ordered(edit.start, edit.end)
        is Edit.Backspace -> position(edit.at).let { maxOf(0, it - 1)..it }
        is Edit.Enter -> position(edit.at).let { it..it }
        is Edit.Tab -> position(edit.at).let { it..it }
        is Edit.ToggleStyle -> ordered(edit.start, edit.end)
        is Edit.ToggleCheckbox -> position(edit.at).let { it..it }
        is Edit.ClearStyles -> ordered(edit.start, edit.end)
        is Edit.ToggleCodeBlock -> ordered(edit.start, edit.end)
        is Edit.Select, Edit.Undo, Edit.Redo -> null
    }

    fun apply(edit: Edit) {
        when (edit) {
            is Edit.Insert -> {
                val at = position(edit.at)
                select(at)
                change(at, at, edit.text)
            }
            is Edit.Delete -> {
                val range = ordered(edit.start, edit.end)
                select(range.first, range.last)
                change(range.first, range.last, "")
            }
            is Edit.Replace -> {
                val range = ordered(edit.start, edit.end)
                select(range.first, range.last)
                change(range.first, range.last, edit.text)
            }
            is Edit.ImeReplace -> {
                val range = ordered(edit.start, edit.end)
                select(range.last)
                change(range.first, range.last, edit.text)
            }
            is Edit.Backspace -> {
                val at = position(edit.at)
                select(at)
                if (at > 0) {
                    val text = state.textFieldState.text
                    // A real Backspace removes a whole code point.
                    val from = if (at >= 2 && text[at - 1].isLowSurrogate() && text[at - 2].isHighSurrogate()) at - 2 else at - 1
                    change(from, at, "")
                }
            }
            is Edit.Enter -> {
                select(position(edit.at))
                key(Key.Enter)
            }
            is Edit.Tab -> {
                select(position(edit.at))
                key(Key.Tab, shift = edit.shift)
            }
            is Edit.ToggleStyle -> {
                val range = ordered(edit.start, edit.end)
                select(range.first, range.last)
                state.toggleStyle(edit.style.style)
            }
            is Edit.ToggleCheckbox -> {
                select(position(edit.at))
                key(Key.Enter, primary = true)
            }
            is Edit.ClearStyles -> {
                val range = ordered(edit.start, edit.end)
                select(range.first, range.last)
                state.clearAllStyles()
            }
            is Edit.ToggleCodeBlock -> {
                val range = ordered(edit.start, edit.end)
                select(range.first, range.last)
                state.toggleCodeBlock()
            }
            is Edit.Select -> {
                val range = ordered(edit.start, edit.end)
                select(range.first, range.last)
            }
            Edit.Undo -> key(Key.Z, primary = true)
            Edit.Redo -> key(Key.Y, primary = true)
        }
        // The editor reports the new selection after every change.
        state.updateSelection(state.selection)
    }

    private fun ordered(a: Int, b: Int): IntRange {
        val first = position(a)
        val second = position(b)
        return minOf(first, second)..maxOf(first, second)
    }

    private fun select(start: Int, end: Int = start) {
        val target = TextRange(start, end)
        // The field skips its filter only when neither text nor selection changed.
        if (state.textFieldState.selection != target) {
            state.textFieldState.edit {
                selection = target
                processMarkdownInput(state, this)
            }
        }
        state.updateSelection(state.selection)
    }

    private fun change(start: Int, end: Int, text: String) {
        state.textFieldState.edit {
            replace(start, end, text)
            selection = TextRange(start + text.length)
            processMarkdownInput(state, this)
        }
    }

    private fun key(key: Key, primary: Boolean = false, shift: Boolean = false) {
        handleEditorKey(
            key = key,
            isPrimaryModifier = primary,
            isShift = shift,
            isAlt = false,
            state = state,
        )
    }
}

/** A file and the edits applied to it: the unit every random test and saved failure uses. */
data class EditorCase(val source: String, val script: List<Edit>) {

    /**
     * The same script with every position written as the offset it actually lands on, so
     * a saved failure reads as what happened. Stops at the first edit that throws.
     */
    fun resolved(): EditorCase {
        val driver = try {
            EditorDriver(source)
        } catch (t: Throwable) {
            return this
        }
        val out = mutableListOf<Edit>()
        for (edit in script) {
            val resolvedEdit: Edit = when (edit) {
                is Edit.Insert -> edit.copy(at = driver.position(edit.at))
                is Edit.Delete -> driver.targetRange(edit)!!.let { edit.copy(start = it.first, end = it.last) }
                is Edit.Replace -> driver.targetRange(edit)!!.let { edit.copy(start = it.first, end = it.last) }
                is Edit.ImeReplace -> driver.targetRange(edit)!!.let { edit.copy(start = it.first, end = it.last) }
                is Edit.Backspace -> edit.copy(at = driver.position(edit.at))
                is Edit.Enter -> edit.copy(at = driver.position(edit.at))
                is Edit.Tab -> edit.copy(at = driver.position(edit.at))
                is Edit.ToggleStyle -> driver.targetRange(edit)!!.let { edit.copy(start = it.first, end = it.last) }
                is Edit.ToggleCheckbox -> edit.copy(at = driver.position(edit.at))
                is Edit.ClearStyles -> driver.targetRange(edit)!!.let { edit.copy(start = it.first, end = it.last) }
                is Edit.ToggleCodeBlock -> driver.targetRange(edit)!!.let { edit.copy(start = it.first, end = it.last) }
                is Edit.Select -> edit.copy(start = driver.position(edit.start), end = driver.position(edit.end))
                    .let { Edit.Select(minOf(it.start, it.end), maxOf(it.start, it.end)) }
                Edit.Undo, Edit.Redo -> edit
            }
            out += resolvedEdit
            try {
                driver.apply(edit)
            } catch (t: Throwable) {
                out += script.drop(out.size)
                break
            }
        }
        return EditorCase(source, out)
    }
}
