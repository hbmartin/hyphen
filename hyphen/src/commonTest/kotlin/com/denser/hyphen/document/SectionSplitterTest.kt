package com.denser.hyphen.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Cutting a file into sections: where, and that the pieces are the file. */
class SectionSplitterTest {

    private fun split(source: String, limit: Int = 1) = SectionSplitter.split(source, limit)

    @Test
    fun aFileIsCutBetweenItsBlocks() {
        assertEquals(
            listOf("# One\n\n", "para\n\n", "- a\n- b\n\n", "last\n"),
            split("# One\n\npara\n\n- a\n- b\n\nlast\n"),
        )
    }

    @Test
    fun theSectionsPutTogetherAreTheFile() {
        val sources = listOf(
            "# One\n\npara\n\n- a\n- b\n\nlast\n",
            "\n\n\nstarts with empty lines\n\nb",
            "a\r\n\r\nb\r\n\r\n```\r\nx\r\n\r\ny\r\n```\r\n\r\nc\r\n",
            "a\r\rb\r\rc",
            "mixed\r\n\nends\n\r\nhere\n\n",
            "",
            "\n",
            "no cut at all",
        )
        for (source in sources) {
            for (limit in listOf(1, 3, 8, 1000)) {
                assertEquals(source, split(source, limit).joinToString(""), "limit $limit")
            }
        }
    }

    @Test
    fun aFileShorterThanTheLimitIsOneSection() {
        assertEquals(listOf("a\n\nb\n"), split("a\n\nb\n", limit = 6))
        assertEquals(listOf("a\n\n", "b\n"), split("a\n\nb\n", limit = 3))
        assertEquals(listOf(""), split(""))
    }

    @Test
    fun aSectionIsAtLeastTheLimitLongWhereACutIsAllowed() {
        val source = "aa\n\nbb\n\ncc\n\ndd\n\nee\n"
        assertEquals(listOf("aa\n\nbb\n\n", "cc\n\ndd\n\n", "ee\n"), split(source, limit = 5))
        assertEquals(listOf("aa\n\nbb\n\ncc\n\n", "dd\n\nee\n"), split(source, limit = 9))
        assertEquals(listOf(4, 8, 12, 16), SectionSplitter.cuts(source, 1))
        assertEquals(listOf(4, 8, 12, 16), SectionSplitter.cuts(source, 4))
    }

    @Test
    fun aCodeBlockAListAQuoteAndATableAreNeverCut() {
        val blocks = listOf(
            "```\nx\n\ny\n```\n",
            "- a\n\n- b\n\n  under b\n",
            "> a\n\n> b\n",
            "| a | b |\n| - | - |\n| c | d |\n",
            "1. a\n\n   ```\n   x\n\n   y\n   ```\n",
            "<pre>\n\ninside\n\n</pre>\n",
            "<!--\n\ninside\n\n-->\n",
        )
        for (block in blocks) {
            val source = "before\n\n${block}\nafter\n"
            assertEquals(listOf("before\n\n", "$block\n", "after\n"), split(source), block)
        }
    }

    @Test
    fun anHtmlBlockThatEndsAtAnEmptyLineIsCutThere() {
        // Markdown ends a `<div>` block at the first empty line; what follows is a
        // paragraph, and the closing tag a block of its own.
        assertEquals(listOf("<div>\n\n", "inside\n\n", "</div>\n"), split("<div>\n\ninside\n\n</div>\n"))
    }

    @Test
    fun nothingIsCutAfterACodeBlockThatIsNotClosed() {
        assertEquals(listOf("a\n\n", "```\nx\n\ny\n\nz\n"), split("a\n\n```\nx\n\ny\n\nz\n"))
    }

    @Test
    fun twoListsWithOnlyAnEmptyLineBetweenStayTogether() {
        assertEquals(listOf("a\n\n", "- x\n\n1. y\n\n", "b\n"), split("a\n\n- x\n\n1. y\n\nb\n"))
    }

    @Test
    fun windowsAndOldMacLineEndsAreCutAtTheSamePlaces() {
        val unix = "# One\n\npara\n\n- a\n- b\n\nlast\n"
        val expected = split(unix)
        assertEquals(expected.map { it.replace("\n", "\r\n") }, split(unix.replace("\n", "\r\n")))
        assertEquals(expected.map { it.replace("\n", "\r") }, split(unix.replace("\n", "\r")))
    }

    @Test
    fun emptyLinesGoWithTheBlockBeforeThem() {
        val sections = split("a\n\n\n\nb\n\n\nc")
        assertEquals(listOf("a\n\n\n\n", "b\n\n\n", "c"), sections)
        assertTrue(sections.drop(1).all { it.first() != '\n' })
    }

    @Test
    fun aBlockThatIsIndentedStartsNoSection() {
        // Four spaces make a code block, which a file cut there would still read as one,
        // but the rule is kept simple: a section starts at the left edge.
        assertEquals(listOf("a\n\n    code\n\n", "b\n"), split("a\n\n    code\n\nb\n"))
    }
}
