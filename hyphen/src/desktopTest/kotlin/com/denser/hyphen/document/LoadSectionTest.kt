package com.denser.hyphen.document

import com.denser.hyphen.markdown.MarkdownProcessor
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A section read off the calling thread, for the sections about to scroll into view, is
 * the section that reading it directly gives.
 */
class LoadSectionTest {

    @AfterTest
    fun restoreParser() {
        MarkdownProcessor.beforeRead = null
    }

    private val note = buildString {
        append("---\ntitle: Note\n---\n\n")
        repeat(12) { append("## Part $it\n\nSome **bold** text with a [link][ref] and a footnote[^n] in part $it.\n\n- one\n- two\n\n") }
        append("| a | b |\n| - | - |\n| 1 | 2 |\n\n")
        append("[ref]: https://example.com/ref\n\n[^n]: The note.\n")
    }

    private fun document() = HyphenDocument(note, sectionSize = 200).also { assertTrue(it.sectionCount > 4, "sections: ${it.sectionCount}") }

    @Test
    fun aSectionLoadedAheadIsTheSectionReadDirectly() = runBlocking {
        val ahead = document()
        val direct = document()
        assertEquals(direct.sectionCount, ahead.sectionCount)
        for (index in 0 until ahead.sectionCount) {
            assertFalse(ahead.isLoaded(index))
            val loaded = ahead.loadSection(index)
            val read = direct.section(index)
            assertTrue(ahead.isLoaded(index))
            assertEquals(read.text, loaded.text, "text of section $index")
            assertEquals(read.spans.toList(), loaded.spans.toList(), "styles of section $index")
            assertEquals(read.toMarkdown(), loaded.toMarkdown(), "source of section $index")
            assertNull(loaded.parseFailure)
        }
        assertEquals(note, ahead.toMarkdown())
    }

    @Test
    fun theNoteSavesUnchangedWhicheverSectionsWereLoadedAhead() = runBlocking {
        for (step in 1..3) {
            val document = document()
            for (index in 0 until document.sectionCount step step) document.loadSection(index)
            assertEquals(note, document.toMarkdown(), "every ${step}th section loaded")
        }
    }

    @Test
    fun aSectionThatIsLoadedIsGivenBackAsItIs() = runBlocking {
        val document = document()
        val read = document.section(2)
        assertSame(read, document.loadSection(2), "after a direct read")
        val loaded = document.loadSection(3)
        assertSame(loaded, document.loadSection(3), "after a load")
        assertSame(loaded, document.section(3))
    }

    @Test
    fun onlyTheFirstSectionReadsFrontMatter() = runBlocking {
        val document = document()
        val first = document.loadSection(0)
        assertTrue(first.toMarkdown().startsWith("---\ntitle: Note\n---"))
        assertEquals(1, first.spans.count { it.start == 0 && first.text.startsWith("---\ntitle: Note\n---") }, "front matter is one raw block")
        // The same lines further down are a rule, a heading and a rule: not front matter.
        val second = HyphenDocument("first\n\n" + "x".repeat(300) + "\n\n---\ntitle: Note\n---\n\nlast\n", sectionSize = 100)
        val last = second.loadSection(second.sectionCount - 1)
        assertEquals(HyphenDocument(second.toMarkdown(), sectionSize = 100).section(second.sectionCount - 1).spans.toList(), last.spans.toList())
        assertEquals("first\n\n" + "x".repeat(300) + "\n\n---\ntitle: Note\n---\n\nlast\n", second.toMarkdown())
    }

    @Test
    fun aSectionLoadedAheadDrawsReferencesDefinedInAnother() = runBlocking {
        val document = document()
        document.shareReferences()
        val withLink = (0 until document.sectionCount).first { document.loadSection(it).text.contains("link") }
        val state = document.loadSection(withLink)
        assertTrue(state.referenceLinks.isNotEmpty(), "the definition is in the last section")
        assertEquals("https://example.com/ref", state.referenceLinks.first().url)
        assertTrue(state.footnotes.isNotEmpty())
    }

    @Test
    fun aSectionReadByAnotherCallerInTheMeantimeWins() = runBlocking {
        val document = document()
        val target = 2
        val source = document.section(target).toMarkdown()
        val fresh = document()
        var other: com.denser.hyphen.state.HyphenTextState? = null
        // While the text of the section is being read in the background, it is read directly.
        MarkdownProcessor.beforeRead = { text ->
            if (other == null && !fresh.isLoaded(target) && text.toString().trim() == source.trim()) {
                MarkdownProcessor.beforeRead = null
                other = fresh.section(target)
            }
        }
        val loaded = fresh.loadSection(target)
        assertTrue(other != null, "the section was read while it was being loaded")
        assertSame(other, loaded, "the state that was adopted first is the section's")
        assertSame(other, fresh.section(target))
        assertEquals(note, fresh.toMarkdown())
    }

    @Test
    fun anEditInASectionLoadedAheadIsSavedAndUndone() = runBlocking {
        val document = document()
        val index = 1
        val state = document.loadSection(index)
        val before = document.toMarkdown()
        document.apply(index) { section, _ -> section.insertText("!") }
        assertTrue(document.toMarkdown() != before)
        document.undo()
        assertEquals(before, document.toMarkdown())
        assertSame(state, document.section(index))
    }
}
