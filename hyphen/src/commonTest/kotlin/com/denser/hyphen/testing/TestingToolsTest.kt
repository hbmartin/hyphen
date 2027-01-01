package com.denser.hyphen.testing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Checks the measuring tools themselves, so a green rule check means something. */
class TestingToolsTest {

    @Test
    fun editScriptsSurviveTheirTextForm() {
        val script = listOf(
            Edit.Insert(3, "a \"quoted\" \\ line\nwith\ttab, caf\u00e9, \u0000 and \uD83D\uDE00"),
            Edit.Delete(1, 4),
            Edit.Replace(0, 2, "**"),
            Edit.ImeReplace(2, 5, "teh"),
            Edit.Backspace(7),
            Edit.Enter(2),
            Edit.Tab(1),
            Edit.Tab(1, shift = true),
            Edit.ToggleStyle(0, 5, StyleName.Bold),
            Edit.ToggleStyle(0, 0, StyleName.OrderedList),
            Edit.ToggleCheckbox(4),
            Edit.ClearStyles(0, 9),
            Edit.ToggleCodeBlock(0, 3),
            Edit.Select(2, 5),
            Edit.Undo,
            Edit.Redo,
        )
        val text = EditScript.encode(script)
        assertTrue(text.all { it == '\n' || it.code in 0x20..0x7E }, "script text must be printable ASCII")
        assertEquals(script, EditScript.decodeScript(text))
    }

    @Test
    fun blocksAreSplitAtBlankLinesOnly() {
        val markdown = "# Title\nintro\n\n- one\n- two\n\n> quote\n\n```\ncode\n\nmore\n```\n\n| a |\n|---|\n| 1 |\n"
        val blocks = BlockSegmenter.blocks(markdown).map { markdown.substring(it.first, it.last + 1) }
        assertEquals(
            listOf("# Title\nintro", "- one\n- two", "> quote", "```\ncode\n\nmore\n```", "| a |\n|---|\n| 1 |"),
            blocks,
        )
    }

    @Test
    fun allowedWindowCoversTheTouchedBlockAndItsGaps() {
        val markdown = "one\n\ntwo\n\nthree"
        // An edit inside "two" may change from the end of "one" to the start of "three".
        assertEquals(BlockSegmenter.Window(3, 10), BlockSegmenter.allowedWindow(markdown, 6, 6))
        // An edit spanning "one" and "two" may change both.
        assertEquals(BlockSegmenter.Window(0, 10), BlockSegmenter.allowedWindow(markdown, 2, 6))
    }

    @Test
    fun aPlainEditScriptPassesEveryRule() {
        val violation = EditorRules.checkScript(
            source = "first paragraph\n\nsecond paragraph\n",
            script = listOf(
                Edit.Insert(5, " new"),
                Edit.Backspace(3),
                Edit.Replace(0, 2, "Fi"),
                Edit.Enter(6),
                Edit.Undo,
                Edit.Redo,
            ),
        )
        assertNull(violation, violation.toString())
    }

    @Test
    fun aStaleRawBlockIsReported() {
        // Built by hand: the stored Markdown of a raw block disagrees with the screen.
        val driver = EditorDriver("```\ncode\n```")
        assertNull(EditorRules.staleRawBlock(driver.state))
        driver.state.textFieldState.edit { replace(4, 8, "edit") }
        assertNotNull(EditorRules.staleRawBlock(driver.state))
    }

    @Test
    fun openAndSaveReportsWhatChanged() {
        val same = EditorRules.checkOpenSave("plain text\n")
        assertTrue(same.identical && same.stable && same.brokenRules().isEmpty())

        // What a changed save and an unstable second save are reported as.
        val changed = OpenSaveResult("__bold__\n", null, null, saved = "**bold**\n", resaved = "**bold**\n")
        assertEquals(listOf(Rule.OpenSaveIdentical), changed.brokenRules())
        val unstable = OpenSaveResult("a\n", null, null, saved = "a\n", resaved = "b\n")
        assertEquals(listOf(Rule.SaveReopenSaveStable), unstable.brokenRules())
        val crashed = OpenSaveResult("a\n", IllegalStateException("x"), "open", null, null)
        assertEquals(listOf(Rule.NoThrow), crashed.brokenRules())
    }
}
