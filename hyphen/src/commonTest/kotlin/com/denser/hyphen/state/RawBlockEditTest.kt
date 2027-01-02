package com.denser.hyphen.state

import com.denser.hyphen.markdown.MarkdownSerializer
import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.testing.Edit
import com.denser.hyphen.testing.EditorDriver
import com.denser.hyphen.testing.EditorRules
import com.denser.hyphen.testing.StyleName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A raw block (rule, table, fence, image, HTML) is saved from a stored copy of its text.
 * These tests pin the rule that the copy never outlives the text it was taken from.
 */
class RawBlockEditTest {

    private fun edited(source: String, vararg edits: Edit): HyphenTextState {
        val driver = EditorDriver(source)
        edits.forEach(driver::apply)
        return driver.state
    }

    private fun rawBlocks(state: HyphenTextState): List<String> =
        state.spans.mapNotNull { (it.style as? MarkupStyle.Passthrough)?.rawMarkdown }

    @Test
    fun typingInsideARuleIsSaved() {
        val state = edited("above\n\n---\n\nbelow\n", Edit.Insert(8, "x"))
        assertEquals("above\n\n-x--\n\nbelow\n", state.toMarkdown())
        assertEquals(emptyList(), rawBlocks(state), "the line is no longer a rule")
    }

    @Test
    fun typingAfterATableHeaderIsSaved() {
        val state = edited("| a | b |\n| --- | --- |\n| 1 | 2 |\n", Edit.Insert(9, "x"))
        assertEquals("| a | b |x\n| --- | --- |\n| 1 | 2 |\n", state.toMarkdown())
        assertNull(EditorRules.staleRawBlock(state))
    }

    @Test
    fun deletingPartOfARuleIsSaved() {
        val state = edited("a\n\n***\n\nb\n", Edit.Delete(3, 5))
        assertEquals("a\n\n*\n\nb\n", state.toMarkdown())
        assertNull(EditorRules.staleRawBlock(state))
    }

    @Test
    fun aRuleElsewhereSurvivesAnEditThatFindsNoMarkdown() {
        // The edited line is re-read alone, so the rule two lines down is not in the range.
        val state = edited("plain\n\n---\n", Edit.Insert(5, "x"))
        assertEquals("plainx\n\n---\n", state.toMarkdown())
        assertEquals(listOf("---"), rawBlocks(state))
    }

    @Test
    fun typingInsideAFenceBodyKeepsTheFenceCurrent() {
        val state = edited("```\ncode\n```\n", Edit.Insert(6, "X"))
        assertEquals("```\ncoXde\n```\n", state.toMarkdown())
        assertEquals(listOf("```\ncoXde\n```"), rawBlocks(state))
    }

    @Test
    fun breakingAFenceOpenerIsSaved() {
        val state = edited("```\ncode\n```\n", Edit.Insert(1, "x"))
        assertEquals("`x``\ncode\n```\n", state.toMarkdown())
        assertNull(EditorRules.staleRawBlock(state))
    }

    @Test
    fun indentingALineInsideAFenceIsSaved() {
        val state = edited("```\ncode\n```\n", Edit.Tab(5))
        assertEquals("```\n  code\n```\n", state.toMarkdown())
        assertEquals(listOf("```\n  code\n```"), rawBlocks(state))
    }

    @Test
    fun outdentingAnIndentedFenceLeavesNoStaleCopy() {
        val state = edited("  ```\n ", Edit.Backspace(1), Edit.Tab(0, shift = true))
        assertNull(EditorRules.staleRawBlock(state))
        assertEquals(state.text, state.toMarkdown())
    }

    @Test
    fun turningTableLinesIntoAListIsSaved() {
        val state = edited("a||\n-|-", Edit.ToggleStyle(0, 7, StyleName.OrderedList))
        assertEquals("1. a||\n2. -|-", state.toMarkdown())
        assertNull(EditorRules.staleRawBlock(state))
    }

    @Test
    fun theCheckboxKeyLeavesALineOfCodeThatReadsLikeATaskItem() {
        // The key used to tick the line, which changed the code. A line of a code block
        // is no task item, whatever it reads like.
        val state = edited("```\n- [ ] a\n```\n", Edit.ToggleCheckbox(6))
        assertEquals("```\n- [ ] a\n```\n", state.toMarkdown())
        assertEquals(listOf("```\n- [ ] a\n```"), rawBlocks(state))
        assertNull(EditorRules.staleRawBlock(state))
    }

    @Test
    fun refreshKeepsCurrentBlocksAndRereadsStaleOnes() {
        val text = "ab\n-x--\ncd\n---"
        val current = MarkupStyleRange(MarkupStyle.Passthrough("---"), 11, 14)
        val stale = MarkupStyleRange(MarkupStyle.Passthrough("---"), 3, 7)
        val bold = MarkupStyleRange(MarkupStyle.Bold, 0, 2)

        val untouched = listOf(bold, current)
        assertTrue(SpanManager.refreshRawBlocks(untouched, text) === untouched, "nothing to do returns the same list")

        assertEquals(
            listOf(bold, MarkupStyleRange(MarkupStyle.Passthrough("-x--"), 3, 7), current),
            SpanManager.refreshRawBlocks(listOf(bold, stale, current), text),
        )
    }

    @Test
    fun refreshClampsABlockThatRunsPastTheTextAndDropsAnEmptyOne() {
        val text = "ab\n--"
        val pastEnd = MarkupStyleRange(MarkupStyle.Passthrough("---"), 3, 6)
        val beyond = MarkupStyleRange(MarkupStyle.Passthrough("---"), 9, 12)
        assertEquals(
            listOf(MarkupStyleRange(MarkupStyle.Passthrough("--"), 3, 5)),
            SpanManager.refreshRawBlocks(listOf(pastEnd, beyond), text),
        )
    }

    @Test
    fun serializerWritesTheScreenTextWhenTheStoredCopyIsStale() {
        val text = "a\n-x--\nb"
        val stale = listOf(MarkupStyleRange(MarkupStyle.Passthrough("---"), 2, 6))
        assertEquals(text, MarkdownSerializer.serialize(text, stale))
    }

    @Test
    fun serializerWritesTheStoredCopyWhenItMatches() {
        val text = "a\n---\nb"
        val current = listOf(MarkupStyleRange(MarkupStyle.Passthrough("---"), 2, 5))
        assertEquals(text, MarkdownSerializer.serialize(text, current))
    }

    @Test
    fun aNonBreakingSpaceInARawBlockIsTheFilesOwn() {
        val source = "<div>\u00A0\n</div>"
        assertEquals(source, HyphenTextState(source).toMarkdown())
        // A stored copy that has a plain space there no longer describes the text.
        val stale = listOf(MarkupStyleRange(MarkupStyle.Passthrough("<div> \n</div>"), 0, source.length))
        assertEquals(source, MarkdownSerializer.serialize(source, stale))
    }

    @Test
    fun serializingPartOfARawBlockGivesThatPartOnly() {
        val state = HyphenTextState("```\none\ntwo\n```\n")
        assertEquals("one", state.toMarkdown(4, 7))
        assertEquals("```\none\ntwo\n```\n", state.toMarkdown())
    }

    @Test
    fun storedCopyComparison() {
        assertTrue(MarkdownSerializer.matchesStoredRaw("ab cd", 0, 5, "ab cd"))
        assertTrue(!MarkdownSerializer.matchesStoredRaw("ab\u00A0cd", 0, 5, "ab cd"), "a non-breaking space is not a space")
        assertTrue(MarkdownSerializer.matchesStoredRaw("xxab", 2, 4, "ab"))
        assertTrue(!MarkdownSerializer.matchesStoredRaw("ab cd", 0, 4, "ab cd"), "shorter on screen")
        assertTrue(!MarkdownSerializer.matchesStoredRaw("ab cd", 0, 5, "ab cx"), "different letter")
        assertTrue(!MarkdownSerializer.matchesStoredRaw("ab\tcd", 0, 5, "ab cd"), "a tab is not a space")
    }

    // ---- styles and raw blocks -------------------------------------------------------

    @Test
    fun aStyleAppliedAcrossARawBlockStaysOffIt() {
        val source = "one\n\n```\ncode\n```\n\ntwo\n"
        val state = edited(source, Edit.ToggleStyle(0, source.length - 1, StyleName.Bold))
        assertEquals("**one**\n\n```\ncode\n```\n\n**two**\n", state.toMarkdown())
        assertNull(EditorRules.checkScript(source, listOf(Edit.ToggleStyle(0, source.length - 1, StyleName.Bold))))
    }

    @Test
    fun aStyleAppliedInsideARawBlockDoesNothing() {
        val source = "| a | b |\n| --- | --- |\n| 1 | 2 |\n"
        val state = edited(source, Edit.ToggleStyle(2, 3, StyleName.Bold))
        assertEquals(source, state.toMarkdown())
        assertEquals(emptyList(), state.spans.filter { it.style == MarkupStyle.Bold })
    }

    @Test
    fun aStyleAppliedOverPartOfARawPieceStaysOffIt() {
        // The shortcut link "[x]" is shown as the file has it.
        val state = edited("a [x] b", Edit.ToggleStyle(0, 4, StyleName.Italic))
        assertEquals("*a* [x] b", state.toMarkdown())
    }

    @Test
    fun aHeadingIsNotAppliedToALineInsideARawBlock() {
        val source = "```\ncode\n```\n"
        val state = edited(source, Edit.ToggleStyle(5, 5, StyleName.H2))
        assertEquals(source, state.toMarkdown())
        assertEquals(emptyList(), state.spans.filter { it.style == MarkupStyle.H2 })
        // A rule is a raw block of one line.
        assertEquals("a\n\n---\n", edited("a\n\n---\n", Edit.ToggleStyle(4, 4, StyleName.H1)).toMarkdown())
    }

    @Test
    fun aHeadingIsAppliedToALineThatOnlyHoldsARawPiece() {
        val state = edited("Title [x] here\n", Edit.ToggleStyle(2, 2, StyleName.H1))
        assertEquals("# Title [x] here\n", state.toMarkdown())
    }

    @Test
    fun aStyleWrittenAroundARawPieceSurvivesTypingNearIt() {
        // "_[x]_" is italic around a raw piece. Typing on the line above re-read it and
        // took the italic off.
        val state = edited("\n_[x]_", Edit.Insert(0, "a"))
        assertEquals("a\n_[x]_", state.toMarkdown())
        val around = edited("*a [x] b* c", Edit.Insert(9, "d"))
        assertEquals("*a [x] b* cd", around.toMarkdown())
    }

    @Test
    fun aStyleAroundACodeSpanSurvivesTypingNearIt() {
        val state = edited("**a `b` c** d", Edit.Insert(7, "e"))
        assertEquals("**a `b` c** de", state.toMarkdown())
    }
}
