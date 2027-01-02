package com.denser.hyphen.field

import androidx.compose.ui.text.TextLayoutResult
import com.denser.hyphen.ui.HyphenPaging
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Page turns in the real field, with the layout of a real note. */
class PagingFieldTest {

    private val note = buildString {
        append("# A long note\n\n")
        repeat(40) { n ->
            if (n % 8 == 0) append("## Part ${n / 8 + 1}\n\n")
            append("Paragraph $n has **bold** text and enough words to wrap over more than one line of the narrow page, ")
            append("so that pages end in the middle of paragraphs.\n\n")
            if (n % 5 == 2) append("- one\n- [ ] two\n- three\n\n")
            if (n % 9 == 4) append("```\ncode $n\nmore code\n```\n\n")
        }
        append("The last line.\n")
    }

    /** The lines of [layout] shown whole with the view at [scroll]. */
    private fun whole(layout: TextLayoutResult, scroll: Int, viewport: Int): IntRange? {
        val lines = (0 until layout.lineCount).filter {
            layout.getLineTop(it) >= scroll - 0.5f && layout.getLineBottom(it) <= scroll + viewport + 0.5f
        }
        return if (lines.isEmpty()) null else lines.first()..lines.last()
    }

    @Test
    fun pagingForwardShowsEveryLineWholeAndEndsAtTheEnd() = withField(note, FieldKind.HyphenEink) {
        val layout = assertNotNull(layout(), "the field has laid its text out")
        val viewport = viewport
        assertTrue(layout.size.height > viewport * 5, "the note is several pages long")

        var shownUpTo = -1
        var pages = 0
        while (true) {
            val here = scrolled
            val lines = assertNotNull(whole(layout, here, viewport), "page at $here shows whole lines")
            assertTrue(lines.first <= shownUpTo + 1, "no line is skipped before page at $here: shown up to $shownUpTo, starts at ${lines.first}")
            shownUpTo = maxOf(shownUpTo, lines.last)
            pages++
            val following = HyphenPaging.next(layout, here, viewport)
            if (following == here) break
            // Every page but the last starts exactly at a line's top.
            if (following < layout.size.height - viewport) {
                val line = layout.getLineForVerticalPosition(following.toFloat() + 1f)
                assertEquals(following, layout.getLineTop(line).toInt(), "page at $following starts at the top of a line")
            }
            pageDown()
            assertEquals(following, scrolled, "the field scrolls to where the page starts")
            assertTrue(pages < 200)
        }
        assertEquals(layout.lineCount - 1, shownUpTo, "the last line was shown")
        assertTrue(pages >= 6, "pages: $pages")
        assertEquals(pages, HyphenPaging.position(layout, scrolled, viewport).second, "the count of pages")
        assertEquals(pages, HyphenPaging.position(layout, scrolled, viewport).first, "the last page is showing")
        assertEquals(1, HyphenPaging.position(layout, 0, viewport).first)
    }

    @Test
    fun pagingBackReachesTheStart() = withField(note, FieldKind.HyphenEink) {
        val layout = assertNotNull(layout())
        repeat(100) { pageDown() }
        assertEquals(layout.size.height - viewport, scrolled, "at the end")
        var steps = 0
        while (scrolled > 0) {
            val before = scrolled
            pageUp()
            assertTrue(scrolled < before, "a page up moves")
            assertTrue(before - scrolled <= viewport, "by no more than a page")
            steps++
            assertTrue(steps < 200)
        }
        assertTrue(steps >= 5, "steps: $steps")
        pageUp()
        assertEquals(0, scrolled)
    }

    @Test
    fun aPageTurnChangesTheScreenOnce() = withField(note, FieldKind.HyphenEink) {
        manualFrames()
        repeat(60) { nextFrame() }
        var last = pixels()
        pageDown()
        var changes = 0
        repeat(120) {
            nextFrame()
            val now = pixels()
            if (!now.contentEquals(last)) changes++
            last = now
        }
        assertEquals(1, changes, "screen changes after one page turn")
    }
}
