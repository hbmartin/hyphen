package com.denser.hyphen.oracle

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The oracle decides which saves count as "different text, same meaning", so what it
 * treats as the same is pinned down here.
 */
class HtmlOracleTest {

    private fun same(a: String, b: String) = assertEquals(true, HtmlOracle.sameMeaning(a, b), "$a | $b")
    private fun differ(a: String, b: String) = assertEquals(false, HtmlOracle.sameMeaning(a, b), "$a | $b")

    @Test
    fun otherMarkersForTheSameStyleMeanTheSame() {
        same("*a* __b__\n", "_a_ **b**\n")
        same("* one\n* two\n", "- one\n- two\n")
        same("Title\n=====\n", "# Title\n")
        same("line one\r\nline two\r\n", "line one\nline two\n")
    }

    @Test
    fun aLostOrAddedStyleIsADifferentMeaning() {
        differ("*a*\n", "a\n")
        differ("a\n", "# a\n")
        differ("`code with `**`bold`**` inside`\n", "`code with **bold** inside`\n")
        differ("a\\*b\\*\n", "a*b*\n")
    }

    @Test
    fun changedTextIsADifferentMeaning() {
        differ("one two\n", "one  tw\n")
        differ("1. a\n2. b\n", "3. a\n4. b\n")
        differ("[t](https://a.example)\n", "[t](https://b.example)\n")
    }

    @Test
    fun runsOfOneStyleThatTouchAreOneRun() {
        // The file closes one emphasis and opens the next with nothing between them.
        same("*a**b*\n".let { "_a_*b*\n" }, "*ab*\n")
        same("**a**__b__\n", "**ab**\n")
        assertEquals("<p><em>ab</em></p>\n", HtmlOracle.meaning("_a_*b*\n"))
        // Inside another style too.
        same("~~_a_*b*~~\n", "~~*ab*~~\n")
    }

    @Test
    fun rawHtmlIsComparedAsWritten() {
        // The same characters in raw HTML are content of the file, not styles of the note.
        differ("<del>a</del><del>b</del>\n", "<del>ab</del>\n")
        differ("<textarea></em><em></textarea>\n", "<textarea></textarea>\n")
        differ("a </em><em> b\n", "a  b\n")
    }

    @Test
    fun runsThatDoNotTouchStayApart() {
        differ("_a_ *b*\n", "*a b*\n")
        differ("_a_*b*\n", "*a*b\n")
        differ("_a_**b**\n", "*ab*\n")
    }

    @Test
    fun whichStyleIsInsideWhichDoesNotCount() {
        same("~_a_~_b_", "*~a~b*")
        same("***a**b*", "**_a_**_b_")
        same("**_a_**", "_**a**_")
        same("~~*a*~~*b*", "*~~a~~b*")
        differ("~_a_~_b_", "*~a~ b*")
        differ("~_a_~_b_", "~*ab*~")
        differ("**_a_** b", "_a_ **b**")
    }

    @Test
    fun stylesInsideALinkAreOrderedInsideIt() {
        same("[**_a_**](u)", "[_**a**_](u)")
        same("[~~**a**~~](u)", "[**~~a~~**](u)")
        differ("**[a](u)**", "[a](u)")
        differ("[**a**](u) **b**", "**[a](u) b**")
    }

    @Test
    fun aLineEndBetweenTwoRunsKeepsThemApart() {
        differ("*a*\n*b*", "*a\nb*")
    }
}
