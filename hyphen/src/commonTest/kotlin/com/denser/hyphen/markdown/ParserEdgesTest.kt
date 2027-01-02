package com.denser.hyphen.markdown

import com.denser.hyphen.model.MarkupStyle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The edges of what the parser reads: link addresses written with brackets and
 * backslashes, the closing hashes of a heading, the spaces inside code, and where a note
 * may be cut between two blocks.
 */
class ParserEdgesTest {

    private fun read(source: String, cursor: Int = 0) =
        MarkdownProcessor.process(source, cursor, emptyList(), escapes = MarkdownProcessor.Escapes.FromFile)

    private fun addressOf(source: String): String {
        val result = assertNotNull(read(source), source)
        val link = result.newSpans.single { it.style is MarkupStyle.Link }
        assertEquals("a", result.cleanText.substring(link.start, link.end), source)
        return (link.style as MarkupStyle.Link).url
    }

    // ── link addresses ──────────────────────────────────────────────────────────────────

    @Test
    fun anAddressInAngleBracketsIsReadWithoutThem() {
        assertEquals("https://x.com/a b", addressOf("[a](<https://x.com/a b>)\n"))
        assertEquals("x", addressOf("[a](<x>)\n"))
    }

    @Test
    fun emptyAngleBracketsAreAnEmptyAddress() {
        assertEquals("", addressOf("[a](<>)\n"))
    }

    @Test
    fun anAddressWithoutABackslashIsTakenAsItIs() {
        assertEquals("https://x.com/a_b?c=d&e=f#g", addressOf("[a](https://x.com/a_b?c=d&e=f#g)\n"))
    }

    @Test
    fun aBackslashBeforeABracketOrABackslashIsNotPartOfTheAddress() {
        assertEquals("https://x.com/a(b)", addressOf("[a](https://x.com/a\\(b\\))\n"))
        assertEquals("https://x.com/a\\b", addressOf("[a](https://x.com/a\\\\b)\n"))
        assertEquals("https://x.com/a>b", addressOf("[a](<https://x.com/a\\>b>)\n"))
        // Two in a row, and one at each end.
        assertEquals("(a)", addressOf("[a](\\(a\\))\n"))
        assertEquals("a()b", addressOf("[a](a\\(\\)b)\n"))
    }

    @Test
    fun aBackslashBeforeAnyOtherCharacterStays() {
        assertEquals("https://x.com/a\\_b", addressOf("[a](https://x.com/a\\_b)\n"))
        assertEquals("a\\*b\\.c", addressOf("[a](a\\*b\\.c)\n"))
    }

    @Test
    fun aBackslashAtTheEndOfAnAddressStays() {
        assertEquals("https://x.com/b\\", addressOf("[a](https://x.com/b\\ \"title\")\n"))
        assertEquals("x\\", addressOf("[a](<x\\\\>)\n"))
    }

    // ── closing hashes of a heading ─────────────────────────────────────────────────────

    private fun heading(source: String): Pair<String, IntRange> {
        val result = assertNotNull(read(source), source)
        val span = result.newSpans.single { it.style is MarkupStyle.H1 || it.style is MarkupStyle.H2 || it.style is MarkupStyle.H3 }
        return result.cleanText to (span.start until span.end)
    }

    @Test
    fun closingHashesAreNotTextOfTheHeading() {
        assertEquals("a\n" to 0..0, heading("# a #\n"))
        assertEquals("a\n" to 0..0, heading("## a ##\n"))
        assertEquals("a\n" to 0..0, heading("### a ###   \n"))
        assertEquals("a b\n" to 0..2, heading("# a b ####\n"))
    }

    @Test
    fun hashesThatTouchTheTextAreText() {
        assertEquals("a#\n" to 0..1, heading("# a#\n"))
        assertEquals("a##\n" to 0..2, heading("# a##\n"))
    }

    @Test
    fun hashesFollowedByTextAreText() {
        assertEquals("a #b\n" to 0..3, heading("# a #b\n"))
        assertEquals("a ##x\n" to 0..4, heading("# a ##x ##\n"))
    }

    @Test
    fun onlyOneSpaceBelongsToTheClosingHashes() {
        assertEquals("a \n" to 0..1, heading("# a  #\n"))
        assertEquals("a  \n" to 0..2, heading("# a   ##\n"))
    }

    @Test
    fun hashesAloneAfterTheMarkerAreTheHeadingsText() {
        // A heading cannot be empty on screen, so these hashes are kept as its text.
        assertEquals("#\n" to 0..0, heading("# #\n"))
        assertEquals(" #\n" to 0..1, heading("#  #\n"))
    }

    // ── spaces inside code ──────────────────────────────────────────────────────────────

    private fun code(source: String): String {
        val result = assertNotNull(read(source), source)
        val span = result.newSpans.single { it.style is MarkupStyle.InlineCode }
        return result.cleanText.substring(span.start, span.end)
    }

    @Test
    fun oneSpaceAtEachEndOfCodeIsPadding() {
        assertEquals("b", code("a ` b ` c\n"))
        assertEquals(" b ", code("a `  b  ` c\n"))
        assertEquals("`", code("a `` ` `` c\n"))
        assertEquals("a`b", code("x `` a`b `` y\n"))
    }

    @Test
    fun codeThatIsOnlySpacesKeepsThemAll() {
        assertEquals("   ", code("a `   ` b\n"))
        assertEquals(" ", code("a ` ` b\n"))
        assertEquals("  ", code("a `  ` b\n"))
    }

    @Test
    fun aSpaceAtOneEndOnlyIsNoPadding() {
        assertEquals(" b", code("a ` b` c\n"))
        assertEquals("b ", code("a `b ` c\n"))
    }

    @Test
    fun codeIsClosedWhenTheCaretIsRightAfterIt() {
        val source = "a `b` c"
        assertTrue(MarkupStyle.InlineCode in assertNotNull(read(source, cursor = 5)).explicitlyClosedStyles)
        assertFalse(MarkupStyle.InlineCode in assertNotNull(read(source, cursor = 4)).explicitlyClosedStyles)
        assertFalse(MarkupStyle.InlineCode in assertNotNull(read(source, cursor = 6)).explicitlyClosedStyles)
        assertFalse(MarkupStyle.InlineCode in assertNotNull(read(source, cursor = 0)).explicitlyClosedStyles)
    }

    // ── where a note may be cut ─────────────────────────────────────────────────────────

    private fun cuts(source: String, opensNote: Boolean = true): List<Int> = MarkdownProcessor.cutPlaces(source, opensNote)

    @Test
    fun aNoteMayBeCutWhereABlockStarts() {
        assertEquals(listOf(3), cuts("a\n\nb\n"))
        assertEquals(listOf(3, 6), cuts("a\n\nb\n\nc\n"))
        assertEquals(emptyList(), cuts("a\nb\n"))
        assertEquals(emptyList(), cuts(""))
        assertEquals(listOf(5), cuts("# a\n\nb\n"))
    }

    @Test
    fun noCutInsideAFenceThatIsNotClosed() {
        assertEquals(emptyList(), cuts("```\ncode\n\nmore\n"))
        assertEquals(emptyList(), cuts("~~~\ncode\n\nmore\n\nand more\n"))
        assertEquals(listOf(14), cuts("```\ncode\n```\n\nb\n"))
        assertEquals(listOf(3), cuts("a\n\n```\ncode\n\nmore\n"))
    }

    @Test
    fun noCutAfterHtmlThatAnEmptyLineDoesNotEnd() {
        for (open in listOf(
            "<!-- open", "<?php", "<![CDATA[", "<!DOCTYPE html", "<script>", "<pre>", "<style>", "<textarea>",
            "<SCRIPT>", "<Pre class=\"x\">", "  <script>", "<pre",
        )) {
            assertEquals(emptyList(), cuts("$open\n\nb\n"), open)
        }
    }

    @Test
    fun aCutAfterHtmlThatIsClosed() {
        for (closed in listOf(
            "<!-- closed -->", "<?php ?>", "<![CDATA[ x ]]>", "<!DOCTYPE html>", "<script>x</script>", "<pre>x</pre>",
            "<style>x</style>", "<textarea>x</textarea>", "<SCRIPT>x</SCRIPT>",
        )) {
            assertEquals(listOf(closed.length + 2), cuts("$closed\n\nb\n"), closed)
        }
    }

    @Test
    fun aCutAfterHtmlThatAnEmptyLineEnds() {
        // A tag that only starts like one of the four, and the common block tags.
        for (html in listOf("<div>", "<scripts>", "<prefix>", "<styled>", "<p>", "<table>")) {
            assertEquals(listOf(html.length + 2), cuts("$html\n\nb\n"), html)
        }
    }

    @Test
    fun aQuoteEndsAtAnEmptyLineWhateverIsOpenInsideIt() {
        assertEquals(listOf(18), cuts("> a\n> ```\n> code\n\nb\n"))
        assertEquals(listOf(13), cuts("> <!-- open\n\nb\n"))
    }

    @Test
    fun noCutAfterAListItemThatEndsInAnOpenFence() {
        assertEquals(emptyList(), cuts("- a\n\n  ```\n  code\n\nb\n"))
        assertEquals(listOf(25), cuts("- a\n\n  ```\n  code\n  ```\n\nb\n"))
    }

    @Test
    fun noCutAfterBlocksNestedDeeperThanIsLookedInto() {
        val shallow = "- ".repeat(5) + "a\n\nb\n"
        assertEquals(listOf(shallow.length - 2), cuts(shallow))
        val deep = "- ".repeat(600) + "a\n\nb\n"
        assertEquals(emptyList(), cuts(deep))
    }

    @Test
    fun frontMatterIsOneBlockAtTheStartOfANoteOnly() {
        val source = "---\na: b\n---\n\nText\n"
        assertEquals(listOf(14), cuts(source))
        // Further down the same lines are a rule, a line of text and another rule.
        assertEquals(listOf(4, 9, 14), cuts(source, opensNote = false))
        val longer = "---\na: b\nc: d\n---\n\nText\n"
        assertEquals(listOf(19), cuts(longer))
        assertEquals(listOf(4, 14, 19), cuts(longer, opensNote = false))
    }

    @Test
    fun noCutInsideARawPiece() {
        assertEquals(emptyList(), cuts("%%a\n\nb%%\n"))
        assertEquals(listOf(7), cuts("%%a%%\n\nb\n"))
    }

    // ── addresses in angle brackets ─────────────────────────────────────────────────────

    private fun links(source: String, cursor: Int = 0): List<Pair<String, String>> {
        val result = read(source, cursor) ?: return emptyList()
        return result.newSpans.filter { it.style is MarkupStyle.Link }
            .map { result.cleanText.substring(it.start, it.end) to (it.style as MarkupStyle.Link).url }
    }

    @Test
    fun anAddressInAngleBracketsIsALinkShownWithoutThem() {
        assertEquals(listOf("https://x.com" to "https://x.com"), links("see <https://x.com> now\n"))
        assertEquals("see https://x.com now\n", read("see <https://x.com> now\n")?.cleanText)
        assertEquals(listOf("HTTP://X.COM" to "HTTP://X.COM"), links("<HTTP://X.COM>\n"))
        assertEquals(listOf("mailto:a@b.co" to "mailto:a@b.co"), links("<mailto:a@b.co>\n"))
    }

    @Test
    fun anAddressOfAnotherKindInAngleBracketsStaysAsWritten() {
        assertEquals(emptyList(), links("see <ftp://x.com/file> now\n"))
        assertEquals(emptyList(), links("see <irc:chat> now\n"))
        val read = read("see <ftp://x.com/file> and **b**\n")
        assertEquals("see <ftp://x.com/file> and b\n", read?.cleanText)
    }

    @Test
    fun aMailAddressInAngleBracketsWritesMail() {
        assertEquals(listOf("a@b.co" to "mailto:a@b.co"), links("write <a@b.co> now\n"))
        assertEquals("write a@b.co now\n", read("write <a@b.co> now\n")?.cleanText)
        // At the very start and the very end of the text.
        assertEquals(listOf("a@b.co" to "mailto:a@b.co"), links("<a@b.co>"))
    }

    @Test
    fun anAddressInsideALinksTextIsThatLinksText() {
        assertEquals(listOf("a@b.co" to "https://x.com"), links("[a@b.co](https://x.com)\n"))
        assertEquals(listOf("www.x.com" to "https://y.com"), links("[www.x.com](https://y.com)\n"))
    }

    @Test
    fun aLinkIsClosedWhenTheCaretIsRightAfterIt() {
        fun closed(source: String, cursor: Int) = assertNotNull(read(source, cursor)).explicitlyClosedStyles

        val inline = "[a](https://x.com) b"
        assertEquals(setOf<MarkupStyle>(MarkupStyle.Link("https://x.com")), closed(inline, 18))
        assertEquals(emptySet(), closed(inline, 17))
        assertEquals(emptySet(), closed(inline, 19))

        val bracketed = "<https://x.com> b"
        assertEquals(setOf<MarkupStyle>(MarkupStyle.Link("https://x.com")), closed(bracketed, 15))
        assertEquals(emptySet(), closed(bracketed, 14))

        val mail = "<a@b.co> b"
        assertEquals(setOf<MarkupStyle>(MarkupStyle.Link("mailto:a@b.co")), closed(mail, 8))
        assertEquals(emptySet(), closed(mail, 7))

        val bold = "**a** b"
        assertEquals(setOf<MarkupStyle>(MarkupStyle.Bold), closed(bold, 5))
        assertEquals(emptySet(), closed(bold, 4))
    }

    // ── struck text ─────────────────────────────────────────────────────────────────────

    private fun struck(source: String): List<String> {
        val result = read(source) ?: return emptyList()
        return result.newSpans.filter { it.style is MarkupStyle.Strikethrough }.map { result.cleanText.substring(it.start, it.end) }
    }

    @Test
    fun textIsStruckByOneTildeOrTwoOnEachSide() {
        assertEquals(listOf("b"), struck("a ~~b~~ c\n"))
        assertEquals(listOf("b"), struck("a ~b~ c\n"))
        assertEquals("a b c\n", read("a ~b~ c\n")?.cleanText)
        assertEquals(listOf("bc"), struck("a ~bc~ d\n"))
    }

    @Test
    fun theTwoSidesMustBeAlike() {
        assertEquals(emptyList(), struck("a ~b~~ c\n"))
        assertEquals(emptyList(), struck("a ~~b~ c\n"))
        assertEquals(emptyList(), struck("a ~~~b~~~ c\n"))
    }

    @Test
    fun tildesWithNothingBetweenThemStrikeNothing() {
        assertEquals(emptyList(), struck("a ~~ c\n"))
        assertEquals(emptyList(), struck("a ~~~~ c\n"))
        assertNull(read("a ~ c\n"))
    }

    // ── a heading with underlined text ──────────────────────────────────────────────────

    @Test
    fun underlineTagsInAHeadingAreReadAsInAParagraph() {
        for (source in listOf("# <u>a</u> b\n", "<u>a</u> b\n", "- <u>a</u> b\n", "> <u>a</u> b\n")) {
            val result = assertNotNull(read(source), source)
            val underlined = result.newSpans.single { it.style is MarkupStyle.Underline }
            assertEquals("a", result.cleanText.substring(underlined.start, underlined.end), source)
            assertFalse("<u>" in result.cleanText, source)
        }
    }

    // ── comments that are not closed ────────────────────────────────────────────────────

    @Test
    fun aCommentIsOpenUntilItsSecondMarker() {
        fun open(text: String) = MarkdownProcessor.hasOpenComment(text)
        assertTrue(open("a %% b\n"))
        assertTrue(open("%%"))
        assertTrue(open("a %%b%% c %% d\n"))
        assertFalse(open("a %%b%% c\n"))
        assertFalse(open("no comment\n"))
        assertFalse(open(""))
        assertFalse(open("50% and 60%\n"))
        // In code the two signs are code.
        assertFalse(open("a `%%` b\n"))
        assertFalse(open("```\n%%\n```\n"))
    }

    // ── reading a part of the text ──────────────────────────────────────────────────────

    @Test
    fun onlyTheLinesOfARangeAreReadAgain() {
        val source = "a **b**\n\nc *d*\n"
        val result = assertNotNull(MarkdownProcessor.process(source, cursorPosition = 0, parseRange = 9..14))
        assertEquals("a **b**\n\nc d\n", result.cleanText)
        val italic = result.newSpans.single()
        assertEquals(MarkupStyle.Italic, italic.style)
        assertEquals("d", result.cleanText.substring(italic.start, italic.end))
        assertEquals(listOf(11..11, 13..13), result.rawDeletions)
    }

    @Test
    fun aRangeWithoutMarkdownIsNoReading() {
        assertNull(MarkdownProcessor.process("a **b**\n\nplain\n", cursorPosition = 0, parseRange = 9..14))
    }

    @Test
    fun theCaretFollowsWhatARangeTakesOut() {
        val source = "x\n\nc *d* e\n"
        val result = assertNotNull(MarkdownProcessor.process(source, cursorPosition = 8, parseRange = 3..10))
        assertEquals("x\n\nc d e\n", result.cleanText)
        assertEquals(6, result.newCursorPosition)
    }

    @Test
    fun textWithoutMarkdownIsNoReading() {
        assertNull(read("Just words.\n"))
        assertNull(read(""))
    }
}
