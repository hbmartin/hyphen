package com.denser.hyphen.field

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.text.TextRange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A table drawn as a grid, in the real text field: the caret steps over it, a button shows
 * its source, and two more page a table that is wider than the page.
 */
class TableGridFieldTest {

    // "above" is 0..5, the empty line is at 6, the table is 7..36, the empty line under it is at 37.
    private val note = "above\n\n| a | b |\n| - | - |\n| 1 | 2 |\n\nbelow\n"

    private val wide = "| Year | Jan | Feb | Mar | Apr | May | Jun | Jul | Aug | Sep | Oct | Nov | Dec |\n" +
        "| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |\n" +
        "| 2025 | 1,000 | 2,000 | 3,000 | 4,000 | 5,000 | 6,000 | 7,000 | 8,000 | 9,000 | 10,000 | 11,000 | 12,000 |\n"

    private val source = "Edit table source"
    private val next = "Next columns"
    private val previous = "Previous columns"

    @Test
    fun theArrowKeysStepOverATable() = withField(note) {
        assertTrue(select(6))
        press(Key.DirectionDown)
        assertEquals(TextRange(37), state.selection, "down from the line over it")
        press(Key.DirectionUp)
        assertEquals(TextRange(6), state.selection, "up from the line under it")
        press(Key.DirectionRight)
        assertEquals(TextRange(37), state.selection, "right from the end of the line over it")
        press(Key.DirectionLeft)
        assertEquals(TextRange(6), state.selection, "left from the start of the line under it")
        assertEquals(1, buttons(source), "the table is a grid all the while")
        assertEquals(note, state.toMarkdown())
    }

    @Test
    fun aClickOnAGridMovesNoCaret() = withField(note) {
        assertTrue(select(2))
        val button = buttonPlace(source)
        clickAt(12f, button.y + 4f)
        assertEquals(TextRange(2), state.selection, "on the header")
        clickAt(12f, button.y + 40f)
        assertEquals(TextRange(2), state.selection, "on a row")
        clickAt(FieldSession.WIDTH - 12f, button.y + 40f)
        assertEquals(TextRange(2), state.selection, "beside the grid, on a line of the table")
        assertEquals(1, buttons(source))
        clickAt(12f, 4f)
        assertTrue(state.selection.collapsed && state.selection.start <= 5, "a click on the line over it does")
    }

    @Test
    fun theFieldDoesNotPutACaretIntoAGrid() = withField(note) {
        assertFalse(select(20), "a caret inside the table")
        assertFalse(select(18, 22), "a selection inside the table")
        assertTrue(select(2, 20), "a selection that reaches into it")
        assertEquals(0, buttons(source), "which shows its source")
    }

    @Test
    fun theButtonShowsTheSourceAndTheCaretMovesInItUntilItLeaves() = withField(note) {
        assertTrue(select(2))
        assertEquals(1, buttons(source))
        tapButton(source)
        assertEquals(TextRange(7), state.selection, "the caret is at the start of the table")
        assertTrue(state.isFocused)
        assertEquals(0, buttons(source), "the grid is gone while its source is shown")

        press(Key.DirectionDown)
        assertEquals(TextRange(17), state.selection, "inside, the caret moves line by line")
        press(Key.DirectionRight)
        press(Key.DirectionRight)
        type("-")
        assertEquals("above\n\n| a | b |\n| -- | - |\n| 1 | 2 |\n\nbelow\n", state.toMarkdown(), "and the source is edited")
        assertEquals(0, buttons(source))

        repeat(3) { press(Key.DirectionDown) }
        assertEquals(1, buttons(source), "below the table it is a grid again")
        assertEquals(2, state.tables.single().table.columnCount)
    }

    @Test
    fun aTableThatStopsBeingOneIsPlainTextAgain() = withField(note) {
        tapButton(source)
        // The row of dashes goes: the lines are no table without it.
        assertTrue(select(17, 27))
        press(Key.Backspace)
        assertEquals("above\n\n| a | b |\n| 1 | 2 |\n\nbelow\n", state.toMarkdown())
        assertTrue(state.tables.isEmpty())
        assertTrue(select(2))
        assertEquals(0, buttons(source))
        assertTrue(select(12), "and the caret goes into its lines like into any others")
    }

    @Test
    fun aWideTableIsPagedByColumn() = withField(wide) {
        assertEquals(1, buttons(next))
        assertEquals(0, buttons(previous), "the first columns are shown first")
        var pages = 1
        while (buttons(next) == 1) {
            tapButton(next)
            pages++
            assertEquals(1, buttons(previous))
            assertTrue(pages < 14, "every tap shows at least one more column")
        }
        assertTrue(pages > 1)
        var back = 1
        while (buttons(previous) == 1) {
            tapButton(previous)
            back++
        }
        assertEquals(pages, back, "back is as many pages as on")
        assertEquals(1, buttons(source))
        assertEquals(wide, state.toMarkdown(), "paging changes nothing in the note")
    }

    @Test
    fun aTableThatFitsHasNoPagingButtons() = withField(note) {
        assertEquals(0, buttons(next))
        assertEquals(0, buttons(previous))
    }

    @Test
    fun withoutTheFocusEveryTableIsAGrid() = withField(note) {
        tapButton(source)
        assertEquals(0, buttons(source))
        loseFocus()
        assertEquals(1, buttons(source), "the caret is still in the table, and nothing shows it")
    }

    @Test
    fun withGridsTurnedOffATableIsSourceAndTheCaretGoesAnywhere() = withField(note, tableGrids = false) {
        assertEquals(0, buttons(source))
        assertTrue(select(20))
        press(Key.DirectionDown)
        assertEquals(TextRange(30), state.selection)
    }

    @Test
    fun eachTableHasItsOwnGrid() = withField("$note\n$wide") {
        assertEquals(2, buttons(source))
        assertEquals(1, buttons(next))
        tapButton(source, index = 1)
        assertEquals(1, buttons(source), "only the second table shows its source")
        assertEquals(0, buttons(next))
        assertEquals(state.tables[1].start, state.selection.start)
    }
}
