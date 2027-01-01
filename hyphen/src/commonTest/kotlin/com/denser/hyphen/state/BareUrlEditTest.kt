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
}
