package com.denser.hyphen.state

import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.testing.Edit
import com.denser.hyphen.testing.EditorDriver
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A bare URL is a link because of its text. Editing the text must never leave a link that
 * shows one address and opens another.
 */
class BareUrlEditTest {

    private fun edited(source: String, vararg edits: Edit): HyphenTextState {
        val driver = EditorDriver(source)
        edits.forEach(driver::apply)
        return driver.state
    }

    private fun links(state: HyphenTextState): List<Pair<String, String>> =
        state.spans.filter { it.style is MarkupStyle.Link }.sortedBy { it.start }
            .map { state.text.substring(it.start, it.end) to (it.style as MarkupStyle.Link).url }

    @Test
    fun typingInsideTheSchemeRemovesTheLink() {
        val state = edited("see https://example.com now\n", Edit.Insert(6, "x"))
        assertEquals("see htxtps://example.com now\n", state.toMarkdown())
        assertEquals(emptyList(), links(state))
    }

    @Test
    fun typingInsideThePathFollowsTheText() {
        val state = edited("see https://example.com/ab now\n", Edit.Insert(25, "x"))
        assertEquals("see https://example.com/axb now\n", state.toMarkdown())
        assertEquals(listOf("https://example.com/axb" to "https://example.com/axb"), links(state))
    }

    @Test
    fun deletingInsideTheUrlFollowsTheText() {
        val state = edited("see https://example.com/ab now\n", Edit.Backspace(26))
        assertEquals("see https://example.com/a now\n", state.toMarkdown())
        assertEquals(listOf("https://example.com/a" to "https://example.com/a"), links(state))
    }

    @Test
    fun typingAtTheEndExtendsTheLink() {
        val state = edited("https://example.com\n", Edit.Insert(19, "/"), Edit.Insert(20, "a"))
        assertEquals("https://example.com/a\n", state.toMarkdown())
        assertEquals(listOf("https://example.com/a" to "https://example.com/a"), links(state))
    }

    @Test
    fun typingALetterRightBeforeTheUrlRemovesTheLink() {
        // "xhttps://example.com" is not a link in GFM.
        val state = edited("see https://example.com\n", Edit.Insert(4, "x"))
        assertEquals("see xhttps://example.com\n", state.toMarkdown())
        assertEquals(emptyList(), links(state))
    }

    @Test
    fun replacingPartOfTheUrlFollowsTheText() {
        val state = edited("https://example.com/old\n", Edit.Replace(20, 23, "new"))
        assertEquals("https://example.com/new\n", state.toMarkdown())
        assertEquals(listOf("https://example.com/new" to "https://example.com/new"), links(state))
    }

    @Test
    fun anotherUrlOnTheSameLineIsLeftAlone() {
        val state = edited("https://a.example and https://b.example\n", Edit.Insert(2, "x"))
        assertEquals("htxtps://a.example and https://b.example\n", state.toMarkdown())
        assertEquals(listOf("https://b.example" to "https://b.example"), links(state))
    }

    @Test
    fun aLinkWithItsOwnTextKeepsItsAddress() {
        val state = edited("see [the site](https://example.com) now\n", Edit.Insert(6, "x"))
        assertEquals("see [thxe site](https://example.com) now\n", state.toMarkdown())
        assertEquals(listOf("thxe site" to "https://example.com"), links(state))
    }

    @Test
    fun typingElsewhereOnTheLineKeepsTheLink() {
        val state = edited("see https://example.com now\n", Edit.Insert(0, "x"))
        assertEquals("xsee https://example.com now\n", state.toMarkdown())
        assertEquals(listOf("https://example.com" to "https://example.com"), links(state))
    }

    // ---- clearing styles: the text left behind is an address like any other ---------------

    private fun cleared(source: String, start: Int, end: Int): HyphenTextState {
        val state = edited(source, Edit.ClearStyles(start, end))
        assertEquals(SaveCheck.Matches, state.checkSave(), "the cleared text reopens as shown")
        return state
    }

    @Test
    fun clearingALinkWhoseTextIsAnAddressLeavesALinkToThatAddress() {
        val state = cleared("[https://example.com](https://example.com \"Docs\")\n", 0, 19)
        assertEquals("https://example.com\n", state.toMarkdown())
        assertEquals(listOf("https://example.com" to "https://example.com"), links(state))
    }

    @Test
    fun theLinkLeftBehindGoesWhereItsTextSays() {
        // The text is one address and the link went to another. A file with the text alone
        // links to what it says.
        val state = cleared("[https://a.example](https://b.example)\n", 0, 17)
        assertEquals("https://a.example\n", state.toMarkdown())
        assertEquals(listOf("https://a.example" to "https://a.example"), links(state))
    }

    @Test
    fun clearingTheStartOfSuchALinkLeavesAnAddressAndTheRestOfTheLink() {
        val state = cleared("see [https://example.com](https://example.com) now\n", 4, 14)
        assertEquals("see https://ex[ample.com](https://example.com) now\n", state.toMarkdown())
        assertEquals(listOf("https://ex" to "https://ex", "ample.com" to "https://example.com"), links(state))
    }

    @Test
    fun clearingTheEndOfSuchALinkLeavesPlainText() {
        val state = cleared("see [https://example.com](https://example.com) now\n", 14, 23)
        assertEquals("see [https://ex](https://example.com)ample.com now\n", state.toMarkdown())
        assertEquals(listOf("https://ex" to "https://example.com"), links(state))
    }

    @Test
    fun clearingALinkWithOtherTextLeavesNoLink() {
        val state = cleared("see [the site](https://example.com) now\n", 4, 12)
        assertEquals("see the site now\n", state.toMarkdown())
        assertEquals(emptyList(), links(state))
    }

    @Test
    fun clearingACodeSpanAroundAnAddressLeavesALink() {
        val state = cleared("run `https://a.example/x` twice\n", 4, 23)
        assertEquals("run https://a.example/x twice\n", state.toMarkdown())
        assertEquals(listOf("https://a.example/x" to "https://a.example/x"), links(state))
    }

    @Test
    fun clearingPartOfACodeSpanLeavesNoHalfAddress() {
        // "https:" alone is no address, and the rest is still code.
        val state = cleared("run `https://a.example/x` twice\n", 4, 10)
        assertEquals("run https:`//a.example/x` twice\n", state.toMarkdown())
        assertEquals(emptyList(), links(state))
    }

    @Test
    fun anAddressOutsideTheClearedTextGetsNoSecondLink() {
        val state = cleared("https://a.example and `https://b.example`\n", 22, 39)
        assertEquals("https://a.example and https://b.example\n", state.toMarkdown())
        assertEquals(
            listOf("https://a.example" to "https://a.example", "https://b.example" to "https://b.example"),
            links(state),
        )
    }

    @Test
    fun clearingOverSeveralParagraphsFindsTheAddressInEach() {
        val source = "`https://a.example`\n\nplain\n\n- item `https://b.example`\n"
        val state = cleared(source, 0, 50)
        assertEquals("https://a.example\n\nplain\n\n- item https://b.example\n", state.toMarkdown())
        assertEquals(
            listOf("https://a.example" to "https://a.example", "https://b.example" to "https://b.example"),
            links(state),
        )
    }

    @Test
    fun clearingCodeWithoutAnAddressAddsNothing() {
        val state = cleared("a `code` b\n", 0, 8)
        assertEquals("a code b\n", state.toMarkdown())
        assertEquals(emptyList(), state.spans)
    }
}
