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
    fun aLineThatOpensThousandsOfQuotesOrItemsIsNotGivenToTheParser() {
        // The parser's memory grows with the square of this depth. The first two ran a
        // heap of 4 GB out; here they open at once.
        for (source in listOf(
            "> ".repeat(50_000) + "a",
            "> " + "- ".repeat(30_000) + "x\n" + ">\n".repeat(30_000),
            "1. ".repeat(20_000) + "x\n",
        )) {
            val state = HyphenTextState(source)
            assertEquals(source, state.text)
            assertTrue(state.spans.isEmpty())
            assertTrue(state.parseFailure is MarkdownTooDeepException, "${state.parseFailure}")
            assertEquals(source, state.toMarkdown())
        }
    }

    @Test
    fun theLimitIsTwoThousandMarkersOnOneLine() {
        val limit = JetBrainsMarkdownEngine.MAX_MARKERS_ON_A_LINE
        assertEquals(2000, limit)
        val atTheLimit = HyphenTextState(">".repeat(limit) + " x\n")
        assertEquals(null, atTheLimit.parseFailure)
        val over = HyphenTextState("text\n\n" + ">".repeat(limit + 1) + " x\n")
        assertEquals(limit + 1, (over.parseFailure as MarkdownTooDeepException).markers)
        assertEquals("text\n\n" + ">".repeat(limit + 1) + " x\n", over.toMarkdown())
        // Deep nesting over many lines is the parser's to read, as before.
        val overLines = HyphenTextState((0 until 1200).joinToString("\n") { "  ".repeat(it) + "- a" } + "\n")
        assertEquals(null, overLines.parseFailure)
        // So is a line the corpus holds: 1,500 quote markers.
        assertEquals(null, HyphenTextState(">".repeat(1500)).parseFailure)
    }

    @Test
    fun typingOnePastTheLimitKeepsTheTextAndSaysSo() {
        val limit = JetBrainsMarkdownEngine.MAX_MARKERS_ON_A_LINE
        val state = HyphenTextState(">".repeat(limit) + " x\n")
        state.moveCaretTo(0)
        state.insertText(">")
        assertEquals(">".repeat(limit + 1) + " x\n", state.text)
        assertTrue(state.parseFailure is MarkdownTooDeepException)
    }

    @Test
    fun markersAreCountedAtTheStartOfEachLine() {
        fun count(text: String) = JetBrainsMarkdownEngine.markersOnTheDeepestLine(text)
        assertEquals(0, count(""))
        assertEquals(0, count("plain text > with - marks 1. inside"))
        assertEquals(1, count("> a"))
        assertEquals(1, count(">"))
        assertEquals(3, count(">>> a"))
        assertEquals(3, count("> > > a"))
        assertEquals(3, count(" >\t> > a"))
        assertEquals(1, count("- a"))
        assertEquals(1, count("-"))
        assertEquals(1, count("-\n"))
        assertEquals(1, count("-\ta"))
        assertEquals(0, count("-a"))
        assertEquals(0, count("--"))
        assertEquals(2, count("+ * a"))
        assertEquals(3, count("- - -"))
        assertEquals(1, count("1. a"))
        assertEquals(1, count("12) a"))
        assertEquals(1, count("1."))
        assertEquals(1, count("0.\n"))
        assertEquals(1, count("9.\tx"))
        assertEquals(0, count("1.a"))
        assertEquals(0, count("1: a"))
        assertEquals(0, count("12"))
        assertEquals(0, count("1"))
        assertEquals(4, count("> 1. - > a"))
        assertEquals(2, count("> 1. 2 - a"))
        // The deepest line counts, wherever it stands.
        assertEquals(3, count("> a\n> > > b\n> > c"))
        assertEquals(3, count("a\n\n> - 1. b"))
        assertEquals(2, count("a\n> > b"))
        assertEquals(2, count("> > b\na"))
        assertEquals(1, count("a\n>"))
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
