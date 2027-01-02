package com.denser.hyphen.state

import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.testing.Edit
import com.denser.hyphen.testing.EditorDriver
import com.denser.hyphen.testing.EditorRules
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Styled text that starts like a block. `**###### x**` shows `###### x` in bold; in the
 * file two stars stand before the hashes, so the line is no heading, and typing in it
 * must not make it one. The same for what looks like a list item, a quote, a rule, a
 * fence or a line of HTML. What does not start a block in a file (seven hashes, a number
 * of ten digits) needs no care and gets none.
 */
class BlockStartUnderAStyleTest {

    private val blockStyles = setOf(
        MarkupStyle.H1, MarkupStyle.H2, MarkupStyle.H3, MarkupStyle.H4, MarkupStyle.H5, MarkupStyle.H6,
        MarkupStyle.BulletList, MarkupStyle.OrderedList, MarkupStyle.Blockquote,
        MarkupStyle.CheckboxChecked, MarkupStyle.CheckboxUnchecked,
    )

    /** Types at the end of each line of [source] and at its start, and checks every rule on the way. */
    private fun staysAsItIs(source: String) {
        val shown = HyphenTextState(source).text
        val lineEnd = shown.indexOf('\n').let { if (it == -1) shown.length else it }
        for (script in listOf(
            listOf(Edit.Insert(lineEnd, "y")),
            listOf(Edit.Insert(lineEnd, " "), Edit.Insert(lineEnd + 1, "y")),
            listOf(Edit.Insert(lineEnd, "y"), Edit.Backspace(lineEnd + 1)),
            listOf(Edit.Insert(1, "y")),
        )) {
            assertNull(EditorRules.checkScript(source, script), "$source $script")
            val driver = EditorDriver(source)
            script.forEach(driver::apply)
            assertTrue(driver.state.spans.none { it.style in blockStyles }, "$source $script gave ${driver.state.spans}")
            assertTrue(driver.state.spans.any { it.style == MarkupStyle.Bold }, "$source $script lost its bold")
        }
    }

    @Test
    fun hashesUnderAStyleStartNoHeading() {
        for (hashes in 1..6) staysAsItIs("**${"#".repeat(hashes)} x** z\n")
        staysAsItIs("**#** z\n")
        staysAsItIs("**#\tx** z\n")
        staysAsItIs("**#**\n")
    }

    @Test
    fun sevenHashesAreTextAnyway() {
        val source = "**####### x** z\n"
        staysAsItIs(source)
        assertEquals("####### x z\n", HyphenTextState(source).text)
        staysAsItIs("**#x** z\n")
    }

    @Test
    fun aNumberUnderAStyleStartsNoList() {
        for (number in listOf("0", "1", "9", "10", "123456789")) {
            staysAsItIs("**$number. x** z\n")
            staysAsItIs("**$number) x** z\n")
        }
        staysAsItIs("**1.** z\n")
    }

    @Test
    fun aNumberOfTenDigitsOrOneWithoutASpaceIsTextAnyway() {
        staysAsItIs("**1234567890. x** z\n")
        staysAsItIs("**1.x** z\n")
        staysAsItIs("**1: x** z\n")
        staysAsItIs("**1** z\n")
    }

    @Test
    fun aMarkerUnderAStyleStartsNoListQuoteOrRule() {
        // A star would join the two that open the bold, so the stars are left to other tests.
        for (start in listOf("- x", "+ x", "> x", ">x", "-", "+", "| a |")) staysAsItIs("**$start** z\n")
        for (rule in listOf("- - -", "---", "___", "===", "- -\t-")) staysAsItIs("**$rule**\n")
    }

    @Test
    fun aMarkerWithTextRightAfterItIsTextAnyway() {
        for (start in listOf("-x", "+x", "=x", "-- x", "_x_")) staysAsItIs("**$start** z\n")
    }

    @Test
    fun threeBackticksOrTildesUnderAStyleStartNoFence() {
        staysAsItIs("**~~~ x** z\n")
        staysAsItIs("**~~~**\n")
        staysAsItIs("**~~x** z\n")
        staysAsItIs("**~x** z\n")
    }

    @Test
    fun anAngleBracketUnderAStyleStartsNoLineOfHtml() {
        for (start in listOf("<div>", "</div>", "<!-- c -->", "<?php ?>", "<b>x</b>", "< b", "<1", "<")) {
            staysAsItIs("**$start** z\n")
        }
    }
}
