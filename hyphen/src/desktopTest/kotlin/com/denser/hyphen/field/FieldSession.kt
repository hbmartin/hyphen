package com.denser.hyphen.field

import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import com.denser.hyphen.ui.style.HyphenStyleConfig
import com.denser.hyphen.ui.style.TableStyle
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.testing.Edit
import com.denser.hyphen.ui.HyphenBasicTextEditor
import com.denser.hyphen.ui.pageDown
import com.denser.hyphen.ui.pageUp

/**
 * The real text field, drawn off screen at the size of a small e-ink page.
 *
 * Edits go in the way a user's would: the caret is placed through the field's own
 * selection action, text arrives as typed text, and Enter, Backspace, Tab and the
 * shortcuts arrive as key presses. Toolbar actions call the same state functions a
 * toolbar button calls.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
class FieldSession internal constructor(
    private val test: DesktopComposeUiTest,
    val state: HyphenTextState,
    /** The text the mounted field holds: the editor's, or the bare field's. */
    val mounted: TextFieldState,
    private val scroll: ScrollState,
    private val layouts: () -> TextLayoutResult?,
) {
    /** How far down the field is scrolled, in pixels. */
    val scrolled: Int get() = scroll.value

    /** The height of the field on screen, in pixels. */
    val viewport: Int get() = scroll.viewportSize

    /** The layout of the text as the field last drew it. */
    fun layout(): TextLayoutResult? = layouts()

    /** Turns to the next page, as a page key does. */
    fun pageDown() {
        test.runOnUiThread { kotlinx.coroutines.runBlocking { scroll.pageDown(layouts()) } }
        idle()
    }

    /** Turns to the page before. */
    fun pageUp() {
        test.runOnUiThread { kotlinx.coroutines.runBlocking { scroll.pageUp(layouts()) } }
        idle()
    }

    /** Scrolls the field down by [pixels], as a drag does. */
    fun scrollBy(pixels: Float) {
        test.runOnUiThread { scroll.dispatchRawDelta(pixels) }
        idle()
    }

    private val node: SemanticsNodeInteraction get() = test.onNodeWithTag(TAG)
    private val primary: Key = if (System.getProperty("os.name").orEmpty().startsWith("Mac")) Key.MetaLeft else Key.CtrlLeft

    fun idle() = test.waitForIdle()

    /** Places the caret or selection. Returns false when the field will not put it there. */
    fun select(start: Int, end: Int = start): Boolean {
        node.performTextInputSelection(TextRange(start, end))
        idle()
        return mounted.selection == TextRange(start, end)
    }

    fun type(text: String) {
        node.performTextInput(text)
        idle()
    }

    fun press(key: Key, withPrimary: Boolean = false, withShift: Boolean = false) {
        node.performKeyInput {
            when {
                withPrimary -> withKeyDown(primary) { pressKey(key) }
                withShift -> withKeyDown(Key.ShiftLeft) { pressKey(key) }
                else -> pressKey(key)
            }
        }
        idle()
    }

    /**
     * Applies one edit whose positions are already real offsets.
     * Returns false when the caret could not be placed where the edit needs it.
     */
    fun apply(edit: Edit): Boolean {
        when (edit) {
            is Edit.Insert -> {
                if (!select(edit.at)) return false
                if (edit.text.isNotEmpty()) type(edit.text)
            }
            is Edit.Delete -> {
                if (!select(edit.start, edit.end)) return false
                if (edit.start != edit.end) press(Key.Backspace)
            }
            // The field has no "replace this range" gesture, so a keyboard's replacement
            // is played as select and type, which reaches the same input filter.
            is Edit.Replace -> if (!replace(edit.start, edit.end, edit.text)) return false
            is Edit.ImeReplace -> if (!replace(edit.start, edit.end, edit.text)) return false
            is Edit.Backspace -> {
                if (!select(edit.at)) return false
                press(Key.Backspace)
            }
            is Edit.Enter -> {
                if (!select(edit.at)) return false
                press(Key.Enter)
            }
            is Edit.Tab -> {
                if (!select(edit.at)) return false
                press(Key.Tab, withShift = edit.shift)
            }
            is Edit.ToggleStyle -> {
                if (!select(edit.start, edit.end)) return false
                onUi { state.toggleStyle(edit.style.style) }
            }
            is Edit.ToggleCheckbox -> {
                if (!select(edit.at)) return false
                press(Key.Enter, withPrimary = true)
            }
            is Edit.ClearStyles -> {
                if (!select(edit.start, edit.end)) return false
                onUi { state.clearAllStyles() }
            }
            is Edit.ToggleCodeBlock -> {
                if (!select(edit.start, edit.end)) return false
                onUi { state.toggleCodeBlock() }
            }
            is Edit.Select -> if (!select(edit.start, edit.end)) return false
            Edit.Undo -> press(Key.Z, withPrimary = true)
            Edit.Redo -> press(Key.Y, withPrimary = true)
        }
        return true
    }

    private fun replace(start: Int, end: Int, text: String): Boolean {
        if (!select(start, end)) return false
        if (text.isNotEmpty()) type(text) else if (start != end) press(Key.Backspace)
        return true
    }

    private fun onUi(action: () -> Unit) {
        test.runOnUiThread(action)
        idle()
    }

    /** Stops time moving by itself, so each frame is stepped by hand. */
    fun manualFrames() {
        test.mainClock.autoAdvance = false
    }

    fun nextFrame() = test.mainClock.advanceTimeByFrame()

    /** The buttons called [label] that are on screen: a table's grid has them. */
    fun buttons(label: String): Int = test.onAllNodesWithContentDescription(label).fetchSemanticsNodes().size

    /** Taps the button called [label], the first one or the one at [index]. */
    fun tapButton(label: String, index: Int = 0) {
        test.onAllNodesWithContentDescription(label)[index].performClick()
        idle()
    }

    /** Moves time on by [millis] while frames are stepped by hand. */
    fun advance(millis: Long) = test.mainClock.advanceTimeBy(millis)

    /** Clicks on the field at [x], [y], measured from its top left corner. */
    fun clickAt(x: Float, y: Float) {
        node.performMouseInput { click(Offset(x, y)) }
        idle()
    }

    /** The top left corner of the button called [label], measured from the field's own. */
    fun buttonPlace(label: String, index: Int = 0): Offset {
        val bounds = test.onAllNodesWithContentDescription(label)[index].fetchSemanticsNode().boundsInRoot
        return Offset(bounds.left, bounds.top)
    }

    /** Takes the focus from the field, as a tap on another field does. */
    fun loseFocus() {
        test.runOnUiThread { state.isFocused = false }
        idle()
    }

    /** The pixels on screen now, one ARGB value each. */
    fun pixels(): IntArray = test.onRoot().captureToImage().toPixelMap().buffer

    companion object {
        const val TAG = "editor"
        const val WIDTH = 600
        const val HEIGHT = 800
    }
}

/** What to mount: the editor, or a bare text field holding the same characters for comparison. */
enum class FieldKind {
    Hyphen,
    HyphenNoCaret,

    /** The editor as an e-ink screen sets it up: the cursor does not blink. */
    HyphenSteadyCaret,

    /** As [HyphenSteadyCaret], with the library's styles for e-ink: a plain checkbox, no animation. */
    HyphenEink,
    PlainTextField,
}

/** Runs [block] against a mounted, focused field. */
@OptIn(ExperimentalTestApi::class)
fun <T> withField(
    source: String,
    kind: FieldKind = FieldKind.Hyphen,
    /**
     * Whether tables are drawn as grids, as the editor does unless told otherwise. A grid
     * keeps the caret out of its table, so a test that puts the caret wherever a script
     * says turns it off: that is the editor after the user has asked for a table's source.
     */
    tableGrids: Boolean = true,
    block: FieldSession.() -> T,
): T {
    var result: Result<T>? = null
    try {
        runDesktopComposeUiTest(width = FieldSession.WIDTH, height = FieldSession.HEIGHT) {
            val state = HyphenTextState(source)
            val plain = TextFieldState(source)
            val scroll = ScrollState(0)
            var layout: TextLayoutResult? = null
            setContent { Field(kind, state, plain, tableGrids, scroll) { layout = it } }
            onNodeWithTag(FieldSession.TAG).requestFocus()
            waitForIdle()
            val session = FieldSession(this, state, if (kind == FieldKind.PlainTextField) plain else state.textFieldState, scroll) { layout }
            result = runCatching { session.block() }
        }
    } catch (t: Throwable) {
        // An exception thrown inside the field is thrown again when the scene closes.
        // If the block already has its answer, that answer stands.
        if (result == null) throw t
    }
    return result!!.getOrThrow()
}

@Composable
private fun Field(
    kind: FieldKind,
    state: HyphenTextState,
    plain: TextFieldState,
    tableGrids: Boolean,
    scroll: ScrollState,
    onLayout: (TextLayoutResult?) -> Unit,
) {
    val config = remember(tableGrids, kind) {
        if (kind == FieldKind.HyphenEink) {
            HyphenStyleConfig.eink { tables = tables.copy(showGrid = tableGrids) }
        } else {
            HyphenStyleConfig(tables = TableStyle(showGrid = tableGrids))
        }
    }
    Box(Modifier.fillMaxSize()) {
        when (kind) {
            FieldKind.HyphenSteadyCaret, FieldKind.HyphenEink -> HyphenBasicTextEditor(
                state = state,
                modifier = Modifier.fillMaxSize().testTag(FieldSession.TAG),
                styleConfig = config,
                cursorBlink = false,
                scrollState = scroll,
                onTextLayout = { onLayout(it()) },
            )
            FieldKind.Hyphen -> HyphenBasicTextEditor(
                state = state,
                modifier = Modifier.fillMaxSize().testTag(FieldSession.TAG),
                styleConfig = config,
                scrollState = scroll,
                onTextLayout = { onLayout(it()) },
            )
            FieldKind.HyphenNoCaret -> HyphenBasicTextEditor(
                state = state,
                modifier = Modifier.fillMaxSize().testTag(FieldSession.TAG),
                styleConfig = config,
                cursorBrush = SolidColor(Color.Unspecified),
                scrollState = scroll,
                onTextLayout = { onLayout(it()) },
            )
            FieldKind.PlainTextField -> BasicTextField(
                state = plain,
                modifier = Modifier.fillMaxSize().testTag(FieldSession.TAG),
                scrollState = scroll,
                onTextLayout = { onLayout(it()) },
            )
        }
    }
}
