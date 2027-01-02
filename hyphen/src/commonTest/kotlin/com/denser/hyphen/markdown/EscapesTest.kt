package com.denser.hyphen.markdown

import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.state.SaveCheck
import com.denser.hyphen.testing.Edit
import com.denser.hyphen.testing.EditorDriver
import com.denser.hyphen.testing.EditorRules
import com.denser.hyphen.testing.SaveMode
import com.denser.hyphen.testing.StyleName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Backslash escapes. A file writes `\*` for a `*` that is only a character. The editor
 * shows the character, keeps it from ever being read as a marker, and saves it with its
 * backslash. Going the other way, a character the writer typed that a file would read as a
 * marker is saved with a backslash, so the file reads back as what was on screen.
 */
class EscapesTest {

    private fun escapedPlaces(state: HyphenTextState): List<Int> =
        state.spans.filter { it.style == MarkupStyle.Escaped }.flatMap { it.start until it.end }

    private fun styles(state: HyphenTextState): List<MarkupStyle> =
        state.spans.map { it.style }.filter { it != MarkupStyle.Escaped }

    private fun edited(source: String, vararg edits: Edit): HyphenTextState {
        val driver = EditorDriver(source)
        edits.forEach(driver::apply)
        return driver.state
    }

    // ---- reading a file ------------------------------------------------------------

    @Test
    fun anEscapedCharacterIsShownWithoutItsBackslash() {
        val state = HyphenTextState("\\*a\\*")
        assertEquals("*a*", state.text)
        assertEquals(listOf(0, 2), escapedPlaces(state))
        assertEquals(emptyList(), styles(state), "the stars are characters, not italics")
    }

    @Test
    fun everyAsciiPunctuationCharacterCanBeEscaped() {
        val punctuation = "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~"
        for (c in punctuation) assertTrue(MarkdownProcessor.isEscapable(c), "$c")
        for (c in "aZ09 \n\t\u00E9\u2014") assertTrue(!MarkdownProcessor.isEscapable(c), "$c")
        val source = "x " + punctuation.map { "\\$it" }.joinToString(" ") + " y"
        val state = HyphenTextState(source)
        assertEquals("x " + punctuation.toList().joinToString(" ") + " y", state.text)
        assertEquals(source, state.toMarkdown())
        assertEquals(source, state.toMarkdownRewritingEveryBlock())
    }

    @Test
    fun aBackslashBeforeAnythingElseIsABackslash() {
        val state = HyphenTextState("a \\q \\1 \\ b C:\\dir")
        assertEquals("a \\q \\1 \\ b C:\\dir", state.text)
        assertEquals(emptyList(), escapedPlaces(state))
    }

    @Test
    fun anEscapedBackslashIsOneBackslash() {
        val state = HyphenTextState("a\\\\b")
        assertEquals("a\\b", state.text)
        assertEquals(listOf(1), escapedPlaces(state))
        assertEquals("a\\\\b", state.toMarkdownRewritingEveryBlock())
    }

    @Test
    fun aBackslashAtTheEndOfALineStays() {
        val state = HyphenTextState("a\\\nb")
        assertEquals("a\\\nb", state.text)
        assertEquals("a\\\nb", state.toMarkdownRewritingEveryBlock())
    }

    @Test
    fun codeKeepsItsBackslashes() {
        val span = HyphenTextState("`a \\* b`")
        assertEquals("a \\* b", span.text)
        assertEquals(emptyList(), escapedPlaces(span))
        val fence = "```\n\\*x\\*\n```"
        assertEquals(fence, HyphenTextState(fence).text)
        val table = "| a \\| b |\n|---|\n| c |"
        assertEquals(table, HyphenTextState(table).text)
    }

    @Test
    fun aLinksTextIsReadForEscapesAndItsAddressIsNot() {
        val state = HyphenTextState("[t\\]x](u\\)v)")
        assertEquals("t]x", state.text)
        assertEquals(listOf(1), escapedPlaces(state))
        assertEquals("[t\\]x](u\\)v)", state.toMarkdownRewritingEveryBlock())
    }

    @Test
    fun escapedMarkersAtTheStartOfALineMakeNoBlocks() {
        val source = "\\# not heading\n\n\\- not list\n\n1\\. not list\n\n\\> not quote"
        val state = HyphenTextState(source)
        assertEquals("# not heading\n\n- not list\n\n1. not list\n\n> not quote", state.text)
        assertEquals(emptyList(), styles(state))
        assertEquals(source, state.toMarkdownRewritingEveryBlock())
    }

    @Test
    fun escapesInsideStylesAreKept() {
        val source = "**bold \\* star** and # a \\# b"
        val state = HyphenTextState(source)
        assertEquals("bold * star and # a # b", state.text)
        assertEquals(source, state.toMarkdownRewritingEveryBlock())
        val heading = HyphenTextState("# a \\# b #")
        assertEquals("a # b", heading.text)
        assertEquals("# a \\# b #", heading.toMarkdownRewritingEveryBlock())
    }

    @Test
    fun anEscapedCheckboxBracketIsNoCheckbox() {
        val state = HyphenTextState("- \\[ ] a\n- [ ] b")
        assertEquals("- [ ] a\n- [ ] b", state.text)
        assertEquals(listOf(MarkupStyle.BulletList, MarkupStyle.CheckboxUnchecked), styles(state))
        assertEquals("- \\[ ] a\n- [ ] b", state.toMarkdownRewritingEveryBlock())
    }

    @Test
    fun theEditorsOwnTextIsNotReadForEscapes() {
        // Pasted or set as the editor's text, "\*" is a backslash and a star.
        val result = MarkdownProcessor.process("a \\* b")
        assertNull(result, "nothing to take out and nothing to style")
    }

    // ---- editing near escaped characters ---------------------------------------------

    @Test
    fun typingOnTheLineDoesNotTurnEscapedMarkersIntoStyles() {
        val state = edited("\\*a\\*", Edit.Insert(3, "x"))
        assertEquals("*a*x", state.text)
        assertEquals(emptyList(), styles(state))
        assertEquals("\\*a\\*x", state.toMarkdown())
    }

    @Test
    fun typingBesideAnEscapedCharacterLeavesOnlyThatCharacterEscaped() {
        val before = edited("a \\* b", Edit.Insert(2, "x"))
        assertEquals("a x* b", before.text)
        assertEquals(listOf(3), escapedPlaces(before))
        val after = edited("a \\* b", Edit.Insert(3, "x"))
        assertEquals("a *x b", after.text)
        assertEquals(listOf(2), escapedPlaces(after))
        assertEquals("a \\*x b", after.toMarkdown())
    }

    @Test
    fun deletingAnEscapedCharacterRemovesItsBackslashToo() {
        val state = edited("a \\* b", Edit.Delete(2, 3))
        assertEquals("a  b", state.text)
        assertEquals(emptyList(), escapedPlaces(state))
        assertEquals("a  b", state.toMarkdown())
    }

    @Test
    fun aBlockStyleToggleKeepsEscapedMarkersAsCharacters() {
        val state = edited("\\*a\\* b", Edit.ToggleStyle(0, 0, StyleName.BulletList))
        assertEquals("- *a* b", state.text)
        assertEquals(listOf(MarkupStyle.BulletList), styles(state))
        assertEquals("- \\*a\\* b", state.toMarkdown())
    }

    @Test
    fun clearingStylesKeepsEscapes() {
        val state = edited("**x \\* y**", Edit.ClearStyles(0, 5))
        assertEquals("x * y", state.text)
        assertEquals(listOf(2), escapedPlaces(state))
        assertEquals("x \\* y", state.toMarkdown())
    }

    @Test
    fun undoBringsBackAnEscapedCharacter() {
        val driver = EditorDriver("a \\* b")
        driver.apply(Edit.Delete(2, 3))
        driver.apply(Edit.Undo)
        assertEquals("a * b", driver.state.text)
        assertEquals("a \\* b", driver.state.toMarkdown())
    }

    @Test
    fun markersInsideACodeSpanStayCodeWhenItsLineIsTypedIn() {
        // The code holds backticks and stars. Typing elsewhere on the line re-reads the
        // line, and that must not read the code's own characters as markers.
        val source = "see ``Use `code` and *stars*`` here\n"
        val state = edited(source, Edit.Insert(0, "x"))
        assertEquals("xsee Use `code` and *stars* here\n", state.text)
        assertEquals(listOf(MarkupStyle.InlineCode), styles(state))
        assertEquals("x$source", state.toMarkdown())
    }

    @Test
    fun aBlockStyleToggleLeavesCodeAlone() {
        val source = "``a `b` c``\n"
        val state = edited(source, Edit.ToggleStyle(0, 0, StyleName.BulletList))
        assertEquals("- ``a `b` c``\n", state.toMarkdown())
    }

    // ---- saving what was typed -----------------------------------------------------------

    @Test
    fun aBacktickTypedBeforeACodeSpanIsSavedWithABackslash() {
        val state = edited("`code`\n", Edit.Insert(0, "`"))
        assertEquals("`code\n", state.text)
        assertEquals("\\``code`\n", state.toMarkdown())
        assertEquals(SaveCheck.Matches, state.checkSave())
    }

    @Test
    fun aBacktickTypedAtTheEndOfACodeSpanBecomesPartOfTheCode() {
        // Typing at the end of a style goes on in that style, so this backtick is code, and
        // code that holds a backtick is written with longer markers, not with a backslash.
        val state = edited("`code` x\n", Edit.Insert(4, "`"))
        assertEquals("code` x\n", state.text)
        assertEquals("`` code` `` x\n", state.toMarkdown())
        assertEquals(SaveCheck.Matches, state.checkSave())
    }

    @Test
    fun aBacktickLeftRightAfterACodeSpanIsSavedWithABackslash() {
        val text = "code` x"
        val spans = listOf(MarkupStyleRange(MarkupStyle.InlineCode, 0, 4))
        val state = HyphenTextState("")
        state.textFieldState.edit { replace(0, length, text) }
        state.replaceSpans(spans)
        assertEquals("`code`\\` x", state.toMarkdown())
        assertEquals(SaveCheck.Matches, state.checkSave())
    }

    @Test
    fun aTypedBackslashBeforePunctuationIsSavedDoubled() {
        val driver = EditorDriver("path\n")
        driver.apply(Edit.Insert(4, "\\"))
        driver.apply(Edit.Insert(5, "*"))
        assertEquals("path\\*\n", driver.state.text)
        assertEquals("path\\\\*\n", driver.state.toMarkdown())
        val reopened = HyphenTextState(driver.state.toMarkdown())
        assertEquals("path\\*\n", reopened.text)
        assertEquals("path\\\\*\n", reopened.toMarkdown())
    }

    @Test
    fun markersTypedOnTwoLinesOfOneParagraphAreSavedAsCharacters() {
        // Typed a line at a time nothing pairs up; read as a whole the stars would be italics.
        val state = HyphenTextState("")
        state.textFieldState.edit { replace(0, length, "*a\nb*") }
        assertEquals(emptyList(), styles(state))
        assertEquals("\\*a\nb\\*", state.toMarkdown())
        assertEquals(SaveCheck.Matches, state.checkSave())
    }

    @Test
    fun plainTextIsSavedWithoutBackslashes() {
        val state = edited("one\n", Edit.Insert(3, " 2 * 3 = 6, a_b (c) [d] #e!"))
        assertEquals("one 2 * 3 = 6, a_b (c) [d] #e!\n", state.toMarkdown())
    }

    @Test
    fun nothingIsEscapedInsideCode() {
        val written = MarkdownSerializer.write(
            "a*b",
            listOf(MarkupStyleRange(MarkupStyle.InlineCode, 0, 3), MarkupStyleRange(MarkupStyle.Escaped, 1, 2)),
            MarkdownSerializer.Markers.Checked, MarkdownSerializer.Placement.WhereTheyWork,
            alsoEscape = intArrayOf(1), mapped = false,
        )
        assertEquals("`a*b`", written.markdown)
    }

    @Test
    fun onlyPunctuationGetsABackslash() {
        val spans = listOf(MarkupStyleRange(MarkupStyle.Escaped, 0, 3))
        assertEquals("a\\*b", MarkdownSerializer.serialize("a*b", spans))
    }

    @Test
    fun theBackslashComesRightBeforeItsCharacter() {
        val spans = listOf(
            MarkupStyleRange(MarkupStyle.Bold, 0, 3),
            MarkupStyleRange(MarkupStyle.Escaped, 0, 1),
            MarkupStyleRange(MarkupStyle.Escaped, 2, 3),
        )
        assertEquals("**\\*a\\***", MarkdownSerializer.serialize("*a*", spans))
        val heading = listOf(MarkupStyleRange(MarkupStyle.Escaped, 0, 1), MarkupStyleRange(MarkupStyle.H1, 0, 2))
        assertEquals("# \\#x", MarkdownSerializer.serialize("#x", heading))
    }

    @Test
    fun whatWasWrittenCanBeTracedBackToTheText() {
        val written = MarkdownSerializer.write(
            "ab*c",
            listOf(MarkupStyleRange(MarkupStyle.Bold, 1, 4)),
            MarkdownSerializer.Markers.Checked, MarkdownSerializer.Placement.WhereTheyWork,
            alsoEscape = intArrayOf(2), mapped = true,
        )
        assertEquals("a**b\\*c**", written.markdown)
        assertEquals(listOf(1, 2, 4), written.insertedAt.toList())
        assertEquals(listOf(2, 1, 2), written.insertedLength.toList())
        assertEquals(listOf(1, 4, 7), written.insertedAt.indices.map { written.startOfRun(it) })
        val found = mutableListOf<Int>()
        written.forEachTextCharIn(0, written.markdown.length) { found += it }
        assertEquals(listOf(0, 1, 2, 3), found)
        found.clear()
        written.forEachTextCharIn(3, 6) { found += it }
        assertEquals(listOf(1, 2), found, "places 3..5 hold b, the backslash, and the star")
    }

    // ---- an escaped marker next to a real one ----------------------------------------

    private fun read(source: String): Pair<String, List<String>> {
        val state = HyphenTextState(source)
        return state.text to state.spans.filter { it.style != MarkupStyle.Escaped }
            .map { "${it.style}@${it.start}..${it.end}" }.sorted()
    }

    @Test
    fun aStyleClosesRightAfterItsOwnCharacterWrittenWithABackslash() {
        assertEquals("a b* x" to listOf("Bold@2..4"), read("a **b\\*** x"))
        assertEquals("a b* x" to listOf("Italic@2..4"), read("a *b\\** x"))
        assertEquals("a b~ x" to listOf("Strikethrough@2..4"), read("a ~~b\\~~~ x"))
        assertEquals("a b= x" to listOf("Highlight@2..4"), read("a ==b\\=== x"))
        assertEquals("a b_ x" to listOf("Bold@2..4"), read("a __b\\___ x"))
        assertEquals("a b_ x" to listOf("Italic@2..4"), read("a _b\\__ x"))
        assertEquals("a b** x" to listOf("Bold@2..5"), read("a **b\\*\\*** x"))
        assertEquals("a b* x" to listOf("Bold@2..4", "Italic@2..4"), read("a ***b\\**** x"))
    }

    @Test
    fun itClosesAtTheEndOfTheTextAndBeforePunctuation() {
        assertEquals("a b*" to listOf("Bold@2..4"), read("a **b\\***"))
        assertEquals("(b*)" to listOf("Bold@1..3"), read("(**b\\***)"))
        assertEquals("a b*." to listOf("Bold@2..4"), read("a **b\\***."))
        assertEquals("b* c" to listOf("Bold@0..2", "Bold@3..4"), read("**b\\*** **c**"))
    }

    @Test
    fun itDoesNotCloseBeforeALetter() {
        // After punctuation and before a letter, a run of markers opens and does not close.
        assertEquals("a **b***c" to emptyList(), read("a **b\\***c"))
        assertEquals("a __b___c" to emptyList(), read("a __b\\___c"))
        assertEquals("**a*b" to listOf("Bold@4..5"), read("**a\\***b**"))
        assertEquals("*a*b" to listOf("Italic@3..4"), read("*a\\**b*"))
    }

    @Test
    fun aStyleStillOpensRightAfterItsOwnCharacterWrittenWithABackslash() {
        assertEquals("*b x" to listOf("Bold@1..2"), read("\\***b** x"))
        assertEquals("**b" to listOf("Bold@2..3"), read("\\*\\***b**"))
        assertEquals("_b x" to listOf("Bold@1..2"), read("\\___b__ x"))
        assertEquals("b *c" to listOf("Bold@0..1", "Bold@3..4"), read("**b** \\***c**"))
    }

    @Test
    fun anUnderscoreAfterALetterAndItsOwnEscapedCharacterFollowsTheWordRule() {
        // `_` does not work inside a word. After `a\_` the run is at punctuation, so it opens.
        assertEquals("a_b x" to listOf("Bold@2..3"), read("a\\___b__ x"))
        assertEquals("a_b" to listOf("Bold@2..3"), read("a\\_**b**"))
    }

    @Test
    fun aStyleAroundOnlyAnEscapedMarker() {
        assertEquals("a * x" to listOf("Italic@2..3"), read("a *\\** x"))
        assertEquals("a * x" to listOf("Bold@2..3"), read("a **\\*** x"))
    }

    @Test
    fun aMarkerTypedAtTheEndOfStyledTextIsSavedWithABackslash() {
        for ((source, typed, saved) in listOf(
            Triple("a **b** x\n", "*", "a **b\\*** x\n"),
            Triple("a *b* x\n", "*", "a *b\\** x\n"),
            Triple("a ~~b~~ x\n", "~", "a ~~b\\~~~ x\n"),
            Triple("a ==b== x\n", "=", "a ==b\\=== x\n"),
            Triple("- **b**\n", "*", "- **b\\***\n"),
        )) {
            val state = edited(source, Edit.Insert(3, typed))
            assertEquals(saved, state.toMarkdown(), source)
            assertEquals(SaveCheck.Matches, state.checkSave(), source)
            assertNull(EditorRules.checkScript(source, listOf(Edit.Insert(3, typed), Edit.Undo, Edit.Redo)), source)
        }
    }

    @Test
    fun twoStarsTypedAtTheEndOfBoldTextAreBothSaved() {
        val state = edited("a **b** x\n", Edit.Insert(3, "*"), Edit.Insert(4, "*"))
        assertEquals("a b** x\n", state.text)
        assertEquals("a **b\\*\\*** x\n", state.toMarkdown())
        assertEquals(SaveCheck.Matches, state.checkSave())
    }

    @Test
    fun aStarAtTheEndOfBoldTextRightBeforeALetterCannotBeSavedAndIsReported() {
        // `x**b\***y` is not bold to any reader: the closing stars stand between
        // punctuation and a letter. The check before saving says so.
        val state = edited("x**b**y\n", Edit.Insert(2, "*"))
        assertEquals("xb*y\n", state.text)
        assertTrue(state.checkSave() != SaveCheck.Matches)
    }

    // ---- the file rules ------------------------------------------------------------------

    @Test
    fun filesWithEscapesKeepEveryRule() {
        val sources = listOf(
            "\\*a\\*\n",
            "a \\* b \\_ c \\[x\\] \\q \\\\ z\n",
            "**bold \\* star**\n\n- \\[ ] a\n- [ ] b\n",
            "\\# not heading\n\n1\\. not list\n",
        )
        for (source in sources) {
            for (mode in SaveMode.entries) {
                assertEquals(emptyList(), EditorRules.checkOpenSave(source, mode).brokenRules(), "$mode $source")
            }
            val end = HyphenTextState(source).text.length - 1
            assertNull(EditorRules.checkScript(source, listOf(Edit.Insert(end, "x"), Edit.Undo, Edit.Redo)), source)
        }
    }
}
