package com.denser.hyphen.state

import com.denser.hyphen.markdown.MarkdownProcessor
import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.testing.Edit
import com.denser.hyphen.testing.EditorDriver
import com.denser.hyphen.testing.EditorRules
import com.denser.hyphen.testing.Rule
import com.denser.hyphen.testing.StyleName
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The save guard: a parser failure never stops a file from opening or loses typing, and
 * the editor can check that what it is about to save reads back as what it shows.
 */
class SaveGuardTest {

    /** Stands in for input the parser cannot handle: any text holding [POISON] throws. */
    private fun failOnPoison() {
        MarkdownProcessor.beforeRead = { text ->
            if (text.contains(POISON)) throw IllegalStateException("cannot read $POISON")
        }
    }

    @AfterTest
    fun restoreParser() {
        MarkdownProcessor.beforeRead = null
    }

    // ---- a failed read -------------------------------------------------------------

    @Test
    fun aFileTheParserCannotReadOpensAsPlainText() {
        failOnPoison()
        val source = "# title\n\n**bold** $POISON\n"
        val state = HyphenTextState(source)
        assertEquals(source, state.text)
        assertEquals(emptyList(), state.spans)
        assertEquals(source, state.toMarkdown(), "saved exactly as it was")
        assertEquals("cannot read $POISON", state.parseFailure?.message)
    }

    @Test
    fun setMarkdownFallsBackAndTheNextLoadClearsTheFailure() {
        failOnPoison()
        val state = HyphenTextState("*fine*")
        assertNull(state.parseFailure)

        state.setMarkdown("**bold** $POISON")
        assertEquals("**bold** $POISON", state.text)
        assertEquals("**bold** $POISON", state.toMarkdown())
        assertNotNull(state.parseFailure)

        state.setMarkdown("**bold**")
        assertEquals("bold", state.text)
        assertNull(state.parseFailure)
    }

    @Test
    fun typingThatTheParserCannotReadIsKept() {
        failOnPoison()
        val driver = EditorDriver("first **bold**\n\n---\n")
        driver.apply(Edit.Insert(5, POISON))
        assertEquals("first$POISON **bold**\n\n---\n", driver.state.toMarkdown())
        assertNotNull(driver.state.parseFailure)

        // Typing carries on, and is saved, while the parser keeps failing.
        driver.apply(Edit.Insert(0, "x"))
        assertEquals("xfirst$POISON **bold**\n\n---\n", driver.state.toMarkdown())
    }

    @Test
    fun aBlockToggleTheParserCannotReadKeepsTheText() {
        val driver = EditorDriver("one $POISON\ntwo\n")
        failOnPoison()
        driver.apply(Edit.ToggleStyle(0, 3, StyleName.BulletList))
        assertEquals("- one $POISON\ntwo\n", driver.state.toMarkdown())
        assertNotNull(driver.state.parseFailure)
    }

    @Test
    fun theRuleCheckerCountsAKeptFailureAsAThrow() {
        failOnPoison()
        val onOpen = EditorRules.checkOpenSave("a $POISON")
        assertEquals("open", onOpen.crashStage)
        assertTrue(Rule.NoThrow in onOpen.brokenRules())

        val onEdit = EditorRules.checkScript("a b", listOf(Edit.Insert(1, POISON)), rules = setOf(Rule.NoThrow))
        assertEquals(Rule.NoThrow, onEdit?.rule)
        assertEquals("edit", onEdit?.kind)
    }

    // ---- the check before saving ---------------------------------------------------

    @Test
    fun anUneditedFileChecksOut() {
        val state = HyphenTextState("# Title\n\n**bold** and `code`\n\n- [ ] task\n\n```\nfence\n```\n")
        assertEquals(SaveCheck.Matches, state.checkSave())
    }

    @Test
    fun aNormalEditChecksOut() {
        val driver = EditorDriver("**bold** text\n")
        driver.apply(Edit.Insert(9, "more "))
        assertEquals(SaveCheck.Matches, driver.state.checkSave())
    }

    @Test
    fun textThatWouldReadBackDifferentlyIsReported() {
        // The editor holds a literal star-wrapped word as plain text; saved as it is, that
        // text reads back as italic, without the stars.
        val state = HyphenTextState("plain")
        val shown = "plain *word*"
        state.textFieldState.edit { replace(0, length, shown) }
        val check = state.checkSave(shown)
        assertIs<SaveCheck.TextDiffers>(check)
        assertEquals(6, check.offset)
        assertEquals("plain *word*", check.inEditor)
        assertEquals("plain word", check.whenReopened)
    }

    @Test
    fun theEditorsOwnSaveOfSuchTextReadsBackTheSame() {
        // Saving writes the stars with backslashes, so they are still stars when reopened.
        val state = HyphenTextState("plain")
        state.textFieldState.edit { replace(0, length, "plain *word*") }
        assertEquals("plain \\*word\\*", state.toMarkdown())
        assertEquals(SaveCheck.Matches, state.checkSave())
    }

    @Test
    fun stylesThatWouldReadBackDifferentlyAreReported() {
        val state = HyphenTextState("some text")
        // A style the saved text does not carry: a list style on a line with no marker.
        val orphan = MarkupStyleRange(MarkupStyle.BulletList, 0, 9)
        state.replaceSpans(listOf(orphan))
        val check = state.checkSave()
        assertIs<SaveCheck.StylesDiffer>(check)
        assertEquals(listOf(orphan), check.onlyInEditor)
        assertEquals(emptyList(), check.onlyWhenReopened)
    }

    @Test
    fun aStyleOverNothingButSpaceIsNotADifference() {
        val state = HyphenTextState("some text")
        // Bold over a lone space cannot be written ("** **" is not bold) and does not show.
        state.replaceSpans(listOf(MarkupStyleRange(MarkupStyle.Bold, 4, 5)))
        assertEquals("some text", state.toMarkdown())
        assertEquals(SaveCheck.Matches, state.checkSave())
    }

    @Test
    fun aStyleThatReachesOverALineEndOrASpaceIsNotADifference() {
        val state = HyphenTextState("one two\nthree")
        state.replaceSpans(listOf(MarkupStyleRange(MarkupStyle.Bold, 3, 13)))
        assertEquals("one **two\nthree**", state.toMarkdown())
        assertEquals(SaveCheck.Matches, state.checkSave())
    }

    @Test
    fun checkingSomeOtherMarkdownComparesItWithTheEditor() {
        val state = HyphenTextState("**bold**")
        assertEquals(SaveCheck.Matches, state.checkSave("__bold__"))
        assertIs<SaveCheck.StylesDiffer>(state.checkSave("bold"))
        assertIs<SaveCheck.TextDiffers>(state.checkSave("**bolder**"))
    }

    @Test
    fun markdownThatCannotBeReadBackIsReported() {
        val state = HyphenTextState("text")
        failOnPoison()
        val check = state.checkSave("text $POISON")
        assertIs<SaveCheck.Unreadable>(check)
        assertEquals("cannot read $POISON", check.cause.message)
    }

    @Test
    fun excerptsStayShortInALongDocument() {
        val long = "word ".repeat(2000)
        val state = HyphenTextState(long)
        val check = state.checkSave(long.replaceRange(5000, 5001, "X"))
        assertIs<SaveCheck.TextDiffers>(check)
        assertEquals(5000, check.offset)
        assertEquals(60, check.inEditor.length)
        assertEquals(60, check.whenReopened.length)
    }

    private companion object {
        const val POISON = "\u2620"
    }
}
