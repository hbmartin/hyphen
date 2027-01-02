package com.denser.hyphen.markdown

import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.model.SpanOrigin
import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.state.SaveCheck
import com.denser.hyphen.testing.Edit
import com.denser.hyphen.testing.EditorDriver
import com.denser.hyphen.testing.EditorRules
import com.denser.hyphen.testing.SaveMode
import com.denser.hyphen.testing.StyleName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Addresses that are links because of their text: `https://…`, `www.…` and e-mail
 * addresses, with nothing around them or in angle brackets.
 */
class AddressesTest {

    private fun links(source: String): List<String> {
        val state = HyphenTextState(source)
        return state.spans.filter { it.style is MarkupStyle.Link }.sortedBy { it.start }.map {
            "${state.text.substring(it.start, it.end)} -> ${(it.style as MarkupStyle.Link).url}"
        }
    }

    private fun email(text: String): String? {
        val at = text.indexOf('@')
        return Addresses.emailAround(text, at, 0, text.length)?.let { text.substring(it.first, it.last + 1) }
    }

    private fun typed(source: String, at: Int, text: String): HyphenTextState {
        val driver = EditorDriver(source)
        text.forEachIndexed { index, c -> driver.apply(Edit.Insert(at + index, c.toString())) }
        return driver.state
    }

    private fun assertKeepsEveryRule(source: String, vararg edits: Edit) {
        for (mode in SaveMode.entries) {
            assertEquals(emptyList(), EditorRules.checkOpenSave(source, mode).brokenRules(), "$mode $source")
        }
        assertNull(EditorRules.checkScript(source, edits.toList() + listOf(Edit.Undo, Edit.Redo)), source)
    }

    // ---- how an address is spelled ---------------------------------------------------

    @Test
    fun anEmailAddressIsFoundAroundItsAtSign() {
        assertEquals("user@example.com", email("user@example.com"))
        assertEquals("a.b-c_d+e@x-y.example.org", email("a.b-c_d+e@x-y.example.org"))
        assertEquals("user@example.com", email("(user@example.com)"))
        assertEquals("user@example.com", email("to user@example.com."), "the period after it is not part of it")
        assertEquals("u@a.co", email("\u00e9u@a.co"), "only ASCII letters and digits")
        assertEquals("1@2.3a", email("1@2.3a"))
    }

    @Test
    fun whatIsNotAnEmailAddress() {
        assertNull(email("@example.com"), "nothing before the @")
        assertNull(email("user@example"), "no period after the @")
        assertNull(email("user@example.com-"), "ends with a hyphen")
        assertNull(email("user@example.com_"), "ends with an underscore")
        assertNull(email("user@example.c1"), "ends with a digit")
        assertNull(email("user@"), "nothing after the @")
        assertNull(email("a@b.c@d.ee"), "a second @ right after: not from the first one")
        assertNull(email("user@ example.com"))
    }

    @Test
    fun theSearchStaysInsideTheGivenStretch() {
        val text = "ab@cd.ef"
        assertEquals(1 until 8, Addresses.emailAround(text, 2, 1, 8))
        assertNull(Addresses.emailAround(text, 2, 2, 8), "nothing before the @ inside the stretch")
        assertNull(Addresses.emailAround(text, 2, 0, 5), "the period is outside the stretch")
        assertEquals(0 until 8, Addresses.emailAround("ab@cd.ef.", 2, 0, 9), "a period at the very end is left out")
    }

    @Test
    fun aWholeTextIsOrIsNotOneEmailAddress() {
        assertTrue(Addresses.isEmail("user@example.com", 0, 16))
        assertTrue(Addresses.isEmail("x user@example.com y", 2, 18))
        assertTrue(!Addresses.isEmail("x user@example.com y", 1, 18), "a space is in it")
        assertTrue(!Addresses.isEmail("user@example.com.", 0, 17))
        assertTrue(!Addresses.isEmail("a@b.cd e@f.gh", 0, 13))
        assertTrue(!Addresses.isEmail("example.com", 0, 11))
    }

    @Test
    fun whereATextGoesWhenItStandsBare() {
        fun bare(text: String) = Addresses.bareAddressOf(text, 0, text.length)
        assertEquals("https://example.com/a", bare("https://example.com/a"))
        assertEquals("HTTP://EXAMPLE.COM", bare("HTTP://EXAMPLE.COM"))
        assertEquals("http://www.example.com/docs", bare("www.example.com/docs"))
        assertEquals("http://WWW.example.com", bare("WWW.example.com"))
        assertEquals("mailto:user@example.com", bare("user@example.com"))
        assertEquals("mailto:www.user@example.com", bare("www.user@example.com"), "an e-mail address before anything else")
        assertNull(bare("example.com"))
        assertNull(bare("ftp://example.com"))
        assertNull(bare("mailto:user@example.com"))
        assertNull(bare("https://example.com/a b"), "no spaces")
        assertNull(bare(""))
        assertNull(Addresses.bareAddressOf("abc", 2, 1))
        assertNull(Addresses.bareAddressOf("abc", 0, 9))
        assertEquals("http://www.a.bc", Addresses.bareAddressOf("x www.a.bc y", 2, 10))
    }

    @Test
    fun whereATextGoesInAngleBrackets() {
        fun angle(text: String) = Addresses.angleAddressOf(text, 0, text.length)
        assertEquals("https://example.com", angle("https://example.com"))
        assertEquals("mailto:user@example.com", angle("mailto:user@example.com"))
        assertEquals("mailto:user@example.com", angle("user@example.com"))
        assertNull(angle("www.example.com"), "no scheme, so brackets make no link of it")
        assertNull(angle("https://a b"))
        assertNull(angle("https://a\nb"))
        assertNull(angle(""))
        assertNull(Addresses.angleAddressOf("abc", 0, 9))
    }

    // ---- reading a file -----------------------------------------------------------------

    @Test
    fun aWwwAddressIsALinkThatStartsWithHttp() {
        assertEquals(listOf("www.example.com/docs -> http://www.example.com/docs"), links("see www.example.com/docs today"))
        assertEquals(emptyList(), links("see ftp://example.com/x today"), "other schemes stay text")
    }

    @Test
    fun anEmailAddressIsALinkThatWritesMail() {
        assertEquals(listOf("user@example.com -> mailto:user@example.com"), links("write to user@example.com today"))
        assertEquals(
            listOf("a_b.c+d@x-y.example.org -> mailto:a_b.c+d@x-y.example.org", "z@q.io -> mailto:z@q.io"),
            links("a_b.c+d@x-y.example.org. (z@q.io)"),
        )
        assertEquals(listOf("b.c@d.ee -> mailto:b.c@d.ee"), links("a@b.c@d.ee"), "as GitHub reads it")
    }

    @Test
    fun anAddressInAngleBracketsLosesTheBracketsOnScreen() {
        val state = HyphenTextState("<me@example.com> and <https://e.com/p>")
        assertEquals("me@example.com and https://e.com/p", state.text)
        assertEquals(
            listOf(
                MarkupStyleRange(MarkupStyle.Link("mailto:me@example.com"), 0, 14, SpanOrigin("<", ">")),
                MarkupStyleRange(MarkupStyle.Link("https://e.com/p"), 19, 34, SpanOrigin("<", ">")),
            ),
            state.spans.sortedBy { it.start },
        )
        assertEquals("<me@example.com> and <https://e.com/p>", state.toMarkdownRewritingEveryBlock())
    }

    @Test
    fun anAddressInsideAStyleIsALinkAndInsideCodeOrALinkIsNot() {
        assertEquals(
            listOf("user@example.com -> mailto:user@example.com", "a@b.co -> mailto:a@b.co", "e@f.gg -> u"),
            links("_user@example.com_ **a@b.co** `c@d.ee` [e@f.gg](u)"),
        )
        assertEquals(listOf("a@b.co -> mailto:a@b.co", "c@d.ee -> mailto:c@d.ee"), links("# mail a@b.co\n\n- c@d.ee\n"))
    }

    @Test
    fun aCharacterWrittenWithABackslashIsInNoAddress() {
        // GitHub links both of these in full. Here the backslash says "only a character",
        // for an address as for every other marker. The file is saved as it was.
        assertEquals(emptyList(), links("user\\@example.com"))
        assertEquals(listOf("b@c.de -> mailto:b@c.de"), links("a\\.b@c.de"))
        for (source in listOf("user\\@example.com\n", "a\\.b@c.de\n")) assertKeepsEveryRule(source, Edit.Insert(0, "x"))
    }

    @Test
    fun filesWithAddressesKeepEveryRule() {
        val sources = listOf(
            "see www.example.com/docs today\n",
            "write to user@example.com today\n",
            "<https://example.com/path> and <me@example.com>\n",
            "**a@b.co** and _www.x.org_ and (c@d.ee).\n",
            "- a@b.co\n- www.b.cd\n\n> e@f.gg\n",
            "www.user@example.com WWW.x@b.cd www.@b.cd\n",
        )
        for (source in sources) assertKeepsEveryRule(source, Edit.Insert(0, "x"), Edit.Insert(3, "y"))
    }

    // ---- editing ------------------------------------------------------------------------

    @Test
    fun anAddressBecomesALinkWhileItIsTyped() {
        val www = typed("see \n", 4, "www.a.co/x")
        assertEquals(listOf(MarkupStyleRange(MarkupStyle.Link("http://www.a.co/x"), 4, 14)), www.spans)
        assertEquals("see www.a.co/x\n", www.toMarkdown())
        assertEquals(SaveCheck.Matches, www.checkSave())

        val mail = typed("to \n", 3, "a.b@c.de")
        assertEquals(listOf(MarkupStyleRange(MarkupStyle.Link("mailto:a.b@c.de"), 3, 11)), mail.spans)
        assertEquals("to a.b@c.de\n", mail.toMarkdown())
        assertEquals(SaveCheck.Matches, mail.checkSave())
    }

    @Test
    fun everyKeyOfATypedAddressReopensAsShown() {
        fun script(at: Int, text: String) = text.mapIndexed { index, c -> Edit.Insert(at + index, c.toString()) }
        assertNull(EditorRules.checkScript("see \n", script(4, "www.a.co/x,y")))
        assertNull(EditorRules.checkScript("to \n", script(3, "a.b@c.de.fg")))
        assertNull(EditorRules.checkScript("see \n", script(4, "http://a.co.uk/x,y")))
    }

    @Test
    fun aLetterTypedAfterThePeriodThatEndedAnAddressMakesItLonger() {
        // `www.a.` is a link to `www.a`; the letter after the period is typed one place
        // beyond that link and still belongs to it.
        val driver = EditorDriver("see www.a. now\n")
        assertEquals(listOf(MarkupStyleRange(MarkupStyle.Link("http://www.a"), 4, 9)), driver.state.spans)
        driver.apply(Edit.Insert(10, "c"))
        assertEquals(listOf(MarkupStyleRange(MarkupStyle.Link("http://www.a.c"), 4, 11)), driver.state.spans)
    }

    @Test
    fun anEditedAddressGoesWhereItsNewTextSays() {
        val driver = EditorDriver("to u@a.co now\n")
        driver.apply(Edit.Insert(5, "x"))
        assertEquals(listOf(MarkupStyleRange(MarkupStyle.Link("mailto:u@xa.co"), 3, 10)), driver.state.spans)
        driver.apply(Edit.Delete(4, 5))
        assertEquals(emptyList(), driver.state.spans, "without its @ it is text")
        driver.apply(Edit.Insert(4, "@"))
        assertEquals(listOf(MarkupStyleRange(MarkupStyle.Link("mailto:u@xa.co"), 3, 10)), driver.state.spans)
    }

    @Test
    fun anAddressInBracketsThatIsEditedIsReadAgainWithoutThem() {
        // Its brackets said where it ended. Edited, it is an address by its text alone.
        val driver = EditorDriver("to <u@a.co> now\n")
        driver.apply(Edit.Insert(5, "x"))
        assertEquals(listOf(MarkupStyleRange(MarkupStyle.Link("mailto:u@xa.co"), 3, 10)), driver.state.spans.toList())
        assertEquals("to u@xa.co now\n", driver.state.toMarkdown())
        assertEquals(SaveCheck.Matches, driver.state.checkSave())

        val spaced = EditorDriver("to <https://a.co> now\n")
        spaced.apply(Edit.Insert(12, " "))
        assertEquals("to https://a .co now\n", spaced.state.text)
        assertEquals(SaveCheck.Matches, spaced.state.checkSave())
        assertNull(EditorRules.checkScript("to <u@a.co> now\n", listOf(Edit.Delete(4, 5), Edit.Insert(4, "@"), Edit.Insert(3, "y"), Edit.Insert(11, "z"))))
    }

    @Test
    fun typingBesideAnAddressInBracketsKeepsThem() {
        val driver = EditorDriver("to <u@a.co> now\n")
        driver.apply(Edit.Insert(9, "x"))
        driver.apply(Edit.Insert(3, "y"))
        assertEquals("to y<u@a.co>x now\n", driver.state.toMarkdown())
        assertEquals(SaveCheck.Matches, driver.state.checkSave())
    }

    @Test
    fun clearingStylesLeavesAnAddressALink() {
        val driver = EditorDriver("to **u@a.co** and *www.b.cd* now\n")
        driver.apply(Edit.ClearStyles(0, 24))
        assertEquals(
            listOf(
                MarkupStyleRange(MarkupStyle.Link("mailto:u@a.co"), 3, 9),
                MarkupStyleRange(MarkupStyle.Link("http://www.b.cd"), 14, 22),
            ),
            driver.state.spans.sortedBy { it.start },
        )
        assertEquals("to u@a.co and www.b.cd now\n", driver.state.toMarkdown())
        assertEquals(SaveCheck.Matches, driver.state.checkSave())
    }

    @Test
    fun aLinkMadeInTheEditorIsWrittenBareOnlyWhenItsTextSaysWhereItGoes() {
        fun saved(text: String, url: String): String =
            MarkdownSerializer.serialize(text, listOf(MarkupStyleRange(MarkupStyle.Link(url), 0, text.length)))
        assertEquals("www.a.co", saved("www.a.co", "http://www.a.co"))
        assertEquals("[www.a.co](https://www.a.co)", saved("www.a.co", "https://www.a.co"))
        assertEquals("u@a.co", saved("u@a.co", "mailto:u@a.co"))
        assertEquals("[u@a.co](mailto:v@a.co)", saved("u@a.co", "mailto:v@a.co"))
        assertEquals("[mailto:u@a.co](mailto:u@a.co)", saved("mailto:u@a.co", "mailto:u@a.co"))
    }

    @Test
    fun anAddressThatIsALinkByItsText() {
        fun byText(text: String, url: String, origin: SpanOrigin?) =
            MarkdownSerializer.isAddressByItsText(MarkupStyleRange(MarkupStyle.Link(url), 0, text.length, origin), text)
        assertTrue(byText("www.a.co", "http://www.a.co", null))
        assertTrue(byText("u@a.co", "mailto:u@a.co", SpanOrigin("<", ">")))
        assertTrue(!byText("www.a.co", "http://www.a.co", SpanOrigin("<", ">")), "brackets make no link of www")
        assertTrue(!byText("u@a.co", "mailto:u@a.co", SpanOrigin("[", "](mailto:u@a.co)")), "written with brackets: it keeps its address")
        assertTrue(!byText("u@a.co", "mailto:other@a.co", null))
        assertTrue(!MarkdownSerializer.isAddressByItsText(MarkupStyleRange(MarkupStyle.Bold, 0, 6), "u@a.co"))
    }

    // ---- one tilde ----------------------------------------------------------------------

    @Test
    fun oneTildeOnEachSideStrikesTextAndIsSavedAsOne() {
        val state = HyphenTextState("~gone~ stays\n")
        assertEquals("gone stays\n", state.text)
        assertEquals(listOf(MarkupStyleRange(MarkupStyle.Strikethrough, 0, 4, SpanOrigin("~", "~"))), state.spans)
        assertEquals("~gone~ stays\n", state.toMarkdownRewritingEveryBlock())
    }

    @Test
    fun oneTildeWorksAnywhereInAParagraph() {
        fun struck(source: String): List<String> = HyphenTextState(source).let { state ->
            state.spans.filter { it.style == MarkupStyle.Strikethrough }.sortedBy { it.start }
                .map { state.text.substring(it.start, it.end) }
        }
        assertEquals(listOf("gone"), struck("a ~gone~ stays"))
        assertEquals(listOf("two"), struck("~~two~~ first"), "two tildes at the start still work")
        assertEquals(listOf("gone", "two"), struck("a ~gone~ stays ~~two~~"))
        assertEquals(listOf("a", "b"), struck("~*a*~ *~b~*"))
        assertEquals(listOf("y"), struck("x~y~z"))
        assertEquals(emptyList(), struck("~5 and ~10"), "a tilde before a word opens and closes nothing")
        assertEquals(emptyList(), struck("~ d ~"))
        assertEquals(emptyList(), struck("~~"))
    }

    @Test
    fun theTwoSidesMustBeAlike() {
        for (source in listOf("~a~~", "~~b~", "~~~c~~~")) {
            val state = HyphenTextState(source)
            assertEquals(source, state.text, source)
            assertEquals(emptyList(), state.spans.filter { it.style == MarkupStyle.Strikethrough }, source)
        }
    }

    @Test
    fun textStruckWithOneTildeKeepsItWhileEdited() {
        val driver = EditorDriver("a ~gone~ b\n")
        driver.apply(Edit.Insert(4, "x"))
        assertEquals("a ~goxne~ b\n", driver.state.toMarkdown())
        assertEquals(SaveCheck.Matches, driver.state.checkSave())
        for (source in listOf("~gone~ stays\n", "a ~gone~ stays ~~two~~\n", "~*a*~ *~b~*\n")) {
            assertKeepsEveryRule(source, Edit.Insert(1, "x"), Edit.ToggleStyle(0, 3, StyleName.Bold))
        }
    }

    @Test
    fun aTildePairTypedInTheEditorStrikes() {
        val state = typed("a b\n", 2, "~x~")
        assertEquals("a xb\n", state.text)
        assertEquals(MarkupStyle.Strikethrough, state.spans.single().style)
        assertEquals(SaveCheck.Matches, state.checkSave())
    }

    @Test
    fun anAddressInBracketsMayHoldANoBreakSpace() {
        assertEquals("https://a.co/b\u00A0c", Addresses.angleAddressOf("https://a.co/b\u00A0c", 0, 16))
        assertNull(Addresses.angleAddressOf("https://a.co/b c", 0, 16))
        assertNull(Addresses.angleAddressOf("https://a.co/b\tc", 0, 16))
        assertNull(Addresses.angleAddressOf("https://a.co/b\u007Fc", 0, 16))
        // The reader takes an HTML tag inside the brackets as part of the address.
        assertEquals("https://a.co/<br>c", Addresses.angleAddressOf("https://a.co/<br>c", 0, 18))

        for (source in listOf("see <https://example.com/a\u00A0b> x\n", "see <https://example.com/<br>b> x\n")) {
            val state = HyphenTextState(source)
            assertEquals(source, state.toMarkdownRewritingEveryBlock(), source)
            assertNull(EditorRules.checkScript(source, listOf(Edit.Delete(13, 24), Edit.Insert(0, "q"), Edit.Insert(30, "w"))), source)
        }
    }

    @Test
    fun anAddressTypedIntoARawBlockIsNoLink() {
        val cases = listOf(
            "<div class=\"x\">\n#tag user@example.com\n</div>\n" to
                listOf(Edit.ToggleStyle(17, 17, StyleName.Checkbox), Edit.ToggleStyle(17, 17, StyleName.Checkbox), Edit.Insert(20, "z")),
        )
        for ((source, script) in cases) assertNull(EditorRules.checkScript(source, script), source)
    }

    @Test
    fun markersTypedInsideAnAddressThatLeaveNoStyleEdgeBehind() {
        // `*i*` typed inside italic text: while the stars are there the address ends at
        // them, and once they are gone nothing cuts it.
        val driver = EditorDriver("*see www.example.com now*\n")
        driver.apply(Edit.Insert(15, "*i*"))
        assertEquals("see www.examplei.com now\n", driver.state.text)
        assertEquals(
            MarkupStyleRange(MarkupStyle.Link("http://www.examplei.com"), 4, 20),
            driver.state.spans.single { it.style is MarkupStyle.Link },
        )
        assertEquals(SaveCheck.Matches, driver.state.checkSave())
    }

    // ── an address next to the edge of a style ─────────────────────────────────

    @Test
    fun aLetterTypedBeforeABoldAddressIsNotPartOfIt() {
        // The file then says `x**a@b.co**`: the marker stands between the letter and the
        // address. The editor's own text says `xa@b.co`.
        val mail = EditorDriver("**a@b.co** b\n")
        mail.apply(Edit.Insert(0, "x"))
        assertEquals("x**a@b.co** b\n", mail.state.toMarkdown())
        assertEquals(MarkupStyle.Link("mailto:a@b.co"), mail.state.spans.single { it.style is MarkupStyle.Link }.style)
        assertEquals(1, mail.state.spans.single { it.style is MarkupStyle.Link }.start)

        val web = EditorDriver("**https://a.co** b\n")
        web.apply(Edit.Insert(0, "x"))
        assertEquals(MarkupStyleRange(MarkupStyle.Link("https://a.co"), 1, 13), web.state.spans.single { it.style is MarkupStyle.Link })
        web.apply(Edit.Backspace(1))
        assertEquals(MarkupStyleRange(MarkupStyle.Link("https://a.co"), 0, 12), web.state.spans.single { it.style is MarkupStyle.Link })

        val www = EditorDriver("**www.b.co** b\n")
        www.apply(Edit.Insert(0, "x"))
        assertEquals(MarkupStyleRange(MarkupStyle.Link("http://www.b.co"), 1, 9), www.state.spans.single { it.style is MarkupStyle.Link })
    }

    @Test
    fun editsNextToStyledAddressesKeepEveryRule() {
        val cases = listOf(
            "**https://a.co** b\n" to listOf(Edit.Insert(0, "x"), Edit.Backspace(1), Edit.Insert(12, "y"), Edit.Backspace(13)),
            "**a@b.co** b\n" to listOf(Edit.Insert(0, "x"), Edit.Insert(8, "m"), Edit.Insert(8, ".")),
            "a@b.co **c** d\n" to listOf(Edit.Backspace(7), Edit.Insert(6, " ")),
            "see *a*@b.co and `u`@c.de\n" to listOf(Edit.Insert(4, "x"), Edit.Insert(0, "y")),
            "[t](u)@b.co x\n" to listOf(Edit.Insert(0, "q"), Edit.Insert(2, "w")),
            "a **b** c@d.ee\n" to listOf(Edit.Delete(3, 4), Edit.Insert(3, " ")),
        )
        for ((source, script) in cases) assertNull(EditorRules.checkScript(source, script), source)
    }

    // ── the stretches of plain text an address is looked for in ───────────────

    @Test
    fun stretchesThatTouchAreOneRun() {
        val stretches = JetBrainsMarkdownEngine.Stretches()
        stretches.add(2, 5)
        stretches.add(5, 9)
        stretches.add(12, 14)
        stretches.add(14, 14)
        val runs = ArrayList<Pair<Int, Int>>()
        stretches.forEachRun { from, to -> runs.add(from to to) }
        assertEquals(listOf(2 to 9, 12 to 14), runs)
    }

    @Test
    fun stretchesCanBeTakenBackToAMark() {
        val stretches = JetBrainsMarkdownEngine.Stretches()
        stretches.add(0, 3)
        val mark = stretches.mark()
        stretches.add(3, 6)
        stretches.add(8, 9)
        stretches.backTo(mark)
        stretches.add(10, 12)
        val runs = ArrayList<Pair<Int, Int>>()
        stretches.forEachRun { from, to -> runs.add(from to to) }
        assertEquals(listOf(0 to 3, 10 to 12), runs)
    }

    @Test
    fun manyStretchesAreKept() {
        val stretches = JetBrainsMarkdownEngine.Stretches()
        for (i in 0 until 100) stretches.add(i * 3, i * 3 + 2)
        var count = 0
        stretches.forEachRun { from, to ->
            assertEquals(count * 3, from)
            assertEquals(count * 3 + 2, to)
            count++
        }
        assertEquals(100, count)
    }

    @Test
    fun stretchesAddedOutOfOrderComeBackInOrder() {
        val stretches = JetBrainsMarkdownEngine.Stretches()
        stretches.add(10, 12)
        stretches.add(0, 3)
        stretches.add(3, 5)
        stretches.add(11, 15)
        val runs = ArrayList<Pair<Int, Int>>()
        stretches.forEachRun { from, to -> runs.add(from to to) }
        assertEquals(listOf(0 to 5, 10 to 15), runs)
    }
}
