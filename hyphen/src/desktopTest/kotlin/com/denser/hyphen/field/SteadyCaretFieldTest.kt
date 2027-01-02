package com.denser.hyphen.field

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The cursor that does not blink, and the checkbox that is not animated: what an e-ink
 * screen turns on so that the screen changes only when the note does.
 */
class SteadyCaretFieldTest {

    private val note = "# Title\n\nSome *styled* text with `code` and a [link](https://example.com).\n\n- one\n- [ ] task\n\nlast line"

    /** The smallest box holding every pixel that differs between [a] and [b], or null. */
    private fun changed(a: IntArray, b: IntArray): IntArray? {
        var minX = Int.MAX_VALUE
        var maxX = -1
        var minY = Int.MAX_VALUE
        var maxY = -1
        for (i in a.indices) {
            if (a[i] != b[i]) {
                val x = i % FieldSession.WIDTH
                val y = i / FieldSession.WIDTH
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
        }
        return if (maxX < 0) null else intArrayOf(minX, minY, maxX, maxY)
    }

    /** The picture of the field with the caret at each of [offsets], frames stepped by hand. */
    private fun pictures(kind: FieldKind, offsets: List<Int>): List<IntArray> = withField(note, kind) {
        manualFrames()
        offsets.map { offset ->
            assertTrue(select(offset), "the caret goes to $offset")
            // A blinking cursor is shown again whenever the caret moves; two frames draw it.
            nextFrame()
            nextFrame()
            pixels()
        }
    }

    @Test
    fun theSteadyCursorStandsWhereTheBlinkingOneDoes() {
        val text = withField(note) { state.text }
        val offsets = listOf(
            0, 3, text.indexOf("Title") + 5,
            text.indexOf("Some"), text.indexOf("styled") + 2, text.indexOf("code") + 4, text.indexOf("link") + 1,
            text.indexOf("one") + 3, text.indexOf("task"), text.indexOf("task") + 4,
            text.indexOf("last"), text.length,
        )
        val none = pictures(FieldKind.HyphenNoCaret, offsets)
        val blinking = pictures(FieldKind.Hyphen, offsets)
        val steady = pictures(FieldKind.HyphenSteadyCaret, offsets)
        for (i in offsets.indices) {
            val own = assertNotNull(changed(none[i], blinking[i]), "the field draws its cursor at ${offsets[i]}")
            val ours = assertNotNull(changed(none[i], steady[i]), "the steady cursor is drawn at ${offsets[i]}")
            // The bar is two pixels wide on whole pixels; the field's own is as wide as its
            // platform makes it. Both start at the same place and are as tall.
            assertTrue(kotlin.math.abs(own[0] - ours[0]) <= 1, "left edge at ${offsets[i]}: ${own.toList()} against ${ours.toList()}")
            assertTrue(kotlin.math.abs(own[1] - ours[1]) <= 1, "top at ${offsets[i]}: ${own.toList()} against ${ours.toList()}")
            assertTrue(kotlin.math.abs(own[3] - ours[3]) <= 1, "bottom at ${offsets[i]}: ${own.toList()} against ${ours.toList()}")
            assertEquals(2, ours[2] - ours[0] + 1, "two pixels wide at ${offsets[i]}")
        }
    }

    @Test
    fun theSteadyCursorIsABarAsTallAsItsLine() {
        val text = withField(note) { state.text }
        val offsets = listOf(3, text.indexOf("Some"))
        val none = pictures(FieldKind.HyphenNoCaret, offsets)
        val steady = pictures(FieldKind.HyphenSteadyCaret, offsets)
        val inHeading = assertNotNull(changed(none[0], steady[0]))
        val inText = assertNotNull(changed(none[1], steady[1]))
        assertEquals(2, inHeading[2] - inHeading[0] + 1, "two pixels wide")
        assertEquals(2, inText[2] - inText[0] + 1, "two pixels wide")
        val headingHeight = inHeading[3] - inHeading[1] + 1
        val textHeight = inText[3] - inText[1] + 1
        assertTrue(textHeight >= 14, "as tall as a line of text: $textHeight")
        assertTrue(headingHeight > textHeight, "taller in a heading: $headingHeight against $textHeight")
    }

    @Test
    fun noSteadyCursorIsDrawnForASelectionOrWithoutFocus() {
        val text = withField(note) { state.text }
        val at = text.indexOf("Some")
        // A selection is shown by its own highlight, which both fields draw alike.
        val selectedNoCaret = withField(note, FieldKind.HyphenNoCaret) {
            manualFrames(); select(at, at + 4); nextFrame(); nextFrame(); pixels()
        }
        val selectedSteady = withField(note, FieldKind.HyphenSteadyCaret) {
            manualFrames(); select(at, at + 4); nextFrame(); nextFrame(); pixels()
        }
        assertNull(changed(selectedNoCaret, selectedSteady), "a selection has no cursor bar")

        val (focused, unfocused) = withField(note, FieldKind.HyphenSteadyCaret) {
            manualFrames()
            select(at)
            nextFrame(); nextFrame()
            val with = pixels()
            loseFocus()
            nextFrame(); nextFrame()
            with to pixels()
        }
        val bar = assertNotNull(changed(focused, unfocused), "the bar goes when the focus does")
        assertEquals(2, bar[2] - bar[0] + 1)
    }

    @Test
    fun theSteadyCursorFollowsTypingAndScrolling() {
        val long = (1..80).joinToString("\n") { "line $it" }
        val at = long.indexOf("line 3") + 6
        fun run(kind: FieldKind): List<IntArray> = withField(long, kind) {
            manualFrames()
            select(at)
            nextFrame(); nextFrame()
            val placed = pixels()
            type("abc")
            nextFrame(); nextFrame()
            val typed = pixels()
            scrollBy(30f)
            nextFrame(); nextFrame()
            assertEquals(30, scrolled)
            listOf(placed, typed, pixels())
        }
        val none = run(FieldKind.HyphenNoCaret)
        val steady = run(FieldKind.HyphenSteadyCaret)
        val placed = assertNotNull(changed(none[0], steady[0]), "the cursor where it was put")
        val typed = assertNotNull(changed(none[1], steady[1]), "the cursor after typing")
        val scrolled = assertNotNull(changed(none[2], steady[2]), "the cursor after scrolling")
        for (bar in listOf(placed, typed, scrolled)) assertEquals(2, bar[2] - bar[0] + 1, "a bar, and nothing else differs")
        assertTrue(typed[0] > placed[0] + 10, "typing moves it right: ${placed.toList()} to ${typed.toList()}")
        assertEquals(placed[1], typed[1], "on the same line")
        assertEquals(typed[0], scrolled[0], "scrolling does not move it sideways")
        assertEquals(typed[1] - 30, scrolled[1], "scrolling moves it with the text")
    }
}
