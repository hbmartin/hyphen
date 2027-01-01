package com.denser.hyphen.state

import com.denser.hyphen.markdown.MarkdownSerializer
import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.testing.Edit
import com.denser.hyphen.testing.EditorDriver
import com.denser.hyphen.testing.EditorRules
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
    fun serializerTreatsTheEditorsLineEndSpaceAsTheStoredSpace() {
        // The editor shows a trailing space as a non-breaking space; the file has a space.
        val text = "<div>\u00A0\n</div>"
        val spans = listOf(MarkupStyleRange(MarkupStyle.Passthrough("<div> \n</div>"), 0, text.length))
        assertEquals("<div> \n</div>", MarkdownSerializer.serialize(text, spans))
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
        assertTrue(MarkdownSerializer.matchesStoredRaw("ab\u00A0cd", 0, 5, "ab cd"))
        assertTrue(MarkdownSerializer.matchesStoredRaw("xxab", 2, 4, "ab"))
        assertTrue(!MarkdownSerializer.matchesStoredRaw("ab cd", 0, 4, "ab cd"), "shorter on screen")
        assertTrue(!MarkdownSerializer.matchesStoredRaw("ab cd", 0, 5, "ab cx"), "different letter")
        assertTrue(!MarkdownSerializer.matchesStoredRaw("ab\tcd", 0, 5, "ab cd"), "a tab is not a space")
    }
}
