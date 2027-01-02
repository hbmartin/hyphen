package com.denser.hyphen.state

import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Which part of the text is read again after an edit, and when an edit in a code block needs no reading at all. */
class SmartParseRangeTest {

    private fun raw(text: String, start: Int) = MarkupStyleRange(MarkupStyle.Passthrough(text), start, start + text.length)

    /** The range read again after [typed] was put into [text] at [at]. */
    private fun afterTyping(
        text: String,
        at: Int,
        typed: String,
        spans: List<MarkupStyleRange> = emptyList(),
    ): IntRange? {
        val new = text.substring(0, at) + typed + text.substring(at)
        return SmartParseRange.compute(
            previousText = text,
            newText = new,
            changeOrigin = at,
            cursorPosition = at + typed.length,
            rawLengthDifference = typed.length,
            isPasting = false,
            isNewlineInsertion = '\n' in typed,
            deletedNewlines = false,
            safeSpans = spans,
        )
    }

    /** The range read again after the characters from [from] to [to] were taken out of [text]. */
    private fun afterDeleting(
        text: String,
        from: Int,
        to: Int,
        spans: List<MarkupStyleRange> = emptyList(),
    ): IntRange? {
        val new = text.removeRange(from, to)
        return SmartParseRange.compute(
            previousText = text,
            newText = new,
            changeOrigin = from,
            cursorPosition = from,
            rawLengthDifference = from - to,
            isPasting = false,
            isNewlineInsertion = false,
            deletedNewlines = '\n' in text.substring(from, to),
            safeSpans = spans,
        )
    }

    // ---- compute --------------------------------------------------------------------

    @Test
    fun aPasteReadsEverything() {
        val range = SmartParseRange.compute("ab", "a12b", 1, 3, 2, isPasting = true, isNewlineInsertion = false, deletedNewlines = false, safeSpans = emptyList())
        assertNull(range)
    }

    @Test
    fun aTypedCharacterReadsItsLine() {
        assertEquals(3 until 6, afterTyping("ab\ncd\nef", 4, "x"))
        assertEquals(0 until 3, afterTyping("ab\ncd", 0, "x"))
        assertEquals(3 until 6, afterTyping("ab\ncd", 5, "x"))
    }

    @Test
    fun aLineWithADollarSignReadsItsParagraph() {
        // Math may start on one line and end on another.
        val text = "a\n\nb \$x\nc\nd\n\ne"
        assertEquals(3..11, afterTyping(text, 7, "y"))
        assertEquals(3..9, afterDeleting(text, 5, 6), "the line had one before the key")
        assertEquals(3..10, afterTyping("a\n\nb x\nc\nd\n\ne", 5, "\$"), "the line has one after the key")
        assertEquals(8..9, afterTyping(text, 9, "y"), "no dollar sign on the line: the line alone")
        assertNull(afterTyping("> a \$x\n> b\n", 3, "y"), "a quote is read whole")
    }

    @Test
    fun aQuotedLineThatStopsBeingAListItemReadsEverything() {
        // The empty item below it is an item after `> - a` and quote text after `> -x a`.
        assertNull(afterTyping("> - a\n- \n- c\n", 3, "x"))
        assertNull(afterDeleting("> -x a\n- \n- c\n", 3, 4))
        assertEquals(0..5, afterTyping("> - a\n- \n- c\n", 5, "x"), "still an item: the line alone")
    }

    @Test
    fun aLineWithACommentMarkReadsEverything() {
        // A comment ends at the next `%%`, on whatever line that is.
        val text = "a %%b\n\nc\n\nd %% e"
        assertNull(afterTyping(text, 5, "x"))
        assertNull(afterDeleting(text, 3, 4), "the line had the mark before the key")
        assertNull(afterTyping("a %b\n\nc", 3, "%"), "the line has the mark after the key")
        assertEquals(7..8, afterTyping(text, 8, "x"), "no mark on the line: the line alone")
        assertEquals(0..4, afterTyping("a %b\n\nc", 4, "x"), "one percent sign is no mark")
    }

    @Test
    fun aLineThatDecidesFrontMatterReadsEverything() {
        val text = "---\ntitle: x\nmore\n---\nbody\n"
        assertNull(afterTyping(text, 3, " "), "the first line")
        assertNull(afterTyping(text, 9, "s"), "the line of the first setting")
        assertNull(afterTyping(text, 21, " "), "the closing line")
        assertNull(afterDeleting(text, 20, 21), "a line that was the closing line")
        assertNull(afterTyping("---\ntitle: x\n--\nbody\n", 15, "-"), "a line that is the closing line now")
        assertNull(afterDeleting(text, 0, 1), "the first line, which had the dashes before the key")
        assertNull(afterTyping("--\ntitle: x\n---\n", 2, "-"), "the first line, which has the dashes now")
        // A note that starts with no dashes has no front matter to make or unmake.
        assertEquals(5..13, afterTyping("text\ntitle: x\n\nbody\n", 10, "s"))
    }

    @Test
    fun aDeletedCharacterReadsItsLine() {
        assertEquals(3 until 4, afterDeleting("ab\ncd\nef", 3, 4))
    }

    @Test
    fun aChangeOfTheSameLengthReadsTheLineItIsOnNotTheCaretsLine() {
        val range = SmartParseRange.compute(
            previousText = "ab\ncd",
            newText = "xb\ncd",
            changeOrigin = 1,
            cursorPosition = 5,
            rawLengthDifference = 0,
            isPasting = false,
            isNewlineInsertion = false,
            deletedNewlines = false,
            safeSpans = emptyList(),
        )
        assertEquals(0 until 2, range)
    }

    @Test
    fun aLineThatIsOrWasAFenceATableOrHtmlReadsEverything() {
        assertNull(afterTyping("``", 2, "`"))
        assertNull(afterTyping("~~", 2, "~"))
        assertNull(afterTyping("  ```kotlin", 11, "x"))
        assertNull(afterDeleting("```", 2, 3))
        assertNull(afterDeleting("~~~", 2, 3))
        assertNull(afterTyping("a | b", 0, "|"))
        assertNull(afterDeleting("| a | b", 0, 1))
        assertNull(afterTyping("<di", 3, "v"))
        assertNull(afterTyping("</di", 4, "v"))
        assertNull(afterTyping("<!-", 3, "-"))
        assertNull(afterTyping("<?", 2, "x"))
        assertNull(afterDeleting("<div>", 0, 1))
    }

    @Test
    fun aLessThanSignThatStartsNoTagReadsOnlyItsLine() {
        assertEquals(0 until 4, afterTyping("< a", 3, "b"))
        assertEquals(0 until 3, afterTyping("<1", 2, "x"))
        assertEquals(0 until 1, afterTyping("", 0, "<"))
    }

    @Test
    fun aLineThatBecomesOrStopsBeingAQuoteReadsEverything() {
        assertNull(afterTyping("ab", 0, ">"))
        assertNull(afterDeleting("> ab", 0, 1))
        assertEquals(0 until 5, afterTyping("> ab", 4, "c"))
    }

    @Test
    fun aQuoteThatMayHoldAnotherBlockReadsEverything() {
        assertNull(afterTyping("> > a", 5, "b"))
        assertNull(afterTyping("> ```", 5, "k"))
        assertNull(afterTyping("> ~~~", 5, "k"))
        assertNull(afterTyping("> | a", 5, "b"))
        assertNull(afterTyping("> <div", 6, ">"))
    }

    @Test
    fun anEditThatTouchesARawBlockReadsEverything() {
        val text = "ab [x] cd"
        val spans = listOf(raw("[x]", 3))

        // Right before it, inside it and right after it.
        assertNull(afterTyping(text, 3, "z", spans))
        assertNull(afterTyping(text, 4, "z", spans))
        assertNull(afterTyping(text, 6, "z", spans))
        assertNull(afterDeleting(text, 3, 4, spans))
        assertNull(afterDeleting(text, 6, 7, spans))
        // One character away from it on either side, and a character taken out right
        // before it: the line is read again, and the raw piece in it with the line.
        assertEquals(0 until 10, afterTyping(text, 1, "z", spans))
        assertEquals(0 until 10, afterTyping(text, 8, "z", spans))
        assertEquals(0 until 8, afterDeleting(text, 2, 3, spans))
    }

    @Test
    fun aNewLineReadsTheParagraphUpToTheEmptyLinesAroundIt() {
        //                0123 4 567 89
        val text = "ab\n\ncd\nef\n\ngh"
        assertEquals(4 until 10, afterTyping(text, 5, "\n"))
        assertEquals(0 until 3, afterTyping("ab", 1, "\n"))
        // A line of spaces ends a paragraph like an empty one.
        assertEquals(6 until 12, afterTyping("ab\n  \ncd\nef\n \ngh", 7, "\n"))
    }

    @Test
    fun aDeletedLineEndReadsTheParagraphUpToTheEmptyLinesAroundIt() {
        val text = "ab\n\ncd\nef\n\ngh"
        assertEquals(4 until 8, afterDeleting(text, 6, 7))
    }

    @Test
    fun aNewLineInAQuoteReadsEverything() {
        assertNull(afterTyping("> ab", 3, "\n"))
        assertNull(afterDeleting("> ab\n> cd", 4, 5))
    }

    @Test
    fun aNewLineInAParagraphThatTouchesARawBlockReadsEverything() {
        //                01 2 345 6789
        val text = "x\n\nab\ncd\nef"
        // A raw block that ends where the paragraph starts, and one that starts where it ends.
        assertNull(afterTyping(text, 7, "\n", listOf(raw("\n\n", 1))))
        assertNull(afterTyping(text, 7, "\n", listOf(MarkupStyleRange(MarkupStyle.Passthrough(""), 12, 12))))
        // Raw blocks in other paragraphs do not count.
        assertEquals(3 until 12, afterTyping(text, 7, "\n", listOf(raw("x", 0))))
        assertEquals(0 until 3, afterTyping("ab\n\n[x]", 1, "\n", listOf(raw("[x]", 4))))
    }

    // ---- isEditStrictlyInsideCodeFenceBody ------------------------------------------

    //                   01 234 5 678 901 2345
    private val note = "x\n```\nab\ncd\n```"
    private val fence = raw("```\nab\ncd\n```", 2)

    private fun typedInFence(text: String, span: MarkupStyleRange, at: Int, typed: String): Boolean =
        SmartParseRange.isEditStrictlyInsideCodeFenceBody(
            span = span,
            previousText = text,
            newText = text.substring(0, at) + typed + text.substring(at),
            changeOrigin = at,
            rawLengthDifference = typed.length,
        )

    private fun deletedInFence(text: String, span: MarkupStyleRange, from: Int, to: Int): Boolean =
        SmartParseRange.isEditStrictlyInsideCodeFenceBody(
            span = span,
            previousText = text,
            newText = text.removeRange(from, to),
            changeOrigin = from,
            rawLengthDifference = from - to,
        )

    @Test
    fun typingInTheCodeOfAFenceIsInsideIt() {
        assertTrue(typedInFence(note, fence, 6, "z"))
        assertTrue(typedInFence(note, fence, 7, "z"))
        assertTrue(typedInFence(note, fence, 11, "z"))
        assertTrue(typedInFence(note, fence, 8, "\n"))
    }

    @Test
    fun typingOnTheOpeningOrClosingLineIsNotInsideIt() {
        assertFalse(typedInFence(note, fence, 5, "k"))
        assertFalse(typedInFence(note, fence, 2, "z"))
        assertFalse(typedInFence(note, fence, 12, "z"))
        assertFalse(typedInFence(note, fence, 15, "z"))
        assertFalse(typedInFence(note, fence, 1, "z"))
    }

    @Test
    fun deletingCodeIsInsideItAndDeletingTheLastLineEndIsNot() {
        assertTrue(deletedInFence(note, fence, 6, 7))
        assertTrue(deletedInFence(note, fence, 10, 11))
        assertTrue(deletedInFence(note, fence, 8, 9))
        assertFalse(deletedInFence(note, fence, 11, 12))
        assertFalse(deletedInFence(note, fence, 5, 6))
    }

    @Test
    fun onlyAFenceWhoseSourceIsWhatTheTextShowsCounts() {
        assertFalse(typedInFence(note, MarkupStyleRange(MarkupStyle.Bold, 2, 15), 7, "z"))
        assertFalse(typedInFence(note, fence.copy(end = fence.end + 1), 7, "z"))
        assertFalse(typedInFence("x\n<div>\nab\n</div>", raw("<div>\nab\n</div>", 2), 9, "z"))
        assertTrue(typedInFence("x\n~~~\nab\ncd\n~~~", raw("~~~\nab\ncd\n~~~", 2), 7, "z"))
    }

    @Test
    fun aFenceWithNoClosingLineHasNoInside() {
        assertFalse(typedInFence("```\nabc", raw("```\nabc", 0), 5, "z"))
        assertFalse(typedInFence("```", raw("```", 0), 3, "z"))
    }

    @Test
    fun anEditThatMakesOrUnmakesAFenceLineIsNotInsideIt() {
        //                    0123 456 7 890
        val withTicks = "```\n``\ncd\n```"
        val span = raw(withTicks, 0)
        assertFalse(typedInFence(withTicks, span, 6, "`"))
        assertTrue(typedInFence(withTicks, span, 6, "a"))
        assertTrue(typedInFence(withTicks, span, 4, "a"))

        val withTildes = "```\n~~\ncd\n```"
        assertFalse(typedInFence(withTildes, raw(withTildes, 0), 6, "~"))
        assertTrue(typedInFence(withTildes, raw(withTildes, 0), 6, "`"))

        val indented = "```\n \t``\ncd\n```"
        assertFalse(typedInFence(indented, raw(indented, 0), 8, "`"))

        // A line of the code that was a fence line before the edit.
        val inner = "````\n~~~\ncd\n````"
        assertFalse(deletedInFence(inner, raw(inner, 0), 7, 8))
        assertFalse(typedInFence(inner, raw(inner, 0), 8, "x"))
    }

    @Test
    fun aNewLineThatLeavesAFenceLineBelowItIsNotInsideIt() {
        //                 0123 4567 8 901
        val text = "```\na~~~\ncd\n```"
        assertFalse(typedInFence(text, raw(text, 0), 5, "\n"))
        assertTrue(typedInFence(text, raw(text, 0), 10, "\n"))
    }

    @Test
    fun joiningALineWithAFenceLineBelowItIsNotInsideIt() {
        //                  0123 456 7890 123
        val text = "````\nab\n~~~\n````"
        assertFalse(deletedInFence(text, raw(text, 0), 7, 8))
        val plain = "````\nab\ncd\n````"
        assertTrue(deletedInFence(plain, raw(plain, 0), 7, 8))
    }

    // ---- suppressInlineStylesInRanges -----------------------------------------------

    private fun suppress(spans: List<MarkupStyleRange>, vararg by: MarkupStyleRange) =
        SmartParseRange.suppressInlineStylesInRanges(spans, by.toList())

    @Test
    fun aStyleIsTakenOffARawBlockOfSeveralLines() {
        val bold = MarkupStyleRange(MarkupStyle.Bold, 0, 20)
        val result = suppress(listOf(bold), raw("```\nab\n```", 5))
        assertEquals(listOf(MarkupStyleRange(MarkupStyle.Bold, 0, 5), MarkupStyleRange(MarkupStyle.Bold, 15, 20)), result)
    }

    @Test
    fun aStyleThatReachesAroundARawPieceInALineStays() {
        val italic = MarkupStyleRange(MarkupStyle.Italic, 2, 9)
        assertEquals(listOf(italic), suppress(listOf(italic), raw("[x]", 4)))
        assertEquals(listOf(italic), suppress(listOf(italic), raw("[x]", 2)))
        assertEquals(listOf(italic), suppress(listOf(italic), raw("[x]", 6)))
    }

    @Test
    fun aStyleThatOnlyPartlyCoversARawPieceIsTakenOffIt() {
        val italic = MarkupStyleRange(MarkupStyle.Italic, 2, 6)
        assertEquals(listOf(MarkupStyleRange(MarkupStyle.Italic, 2, 4)), suppress(listOf(italic), raw("[x]", 4)))
        assertEquals(listOf(MarkupStyleRange(MarkupStyle.Italic, 4, 6)), suppress(listOf(italic), raw("[x]", 1)))
    }

    @Test
    fun aStyleIsTakenOffACodeSpanEvenWhenItReachesAroundIt() {
        val bold = MarkupStyleRange(MarkupStyle.Bold, 0, 9)
        val code = MarkupStyleRange(MarkupStyle.InlineCode, 3, 6)
        assertEquals(
            listOf(MarkupStyleRange(MarkupStyle.Bold, 0, 3), MarkupStyleRange(MarkupStyle.Bold, 6, 9)),
            suppress(listOf(bold), code),
        )
    }

    @Test
    fun headingsCodeAndBlockStylesAreLeftAlone() {
        val block = raw("```\nab\n```", 5)
        val kept = listOf(
            MarkupStyleRange(MarkupStyle.H2, 0, 20),
            MarkupStyleRange(MarkupStyle.InlineCode, 0, 20),
            MarkupStyleRange(MarkupStyle.BulletList, 0, 20),
            MarkupStyleRange(MarkupStyle.Blockquote, 0, 20),
            raw("[x]", 6),
        )
        assertEquals(kept, suppress(kept, block))
    }

    @Test
    fun everyRawPieceIsAppliedInTurn() {
        val bold = MarkupStyleRange(MarkupStyle.Bold, 0, 30)
        val result = suppress(listOf(bold), raw("```\nab\n```", 2), raw("```\ncd\n```", 15))
        assertEquals(
            listOf(
                MarkupStyleRange(MarkupStyle.Bold, 0, 2),
                MarkupStyleRange(MarkupStyle.Bold, 12, 15),
                MarkupStyleRange(MarkupStyle.Bold, 25, 30),
            ),
            result,
        )
    }
}
