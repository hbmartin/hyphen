package com.denser.hyphen.state

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Where a stretch of the text on screen lies in the file that would be saved. The tests
 * of rule 6 go by it to tell which block an edit was in, so its answers are set down
 * here for a few notes: exact at the piece that holds each end, and a range that holds
 * the place inside a piece with markers.
 */
class SavedRangeTest {

    private fun ranges(source: String, vararg places: Pair<Int, Int>): List<IntRange> {
        val state = HyphenTextState(source)
        return places.map { (start, end) ->
            val normal = state.savedRangeOf(start, end)
            assertEquals(normal, state.savedRangeOf(start, end, rewriteAll = true), "$source $start..$end")
            normal
        }
    }

    @Test
    fun plainTextLiesWhereItIs() {
        // Shown as `ab`, an empty line, `cd`.
        val source = "ab\n\n**c**d\n"
        assertEquals(
            listOf(0..0, 0..1, 1..1, 1..2, 2..2, 2..3, 3..3),
            ranges(source, 0 to 0, 0 to 1, 1 to 1, 1 to 2, 2 to 2, 2 to 3, 3 to 3),
        )
    }

    @Test
    fun styledTextTakesItsMarkersWithIt() {
        val source = "ab\n\n**c**d\n"
        // `c` alone is `**c**`; the caret after it stands after the closing stars.
        assertEquals(listOf(4..4, 4..9, 9..9, 9..10), ranges(source, 4 to 4, 4 to 5, 5 to 5, 5 to 6))
    }

    @Test
    fun theEndOfTheTextIsTheLastCharacterOfTheFile() {
        val source = "ab\n\n**c**d\n"
        assertEquals(listOf(10..10, 10..10, 10..10), ranges(source, 6 to 6, 6 to 7, 7 to 7))
        assertEquals(listOf(12..12, 12..12), ranges("# h\n\n*x* y\n\nz", 8 to 8, 9 to 9))
    }

    @Test
    fun aRangeOverSeveralBlocksReachesFromTheFirstToTheLast() {
        assertEquals(listOf(0..10, 1..10), ranges("ab\n\n**c**d\n", 0 to 7, 1 to 6))
        assertEquals(listOf(0..12, 3..11), ranges("# h\n\n*x* y\n\nz", 0 to 9, 1 to 8))
        assertEquals(listOf(0..15, 1..15), ranges("- a\n- **b**\n\nend", 0 to 12, 1 to 11))
    }

    @Test
    fun aHeadingTakesItsHashesWithIt() {
        // Shown as `h`, an empty line, `x y`, an empty line, `z`.
        val source = "# h\n\n*x* y\n\nz"
        assertEquals(listOf(0..0, 0..3, 3..3, 3..4), ranges(source, 0 to 0, 0 to 1, 1 to 1, 1 to 2))
        assertEquals(listOf(5..5, 5..8, 8..8, 8..9, 9..9), ranges(source, 3 to 3, 3 to 4, 4 to 4, 4 to 5, 5 to 5))
    }

    @Test
    fun aListIsOnePieceWithTheMarkersOfItsItems() {
        // Shown as `- a`, `- b`, an empty line, `end`.
        val source = "- a\n- **b**\n\nend"
        assertEquals(listOf(6..6, 6..11, 11..11, 11..12), ranges(source, 6 to 6, 6 to 7, 7 to 7, 7 to 8))
        assertEquals(listOf(13..13, 13..14, 15..15, 15..15), ranges(source, 9 to 9, 9 to 10, 11 to 12, 12 to 12))
    }

    @Test
    fun placesOutsideTheTextAreTakenForItsEnds() {
        val state = HyphenTextState("ab\n\n**c**d\n")
        assertEquals(state.savedRangeOf(0, 7), state.savedRangeOf(-5, 99))
        assertEquals(state.savedRangeOf(7, 7), state.savedRangeOf(50, 60))
    }

    @Test
    fun anEmptyNoteHasOnePlace() {
        assertEquals(0..0, HyphenTextState("").savedRangeOf(0, 0))
    }
}
