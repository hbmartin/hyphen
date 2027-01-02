package com.denser.hyphen.state

import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.testing.Edit
import com.denser.hyphen.testing.EditScript
import com.denser.hyphen.testing.EditorDriver
import com.denser.hyphen.testing.EditorRules
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Math is kept as it is written. `$a*b*c$` and the lines between two `$$` are shown as
 * source and saved as they are: the stars and underscores of a formula are no emphasis.
 * Nothing is drawn as math.
 */
class MathProtectionTest {

    private fun raw(source: String): List<String> =
        HyphenTextState(source).spans.mapNotNull { (it.style as? MarkupStyle.Passthrough)?.rawMarkdown }

    private fun styles(state: HyphenTextState): List<String> =
        state.spans.filter { it.style !is MarkupStyle.Passthrough && it.style !is MarkupStyle.Escaped }
            .sortedBy { it.start }
            .map { "${it.style::class.simpleName}@${it.start}..${it.end}" }

    /** Opens [source], runs [script], checks every rule on the way, and returns what would be saved. */
    private fun saved(source: String, vararg script: String): String {
        val edits = script.map(EditScript::decode)
        assertNull(EditorRules.checkScript(source, edits), "$source ${script.toList()}")
        val state = HyphenTextState(source)
        val driver = EditorDriver(state)
        edits.forEach(driver::apply)
        return state.toMarkdown()
    }

    // ---- reading ---------------------------------------------------------------------------

    @Test
    fun mathInALineIsKeptAsItIsWritten() {
        val source = "Euler: \$e^{i\\pi} + 1 = 0\$ and a product \$a*b*c\$ and a subscript \$x_i + y_i\$.\n"
        val state = HyphenTextState(source)
        assertEquals(source, state.text)
        assertEquals(listOf("\$e^{i\\pi} + 1 = 0\$", "\$a*b*c\$", "\$x_i + y_i\$"), raw(source))
        assertEquals(emptyList(), styles(state))
    }

    @Test
    fun theLinesBetweenTwoDoubleDollarsAreKeptAsTheyAreWritten() {
        val source = "\$\$\n\\int_0^1 x^2 \\, dx = \\frac{1}{3}\n\$\$\n\ntext *after*\n"
        val state = HyphenTextState(source)
        assertEquals(listOf("\$\$\n\\int_0^1 x^2 \\, dx = \\frac{1}{3}\n\$\$"), raw(source))
        assertEquals(listOf("Italic@45..50"), styles(state))
        assertEquals(listOf("\$\$ a*b*c \$\$"), raw("\$\$ a*b*c \$\$ on one line\n"))
    }

    @Test
    fun amountsOfMoneyAreText() {
        assertEquals(emptyList(), raw("costs \$5 and \$10 today\n"))
        assertEquals(emptyList(), raw("a \$ b \$ c\n"), "a space after the first or before the last")
        assertEquals(emptyList(), raw("US\$5 or 5\$US\n"), "a letter before the first or after the last")
        assertEquals(emptyList(), raw("\\\$5 and \\\$10\n"), "written with a backslash")
        val state = HyphenTextState("costs \$5 and \$10, *really*\n")
        assertEquals(listOf("Italic@18..24"), styles(state))
    }

    @Test
    fun mathIsFoundInsideOtherBlocksAndStyles() {
        assertEquals(listOf("\$h_1\$"), raw("# \$h_1\$ heading\n"))
        assertEquals(listOf("\$x^2\$", "\$a_1\$"), raw("> \$x^2\$ in a quote\n> - \$a_1\$ item\n"))
        assertEquals(listOf("\$a_b\$"), raw("**bold \$a_b\$ _c_**\n"))
        assertEquals(listOf("\$a_1\$"), raw("- [ ] \$a_1\$ task\n"))
    }

    @Test
    fun codeAndLinksComeFirst() {
        assertEquals(emptyList(), raw("`\$a\$` is code\n"))
        assertEquals(emptyList(), raw("[\$a\$](u) is a link\n"))
        assertEquals(listOf("![\$b\$](i.png)"), raw("![\$b\$](i.png)\n"), "an image is kept whole")
        assertEquals(listOf("\$`a`\$"), raw("\$`a`\$ the other way GitHub writes it\n"))
        assertEquals(listOf("```math\na*b*c\n```"), raw("```math\na*b*c\n```\n"))
    }

    @Test
    fun everyFileShapeIsSavedAsItWasInBothModes() {
        val sources = listOf(
            "Euler: \$e^{i\\pi} + 1 = 0\$ and \$a*b*c\$ and \$x_i + y_i\$.\n",
            "\$\$\n\\int_0^1 x^2 \\, dx\n\$\$\n\ntext *after*\n",
            "costs \$5 and \$10 today\n",
            "**bold \$a_b\$ _c_** and `\$code\$` and \\\$5 *x* \$y\$\n",
            "> \$x^2\$ in a quote\n> - \$a_1\$ item\n",
            "# \$h_1\$ heading\n",
            "*\$a\$* and \$b\$*c* and *d*\$e\$\n",
            "\$a\$_b_ and \\*\$x\$\n",
            "[x \$a\$ y](u) z\n",
            "\$\$\na\n\nb\n\$\$\n",
        )
        for (source in sources) {
            val state = HyphenTextState(source)
            assertEquals(source, state.toMarkdown(), source)
            assertEquals(source, state.toMarkdownRewritingEveryBlock(), source)
            assertEquals(SaveCheck.Matches, state.checkSave(), source)
        }
    }

    // ---- what a marker next to a dollar sign changes -----------------------------------------

    @Test
    fun aDollarSignRightAfterAMarkerStartsNoMath() {
        // In the file a star stands before the `$`. On screen the `$` starts the line.
        for (source in listOf("*\$a\$* x\n", "**\$a\$** x\n", "*x*\$a\$ b\n", "~~\uD83D\uDE00~~\$a\$ b\n", "\\*\$x\$ c\n", "**>\$x\$** c\n")) {
            assertEquals(emptyList(), raw(source), source)
            val shown = HyphenTextState(source).text
            assertNull(EditorRules.checkScript(source, listOf(Edit.Insert(shown.length - 1, "y"))), source)
            val driver = EditorDriver(source)
            driver.apply(Edit.Insert(shown.length - 1, "y"))
            assertTrue(driver.state.spans.none { it.style is MarkupStyle.Passthrough }, source)
        }
    }

    @Test
    fun aDollarSignRightBeforeAMarkerStillEndsMath() {
        // In the file a star follows the second `$`. On screen a letter does.
        for (source in listOf("\$a\$*b* c\n", "\$a\$**b** c\n", "\$a\$<u>b</u> c\n", "\$a\$[b](u) c\n", "x \$a\$`b` c\n", "*x \$a\$*b c\n")) {
            assertEquals(listOf("\$a\$"), raw(source), source)
            val shown = HyphenTextState(source).text
            assertNull(EditorRules.checkScript(source, listOf(Edit.Insert(shown.length - 1, "y"))), source)
            val driver = EditorDriver(source)
            driver.apply(Edit.Insert(shown.length - 1, "y"))
            assertEquals(listOf("\$a\$"), driver.state.spans.mapNotNull { (it.style as? MarkupStyle.Passthrough)?.rawMarkdown }, source)
        }
    }

    @Test
    fun anUnderscoreIsAWordCharacterSoItEndsNoMath() {
        assertEquals(emptyList(), raw("\$a\$_b_ c\n"))
        assertEquals("\$a\$_b_ cy\n", saved("\$a\$_b_ c\n", "insert 6 \"y\""))
    }

    @Test
    fun mathIsNotReadInsideTheTextOfALink() {
        assertEquals("[x \$a\$ y](u) zy\n", saved("[x \$a\$ y](u) z\n", "insert 9 \"y\""))
        val driver = EditorDriver("[x \$a\$ y](u) z\n")
        driver.apply(Edit.Insert(9, "y"))
        assertTrue(driver.state.spans.none { it.style is MarkupStyle.Passthrough })
    }

    // ---- typing ------------------------------------------------------------------------------

    @Test
    fun mathThatIsTypedIsKeptAsItIsTyped() {
        assertEquals("a \$x_1\$ b\n", saved("a b\n", "insert 2 \"\$x_1\$ \""))
        // The stars are italic until the formula is closed, and are its stars again then.
        assertEquals(
            "a \$x*y*z\$ b\n",
            saved("a b\n", "insert 2 \"\$\"", "insert 3 \"x*y*z\"", "insert 6 \"\$\"", "insert 7 \" \""),
        )
    }

    @Test
    fun closingAFormulaOverSeveralLinesGivesItsStarsBack() {
        // `a*b*c` is italic until the second `$$` is typed. Then it is a formula again.
        val driver = EditorDriver("x\n")
        for (step in listOf("insert 1 \"\\n\"", "insert 2 \"\$\$\"", "enter 4", "insert 5 \"a*b*c\"", "enter 8", "insert 9 \"\$\$\"")) {
            driver.apply(EditScript.decode(step))
        }
        assertEquals("x\n\$\$\na*b*c\n\$\$\n", driver.state.text)
        assertEquals("x\n\$\$\na*b*c\n\$\$\n", driver.state.toMarkdown())
        assertEquals(SaveCheck.Matches, driver.state.checkSave())
        assertEquals(listOf("\$\$\na*b*c\n\$\$"), driver.state.spans.mapNotNull { (it.style as? MarkupStyle.Passthrough)?.rawMarkdown })
    }

    @Test
    fun takingADollarSignAwayAndPuttingItBackKeepsTheFile() {
        val source = "\$\$\na*b*c\n\$\$\n\nz\n"
        assertEquals(source, saved(source, "backspace 2", "insert 1 \"\$\""))
        assertEquals(source, saved(source, "backspace 2", "undo"))
    }

    @Test
    fun mathOnTwoLinesIsFoundWhenItsSecondDollarSignIsTyped() {
        val driver = EditorDriver("\$a\nb c\n")
        driver.apply(Edit.Insert(4, "\$"))
        assertEquals(listOf("\$a\nb\$"), driver.state.spans.mapNotNull { (it.style as? MarkupStyle.Passthrough)?.rawMarkdown })
        assertNull(EditorRules.checkScript("\$a\nb c\n", listOf(Edit.Insert(4, "\$"), Edit.Insert(0, "x"), Edit.Backspace(1))))
    }

    @Test
    fun aDollarSignThatWouldStartMathInTheFileIsSavedWithABackslash() {
        // The star was written with a backslash, and the editor reads no math after it.
        assertEquals("\\\$a\\*\$ b\n", saved("a\\* b\n", "insert 0 \"\$\"", "insert 3 \"\$\""))
        // Code between two dollar signs is one of GitHub's ways to write math.
        assertEquals("\\\$`a`\\\$ b\n", saved("\$ `a`\$ b\n", "backspace 2"))
    }

    // ---- styles ------------------------------------------------------------------------------

    @Test
    fun aStyleIsNotPutInsideMath() {
        assertEquals("a \$x\$ b\n", saved("a \$x\$ b\n", "style 2 5 Italic"))
        assertEquals("**a** \$x\$ **b**\n", saved("a \$x\$ b\n", "style 0 7 Bold"))
        assertEquals("\$\$\na\n*yb*c\n\$\$\n\nz\n", saved("\$\$\na*b*c\n\$\$\n\nz\n", "insert 5 \"y\"", "enter 4", "style 4 4 H2"))
    }

    @Test
    fun aStyleAroundAmountsOfMoneyIsAStyle() {
        assertEquals("costs **\$5** and \$10 today\n", saved("costs \$5 and \$10 today\n", "style 6 8 Bold"))
    }
}
