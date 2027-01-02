package com.denser.hyphen.state

import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.testing.Edit
import com.denser.hyphen.testing.EditorDriver
import com.denser.hyphen.testing.StyleName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A raw block shows source. When an edit puts styled text under a raw block (three
 * backticks typed above it open a fence that runs to the end of the note), that text has
 * to turn into its source, or the styles are gone from the file: the bold below a fence
 * someone started typing used to be lost for good.
 */
class SwallowedTextTest {

    private val note = "intro\n\n**bold** and [link](http://x.example)\n\n# Head\n"

    private fun typed(source: String, at: Int, text: String): EditorDriver {
        val driver = EditorDriver(source)
        text.forEachIndexed { i, c -> driver.apply(Edit.Insert(at + i, c.toString())) }
        return driver
    }

    private fun styles(state: HyphenTextState): List<MarkupStyle> =
        state.spans.map { it.style }.filterNot { it is MarkupStyle.Passthrough }

    @Test
    fun aFenceTypedAboveStyledTextLeavesTheFileBelowAsItWas() {
        val state = typed(note, 0, "```").state
        assertEquals("```$note", state.toMarkdown())
        assertEquals("```$note", state.text, "under a fence the text is its source")
        assertEquals(emptyList(), styles(state))
        assertEquals(SaveCheck.Matches, state.checkSave())
    }

    @Test
    fun takingTheFenceAwayAgainBringsTheStylesBack() {
        val driver = typed(note, 0, "```")
        driver.apply(Edit.Delete(0, 3))
        val fresh = HyphenTextState(note)
        assertEquals(fresh.text, driver.state.text)
        assertEquals(note, driver.state.toMarkdown())
        assertEquals(
            fresh.spans.map { it.style to (it.start to it.end) },
            driver.state.spans.map { it.style to (it.start to it.end) },
        )
    }

    @Test
    fun closingTheFenceBringsBackTheStylesBelowIt() {
        // ``` above "intro", then ``` on a line of its own after it.
        val driver = typed("intro\n\n**bold** text\n", 0, "```\n")
        assertEquals("```\nintro\n\n**bold** text\n", driver.state.text)
        val afterIntro = "```\nintro\n".length
        "```\n".forEachIndexed { i, c -> driver.apply(Edit.Insert(afterIntro + i, c.toString())) }
        assertEquals("```\nintro\n```\n\nbold text\n", driver.state.text)
        assertEquals(listOf(MarkupStyle.Bold), styles(driver.state))
        assertEquals("```\nintro\n```\n\n**bold** text\n", driver.state.toMarkdown())
    }

    @Test
    fun theFilesOwnMarkersComeBack() {
        val source = "a\n\n__bold__ and _it_ and ~~gone~~\n\nTitle\n=====\n\n* item *x*\n"
        val driver = typed(source, 0, "```")
        assertEquals("```$source", driver.state.text)
        assertEquals("```$source", driver.state.toMarkdown())
        driver.apply(Edit.Delete(0, 3))
        assertEquals(source, driver.state.toMarkdown())
    }

    @Test
    fun deletingTheEndOfAFenceKeepsTheStylesBelowInTheFile() {
        val source = "```\ncode\n```\n\n__bold__ and [link](http://x.example)\n"
        val driver = EditorDriver(source)
        driver.apply(Edit.Delete(9, 12))
        assertEquals("```\ncode\n\n\n__bold__ and [link](http://x.example)\n", driver.state.toMarkdown())
        assertEquals(driver.state.toMarkdown(), driver.state.text)
        "```".forEachIndexed { i, c -> driver.apply(Edit.Insert(9 + i, c.toString())) }
        assertEquals(source, driver.state.toMarkdown())
        assertEquals("```\ncode\n```\n\nbold and link\n", driver.state.text)
    }

    @Test
    fun escapedCharactersGoUnderAFenceAndComeBack() {
        val source = "x\n\n2 \\* 3 \\* 4 and \\# no heading\n"
        val driver = typed(source, 0, "```")
        assertEquals("```$source", driver.state.text)
        driver.apply(Edit.Delete(0, 3))
        assertEquals("x\n\n2 * 3 * 4 and # no heading\n", driver.state.text)
        assertEquals(source, driver.state.toMarkdown())
    }

    @Test
    fun aBackslashTheWriterTypedIsNotAnEscapeWhenAFenceElsewhereIsClosed() {
        // "C:\*" was typed, so its backslash is a backslash; it is not inside the fence.
        val driver = EditorDriver("C:\n\n```\ncode\n")
        driver.apply(Edit.Insert(2, "\\"))
        driver.apply(Edit.Insert(3, "*"))
        assertEquals("C:\\*\n\n```\ncode\n", driver.state.text)
        val end = driver.state.text.length
        "```".forEachIndexed { i, c -> driver.apply(Edit.Insert(end + i, c.toString())) }
        assertEquals("C:\\*\n\n```\ncode\n```", driver.state.text)
    }

    @Test
    fun aListMarkerPutOnAFenceLineLeavesTheFileBelowAsItWas() {
        // The fence is open once its last line is a list item, and the bold line is in it.
        val source = "```\na\n```\n\n- __b__ [c](u)\n"
        for (toggle in listOf("style 6 8 Checkbox", "style 7 7 BulletList", "style 6 8 OrderedList", "style 8 8 Blockquote", "style 0 0 BulletList")) {
            val edit = com.denser.hyphen.testing.EditScript.decode(toggle)
            assertEquals(null, com.denser.hyphen.testing.EditorRules.checkScript(source, listOf(edit)), toggle)
            val driver = EditorDriver(source)
            driver.apply(edit)
            assertTrue(driver.state.toMarkdown().endsWith("\n\n- __b__ [c](u)\n"), "$toggle: ${driver.state.toMarkdown()}")
            assertTrue(driver.state.text.endsWith("\n\n- __b__ [c](u)\n"), "$toggle: shown as source")
            driver.apply(com.denser.hyphen.testing.Edit.Undo)
            assertEquals(source, driver.state.toMarkdown(), toggle)
        }
    }

    @Test
    fun aTableMadeUnderAStyledLineShowsThatLineAsSource() {
        val driver = EditorDriver("| **a** | b |\n")
        assertEquals("| a | b |\n", driver.state.text)
        "|---|---|".forEach { c -> driver.apply(Edit.Insert(driver.state.text.length, c.toString())) }
        assertEquals("| **a** | b |\n|---|---|", driver.state.text)
        assertEquals("| **a** | b |\n|---|---|", driver.state.toMarkdown())
        assertEquals(emptyList(), styles(driver.state))
    }

    @Test
    fun theCaretStaysWhereTheWriterIsTyping() {
        // The table marker is typed below the styled line, so text above the caret grows.
        val driver = EditorDriver("| **a** | b |\n")
        "|---|---|".forEach { c -> driver.apply(Edit.Insert(driver.state.text.length, c.toString())) }
        assertEquals(driver.state.text.length, driver.state.selection.start)
        // The fence is typed above the styled text, so the caret does not move with it.
        val fenced = typed(note, 0, "```")
        assertEquals(3, fenced.state.selection.start)
    }

    @Test
    fun aPendingStyleIsNotTypedIntoRawText() {
        val driver = EditorDriver("```\ncode\n```\n")
        driver.state.textFieldState.edit { selection = androidx.compose.ui.text.TextRange(6) }
        driver.state.toggleStyle(MarkupStyle.Bold)
        driver.apply(Edit.Insert(6, "x"))
        assertEquals("```\ncoxde\n```\n", driver.state.text)
        assertEquals("```\ncoxde\n```\n", driver.state.toMarkdown())
    }

    @Test
    fun undoGivesBackTheStyledText() {
        val driver = typed(note, 0, "```")
        assertEquals(emptyList(), styles(driver.state))
        driver.apply(Edit.Undo)
        assertTrue(styles(driver.state).contains(MarkupStyle.Bold), "the bold is back: ${driver.state.spans}")
        assertTrue(driver.state.toMarkdown().endsWith(note), driver.state.toMarkdown())
        assertTrue(!driver.state.text.startsWith("```"), driver.state.text)
    }

    @Test
    fun boldAroundAnImageIsNotTouched() {
        val source = "**see ![pic](p.png) here**\n"
        val driver = EditorDriver(source)
        driver.apply(Edit.Insert(0, "x"))
        assertEquals("x$source", driver.state.toMarkdown())
        assertTrue(styles(driver.state).contains(MarkupStyle.Bold))
    }

    // ---- other re-reads of the whole text ------------------------------------------------

    @Test
    fun aListMadeOfFenceLinesReadsTheMarkersThatComeOut() {
        // "# o" was text inside the fence. As a list item of its own it is a heading.
        val driver = EditorDriver("```\n# o")
        driver.apply(Edit.ToggleStyle(1, 5, StyleName.BulletList))
        val saved = driver.state.toMarkdown()
        val fresh = HyphenTextState(saved)
        assertEquals(fresh.text, driver.state.text)
        assertEquals(saved, fresh.toMarkdown())
        assertEquals(SaveCheck.Matches, driver.state.checkSave())
    }

    @Test
    fun clearingStylesLeavesABareAddressWhole() {
        val source = "see http://example.com/page now\n"
        val driver = EditorDriver(source)
        driver.apply(Edit.ClearStyles(4, 11))
        assertEquals(source, driver.state.toMarkdown())
        assertEquals(1, driver.state.spans.count { it.style is MarkupStyle.Link })
        driver.apply(Edit.ClearStyles(0, source.length - 1))
        assertEquals(source, driver.state.toMarkdown())
        assertEquals(SaveCheck.Matches, driver.state.checkSave())
    }

    @Test
    fun clearingStylesStillCutsALinkThatWasWritten() {
        val driver = EditorDriver("[some text](http://example.com)\n")
        driver.apply(Edit.ClearStyles(0, 5))
        assertEquals("some [text](http://example.com)\n", driver.state.toMarkdown())
    }

    // ---- source that is not on screen can end the block it is written into ---------------

    /** The editor shows what a fresh editor shows for the file it would save. */
    private fun assertReopensAsShown(state: HyphenTextState) {
        val fresh = HyphenTextState(state.toMarkdown())
        assertEquals(fresh.text, state.text)
        assertEquals(fresh.toMarkdown(), state.toMarkdown())
        assertEquals(SaveCheck.Matches, state.checkSave())
    }

    private val titled = "Intro\n\n[docs](https://example.com \"About -->\")\n**bold**\n"

    @Test
    fun aLinkTitleThatEndsTheCommentTypedAboveItEndsIt() {
        val driver = EditorDriver(titled)
        driver.apply(Edit.Insert(0, "<!--\n"))
        val state = driver.state
        assertEquals("<!--\n$titled", state.toMarkdown())
        // The comment runs to the line whose title holds "-->". The line after it is
        // Markdown again: bold text, not the source of bold text.
        assertEquals("<!--\nIntro\n\n[docs](https://example.com \"About -->\")\nbold\n", state.text)
        assertEquals(listOf<MarkupStyle>(MarkupStyle.Bold), styles(state))
        assertReopensAsShown(state)
    }

    @Test
    fun theSameWhenTheCommentIsTypedKeyByKey() {
        val state = typed(titled, 0, "<!--").state
        assertEquals("<!--$titled", state.toMarkdown())
        assertTrue(state.text.endsWith("\nbold\n"), state.text)
        assertReopensAsShown(state)
    }

    @Test
    fun takingTheCommentAwayAgainBringsTheLinkBack() {
        val driver = EditorDriver(titled)
        driver.apply(Edit.Insert(0, "<!--\n"))
        driver.apply(Edit.Delete(0, 5))
        assertEquals(HyphenTextState(titled).text, driver.state.text)
        assertEquals(titled, driver.state.toMarkdown())
        assertReopensAsShown(driver.state)
    }

    @Test
    fun aTitleWithoutTheEndOfTheCommentLeavesEverythingInside() {
        val source = "Intro\n\n[docs](https://example.com \"About\")\n**bold**\n"
        val driver = EditorDriver(source)
        driver.apply(Edit.Insert(0, "<!--\n"))
        assertEquals("<!--\n$source", driver.state.text, "all of it is the comment's source")
        assertEquals(emptyList(), styles(driver.state))
        assertReopensAsShown(driver.state)
    }

    // ---- lines put in above styled text ---------------------------------------------------

    @Test
    fun aFencePastedRightAboveBoldTextIsAFence() {
        val driver = EditorDriver("**b** x\n\ntext\n")
        driver.apply(Edit.Insert(0, "```\n"))
        assertEquals("```\n**b** x\n\ntext\n", driver.state.text)
        assertEquals(emptyList(), styles(driver.state))
        assertReopensAsShown(driver.state)
    }

    @Test
    fun aFencePastedRightAboveAHeadingIsAFence() {
        val driver = EditorDriver("## Title\n\ntext\n")
        driver.apply(Edit.Insert(0, "```\n"))
        assertEquals("```\n## Title\n\ntext\n", driver.state.text)
        assertEquals(emptyList(), styles(driver.state))
        assertReopensAsShown(driver.state)
    }

    @Test
    fun aWholeCodeBlockPastedAboveAHeadingLeavesTheHeading() {
        val driver = EditorDriver("## Title\n\ntext\n")
        driver.apply(Edit.Insert(0, "```\ncode\n```\n"))
        assertEquals("```\ncode\n```\n## Title\n\ntext\n", driver.state.toMarkdown())
        assertEquals(listOf<MarkupStyle>(MarkupStyle.H2), styles(driver.state))
        assertReopensAsShown(driver.state)
    }

    @Test
    fun listItemsPastedBeforeBoldTextAreListItems() {
        val driver = EditorDriver("**b** x\n")
        driver.apply(Edit.Insert(0, "- a\n- "))
        assertEquals("- a\n- **b** x\n", driver.state.toMarkdown())
        assertEquals(2, driver.state.spans.count { it.style is MarkupStyle.BulletList })
        assertReopensAsShown(driver.state)
    }

    @Test
    fun aMarkerTypedAtTheStartOfAHeadingIsHeadingText() {
        // A heading is its whole line: what is typed at its start is part of it.
        val driver = EditorDriver("### Title\n")
        driver.apply(Edit.Insert(0, "# "))
        assertEquals("### # Title\n", driver.state.toMarkdown())
        assertEquals("# Title\n", driver.state.text)
        assertReopensAsShown(driver.state)
    }

    // ---- a raw stretch cut in two inside a heading -----------------------------------------

    @Test
    fun enterInsideAFootnoteMarkInAHeadingWritesNoHashesIntoTheText() {
        val driver = EditorDriver("## see [^1] end\n\n[^1]: note\n")
        driver.apply(Edit.Enter(6))
        assertEquals("see [^\n1] end\n\n[^1]: note\n", driver.state.text)
        assertEquals("## see [^\n## 1] end\n\n[^1]: note\n", driver.state.toMarkdown())
        assertReopensAsShown(driver.state)
    }

    @Test
    fun aFenceTypedAboveAHeadingStillTakesTheWholeHeading() {
        val state = typed("para\n## Title\n\ntext\n", 0, "```").state
        assertEquals("```para\n## Title\n\ntext\n", state.text)
        assertEquals(emptyList(), styles(state))
        assertReopensAsShown(state)
    }
}
