package com.denser.hyphen.markdown

import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.state.HyphenTextState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Nesting is followed to a fixed depth. A block that nests deeper shows and saves exactly
 * as written, and no depth makes the editor throw.
 */
class NestingLimitTest {

    private fun assertOpensAndSavesUnchanged(source: String) {
        val state = HyphenTextState(source)
        assertEquals(source, state.toMarkdown())
    }

    @Test
    fun thousandsOfNestedQuotesOpen() {
        assertOpensAndSavesUnchanged(">".repeat(5000) + " x\n")
        assertOpensAndSavesUnchanged("> ".repeat(5000) + "x\n")
    }

    @Test
    fun thousandsOfNestedListsOpen() {
        assertOpensAndSavesUnchanged((0 until 1500).joinToString("\n") { "  ".repeat(it) + "- a" } + "\n")
    }

    @Test
    fun quotesAndListsNestedInEachOtherOpen() {
        assertOpensAndSavesUnchanged("> - ".repeat(2000) + "x\n")
    }

    @Test
    fun thousandsOfNestedStylesOpen() {
        for (source in listOf(
            "*a **a ".repeat(3000) + "b" + " a** a*".repeat(3000) + "\n",
            "~~a ==a ".repeat(3000) + "b" + " a== a~~".repeat(3000) + "\n",
            "[".repeat(3000) + "a" + "](u)".repeat(3000) + "\n",
            "<u>".repeat(3000) + "a" + "</u>".repeat(3000) + "\n",
        )) {
            // Must not throw, and must not keep changing from one save to the next.
            val saved = HyphenTextState(source).toMarkdown()
            assertEquals(saved, HyphenTextState(saved).toMarkdown(), "a second save changes nothing")
        }
    }

    @Test
    fun aBlockThatNestsTooDeeplyIsLeftWhollyAsWritten() {
        // Styling only the outer levels would save text with different nesting.
        val source = "*a **a ".repeat(200) + "b" + " a** a*".repeat(200) + "\n"
        val state = HyphenTextState(source)
        assertEquals(source, state.text)
        assertEquals(emptyList(), state.spans)
        assertEquals(source, state.toMarkdown())
    }

    @Test
    fun aDeepBlockDoesNotAffectItsNeighbours() {
        val deep = "> ".repeat(JetBrainsMarkdownEngine.MAX_NESTING + 20) + "**x**"
        val source = "**before**\n\n$deep\n\n*after*\n"
        val state = HyphenTextState(source)
        assertEquals("before\n\n$deep\n\nafter\n", state.text)
        assertEquals(
            listOf<MarkupStyle>(MarkupStyle.Bold, MarkupStyle.Italic),
            state.spans.sortedBy { it.start }.map { it.style },
        )
        assertEquals(source, state.toMarkdown())
    }

    @Test
    fun ordinaryNestingIsStillStyled() {
        val state = HyphenTextState("> ".repeat(10) + "**bold** and *it*\n")
        assertTrue(state.spans.any { it.style is MarkupStyle.Bold })
        assertTrue(state.spans.any { it.style is MarkupStyle.Italic })
        assertTrue("**" !in state.text)

        val nestedLists = (0 until 12).joinToString("\n") { "  ".repeat(it) + "- item **b$it**" } + "\n"
        val lists = HyphenTextState(nestedLists)
        assertEquals(12, lists.spans.count { it.style is MarkupStyle.Bold })
        assertEquals(nestedLists, lists.toMarkdown())
    }

    @Test
    fun textBelowTheLimitShowsAsWritten() {
        val depth = JetBrainsMarkdownEngine.MAX_NESTING + 50
        val source = "> ".repeat(depth) + "**bold**\n"
        val state = HyphenTextState(source)
        assertEquals(source, state.text)
        assertEquals(emptyList(), state.spans)
        assertEquals(source, state.toMarkdown())
    }

    @Test
    fun theLimitLeavesRoomForRealDocuments() {
        assertTrue(JetBrainsMarkdownEngine.MAX_NESTING >= 64)
    }
}
