package com.denser.hyphen.markdown

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Where front matter, wiki-links, embeds and comments are found in a text. */
class RawRegionsTest {

    private class Scan(val pieces: List<String>, val result: Int)

    private fun scan(
        text: String,
        code: IntArray = IntArray(0),
        from: Int = 0,
        stopAfterLines: Boolean = false,
        isEscape: (Int) -> Boolean = { true },
    ): Scan {
        val found = ArrayList<Int>()
        val result = RawRegions.scan(text, from, code, isEscape, found, stopAfterLines)
        return Scan(found.chunked(2).map { text.substring(it[0], it[1]) }, result)
    }

    private fun pieces(text: String, code: IntArray = IntArray(0)): List<String> = scan(text, code).pieces

    // ---- front matter ------------------------------------------------------------------

    @Test
    fun frontMatterIsThreeDashesASettingAndThreeDashes() {
        assertEquals(16, RawRegions.frontMatterEnd("---\ntitle: x\n---\nbody"))
        assertEquals(16, RawRegions.frontMatterEnd("---\ntitle: x\n---"))
        assertEquals(7, RawRegions.frontMatterEnd("---\n---\nbody"), "nothing between the two lines")
        val long = "---\ntags:\n  - a\n\n# no heading\n*no emphasis*\n---"
        assertEquals(long.length, RawRegions.frontMatterEnd("$long\n\n# Heading\n"))
        assertEquals(20, RawRegions.frontMatterEnd("---  \ntitle: x\n---  \nbody"), "spaces after the dashes")
        assertEquals(16, RawRegions.frontMatterEnd("---\ntitle: x\n---\n---\n"), "the first closing line ends it")
    }

    @Test
    fun aRuleAtTheTopOfANoteIsNoFrontMatter() {
        val none = listOf(
            "---\n\ntitle: x\n---\n" to "an empty line first",
            "---\nFoo\n---\n" to "no setting",
            "---\n# comment\ntitle: x\n---\n" to "a comment first",
            "---\ntitle: x\n" to "never closed",
            "---\ntitle: x\n...\n" to "dots close nothing",
            "---\ntitle: x\n ---\n" to "the closing line is indented",
            "----\ntitle: x\n---\n" to "four dashes",
            "--- a\ntitle: x\n---\n" to "text after the dashes",
            "text\n---\ntitle: x\n---\n" to "not on the first line",
            "\n---\ntitle: x\n---\n" to "an empty line above",
            "---" to "one line",
            "---\n" to "one line and its end",
            "" to "nothing",
        )
        for ((text, why) in none) assertEquals(-1, RawRegions.frontMatterEnd(text), why)
    }

    @Test
    fun aSettingNameIsWordsWithSingleSeparators() {
        fun name(line: String) = RawRegions.settingNameEnd(line, 0, line.length)
        assertEquals(5, name("title: x"))
        assertEquals(5, name("title:"))
        assertEquals(5, name("title:\tx"))
        assertEquals(12, name("date created: 1"))
        assertEquals(10, name("created_at: 1"))
        assertEquals(6, name("my-key:"))
        assertEquals(6, name("t\u00edtulo: x"))
        assertEquals(2, name("a1: b"))
        assertEquals(1, name("a: b: c"), "the first colon")

        val none = listOf(
            "title : x", "title:x", "_key_: v", "key_: v", "**a**: v", "a*b*: v", "# a: b", "- a: b", " a: b",
            "a  b: c", "a.b: c", "\"a\": b", ": x", "", "title", "a\\_b: c", "[a]: b", "a\uE000: b",
        )
        for (line in none) assertEquals(-1, name(line), line)
        assertEquals(4, RawRegions.settingNameEnd("x\nab: c\ny", 2, 7), "a line inside a text")
    }

    @Test
    fun aClosingLineIsThreeDashesAndSpaces() {
        fun closes(line: String) = RawRegions.isClosingLine(line, 0, line.length)
        assertTrue(closes("---"))
        assertTrue(closes("--- \t"))
        assertFalse(closes("--"))
        assertFalse(closes("----"))
        assertFalse(closes("--- a"))
        assertFalse(closes("..."))
        assertFalse(closes(" ---"))
        assertFalse(closes("-+-"))
        assertFalse(closes("+--"))
        assertFalse(closes("--+"))
    }

    // ---- wiki-links, embeds, comments --------------------------------------------------

    @Test
    fun wikiLinksEmbedsAndCommentsAreFound() {
        assertEquals(
            listOf("[[Page]]", "![[img.png|100]]", "%%hid *x*%%"),
            pieces("a [[Page]] b ![[img.png|100]] c %%hid *x*%% d"),
        )
        assertEquals(listOf("[[a]]", "![[b]]"), pieces("[[a]]![[b]]"))
        assertEquals(listOf("![[a]]"), pieces("!![[a]]"), "one `!` makes the embed")
        assertEquals(listOf("![[a]]"), pieces("![[a]]"), "an embed at the start")
        assertEquals(listOf("%%%%"), pieces("%%%%"), "a comment with nothing in it")
        assertEquals(listOf("%%a%%", "%%b%%"), pieces("%%a%%%%b%%"))
    }

    @Test
    fun aWikiLinkIsOnOneLineWithSomethingBetweenItsBrackets() {
        assertEquals(listOf("[[a|b]]"), pieces("[[a|b]] [[]] [[a\nb]] [[a[b]] [[c]](u) [[d]][r] [[e]"))
        assertEquals(emptyList(), pieces("[[a] ]"))
        assertEquals(emptyList(), pieces("[[a"))
        assertEquals(emptyList(), pieces("[[a]"))
        assertEquals(listOf("[[b]]"), pieces("[[[b]]"), "a bracket before it is text")
        assertEquals(listOf("[[b]]"), pieces("[[b]]]"))
    }

    @Test
    fun aCommentRunsToTheNextPercentSignsOnAnyLine() {
        val found = scan("a %%b\n\n# c\n%% d %% e")
        assertEquals(listOf("%%b\n\n# c\n%%"), found.pieces)
        assertEquals(RawRegions.DONE_OPEN, found.result, "the last two percent signs have none after them")
        assertEquals(RawRegions.DONE, scan("a %%b%% c").result)
        assertEquals(RawRegions.DONE, scan("no comment").result)
        assertEquals(RawRegions.DONE_OPEN, scan("a %% b").result)
        assertEquals(emptyList(), pieces("a %% b"))
        assertEquals(emptyList(), pieces("50% and 60%"))
    }

    @Test
    fun theReadingStopsAfterACommentOfSeveralLinesWhenAsked() {
        val text = "%%a\nb%% [[c]]"
        val stopped = scan(text, stopAfterLines = true)
        assertEquals(7, stopped.result)
        assertEquals(listOf("%%a\nb%%"), stopped.pieces)
        assertEquals(listOf("[[c]]"), scan(text, from = 7, stopAfterLines = true).pieces)
        assertEquals(RawRegions.DONE, scan("%%a b%% [[c]]", stopAfterLines = true).result, "one line: no stop")
    }

    @Test
    fun codeHoldsNoPieces() {
        assertEquals(listOf("[[c]]"), pieces("`[[code]]` and ``a ` %%b%% `` and [[c]]"))
        assertEquals(listOf("[[b]]"), pieces("```\n[[a]]\n```\n[[b]]", code = intArrayOf(0, 13)))
        assertEquals(listOf("[[a]]", "[[c]]"), pieces("[[a]]\n    [[b]]\n[[c]]", code = intArrayOf(6, 15)))
        assertEquals(
            listOf("[[a]]", "[[b]]"),
            pieces("`x [[a]]\n\n[[b]]"),
            "backticks that nothing closes before the paragraph ends are text",
        )
        assertEquals(emptyList(), pieces("`x\n[[a]]`"), "a code span goes over a line end")
        assertEquals(listOf("[[a]]"), pieces("``x` [[a]]"), "one backtick does not close two")
    }

    @Test
    fun anEscapedCharacterStartsNoPiece() {
        assertEquals(listOf("%% c%%"), pieces("\\[[a]] and \\%%b%% c%%"))
        assertEquals(listOf("[[a]]"), pieces("\\\\[[a]]"), "an escaped backslash escapes nothing after it")
        assertEquals(listOf("[[a]]"), scan("\\[[a]]", isEscape = { false }).pieces, "a backslash that is text")
        assertEquals(listOf("[[a]]"), pieces("\\x[[a]]"), "a backslash before a letter escapes nothing")
    }

    @Test
    fun aPlaceIsInsideAPieceBetweenItsEnds() {
        val regions = intArrayOf(2, 6, 10, 12)
        assertEquals(
            listOf(3, 4, 5, 11),
            (0..13).filter { RawRegions.holdsInside(regions, it) },
        )
        assertFalse(RawRegions.holdsInside(IntArray(0), 3))
    }

    @Test
    fun aCommentIsKnownByItsText() {
        assertTrue(RawRegions.isComment("%%a%%"))
        assertTrue(RawRegions.isComment("%%%%"))
        assertTrue(RawRegions.isComment("%%a\nb%%"))
        assertFalse(RawRegions.isComment("%%%"))
        assertFalse(RawRegions.isComment("%%a"))
        assertFalse(RawRegions.isComment("a%%b%%"))
        assertFalse(RawRegions.isComment("%%a%%b"))
        assertFalse(RawRegions.isComment("[[a]]"))
    }

    @Test
    fun aLookTellsWhetherTheScanIsNeeded() {
        assertTrue(RawRegions.mayHoldOne("a [[b"))
        assertTrue(RawRegions.mayHoldOne("a %% b"))
        assertTrue(RawRegions.mayHoldOne("%%"))
        assertTrue(RawRegions.mayHoldOne("a[["))
        assertFalse(RawRegions.mayHoldOne("a [b] 50% [c] %[ [%"))
        assertFalse(RawRegions.mayHoldOne(""))
        assertFalse(RawRegions.mayHoldOne("%"))

        assertTrue(RawRegions.mayHoldCodeBlocks("a\n```\n"))
        assertTrue(RawRegions.mayHoldCodeBlocks("~~~"))
        assertTrue(RawRegions.mayHoldCodeBlocks("a ```b"))
        assertTrue(RawRegions.mayHoldCodeBlocks("a\n    code"))
        assertTrue(RawRegions.mayHoldCodeBlocks("\tcode"))
        assertFalse(RawRegions.mayHoldCodeBlocks("a `b` ``c`` ~~d~~ e\n   three spaces\n"))
        assertFalse(RawRegions.mayHoldCodeBlocks("a    b\tc"))
        assertFalse(RawRegions.mayHoldCodeBlocks(""))
    }
}
