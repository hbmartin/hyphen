package com.denser.hyphen.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Page turns over lines of known heights, without a screen. */
class HyphenPagingTest {

    /** Lines of the given heights, one under the other. */
    private class Lines(heights: List<Int>) {
        val count = heights.size
        private val tops = heights.runningFold(0) { sum, height -> sum + height }
        val top: (Int) -> Float = { tops[it].toFloat() }
        val bottom: (Int) -> Float = { tops[it + 1].toFloat() }
        val height: Int get() = tops.last()

        fun next(scroll: Int, viewport: Int) = HyphenPaging.nextPage(count, top, bottom, scroll, viewport)
        fun previous(scroll: Int, viewport: Int) = HyphenPaging.previousPage(count, top, bottom, scroll, viewport)

        /** The scroll value of every page from the start to the end. */
        fun pages(viewport: Int): List<Int> {
            val all = mutableListOf(0)
            while (true) {
                val following = next(all.last(), viewport)
                if (following <= all.last()) return all
                all += following
            }
        }

        /** The lines shown whole with the view at [scroll]. */
        fun whole(scroll: Int, viewport: Int): List<Int> =
            (0 until count).filter { top(it) >= scroll && bottom(it) <= scroll + viewport }
    }

    private val even = Lines(List(100) { 20 })

    @Test
    fun aPageEndsWithTheLastWholeLine() {
        // 95 pixels show four lines of 20 whole and a part of the fifth.
        assertEquals(80, even.next(0, 95), "the fifth line starts the next page")
        assertEquals(160, even.next(80, 95))
        // A view that holds its lines exactly moves by its own height.
        assertEquals(100, even.next(0, 100))
    }

    @Test
    fun everyLineIsShownWholeOnExactlyOnePageBeforeTheLast() {
        for (viewport in listOf(95, 100, 133, 260)) {
            val pages = even.pages(viewport)
            val shown = HashMap<Int, Int>()
            for (page in pages.dropLast(1)) for (line in even.whole(page, viewport)) shown.merge(line, 1, Int::plus)
            val before = even.whole(pages[pages.size - 2], viewport).last()
            for (line in 0..before) assertEquals(1, shown[line], "line $line with a view of $viewport")
            // The last page shows the end of the note, and with the pages before it every line.
            val last = even.whole(pages.last(), viewport)
            assertEquals(even.count - 1, last.last())
            assertTrue(last.first() <= before + 1, "no line is skipped before the last page")
        }
    }

    @Test
    fun noPageStartsInTheMiddleOfALineExceptTheLast() {
        val mixed = Lines(List(60) { if (it % 7 == 0) 34 else 20 })
        for (viewport in listOf(90, 150, 201)) {
            val pages = mixed.pages(viewport)
            val tops = (0 until mixed.count).map { mixed.top(it).toInt() }.toSet()
            for (page in pages.dropLast(1)) assertTrue(page in tops, "page at $page with a view of $viewport starts at a line")
            assertEquals(mixed.height - viewport, pages.last(), "the last page shows the end of the note")
        }
    }

    @Test
    fun theLastPageStaysWhereItIs() {
        val last = even.height - 95
        assertEquals(last, even.next(last, 95))
        assertEquals(last, even.next(last + 50, 95), "scrolled further than the end")
        assertEquals(last, even.next(last - 10, 95), "less than a page before the end goes to the end")
    }

    @Test
    fun aNoteShorterThanTheViewHasOnePage() {
        val short = Lines(List(3) { 20 })
        assertEquals(0, short.next(0, 200))
        assertEquals(0, short.previous(0, 200))
        assertEquals(listOf(0), short.pages(200))
    }

    @Test
    fun thePageBeforeEndsWithTheLineAboveTheFirstWholeLine() {
        assertEquals(0, even.previous(80, 95), "four lines fit before line 4")
        assertEquals(80, even.previous(160, 95))
        // Scrolled to the middle of a line: the first whole line is the next one.
        assertEquals(20, even.previous(90, 95), "lines 1 to 4 come before line 5")
    }

    @Test
    fun backIsTheWayForthWasForEvenLines() {
        for (viewport in listOf(95, 100, 133)) {
            val pages = even.pages(viewport).dropLast(1)
            for (i in 1 until pages.size) {
                assertEquals(pages[i - 1], even.previous(pages[i], viewport), "back from page $i with a view of $viewport")
            }
        }
    }

    @Test
    fun goingBackAlwaysReachesTheStart() {
        val mixed = Lines(List(80) { if (it % 5 == 0) 48 else 20 })
        for (viewport in listOf(60, 95, 300)) {
            var at = mixed.height - viewport
            var steps = 0
            while (at > 0) {
                val before = mixed.previous(at, viewport)
                assertTrue(before < at, "a step back moves: $at to $before")
                assertTrue(at - before <= viewport, "and by no more than the view: $at to $before")
                at = before
                steps++
                assertTrue(steps < 1000)
            }
            assertEquals(0, mixed.previous(0, viewport))
        }
    }

    @Test
    fun aLineTallerThanTheViewIsPagedThroughByTheViewsHeight() {
        // A picture-sized line of 500 after two lines of 20 and before thirty more, in a view of 200.
        val tall = Lines(listOf(20, 20, 500) + List(30) { 20 })
        assertEquals(40, tall.next(0, 200), "the tall line starts a page")
        assertEquals(240, tall.next(40, 200), "and is moved through by the view's height")
        assertEquals(440, tall.next(240, 200))
        // That view shows the tall line's end and five lines whole; the sixth starts the next page.
        assertEquals(640, tall.next(440, 200))
        // Back: the lines after the tall one, then the tall one by the view's height.
        assertEquals(540, tall.previous(640, 200))
        assertEquals(340, tall.previous(540, 200))
        assertEquals(140, tall.previous(340, 200))
        assertEquals(0, tall.previous(140, 200))
        assertEquals(0, tall.previous(40, 200))
    }

    @Test
    fun aViewWithoutHeightDoesNotMove() {
        assertEquals(even.height, even.next(0, 0))
        assertEquals(0, even.previous(100, 0))
    }

    @Test
    fun withoutALayoutThePageMovesByTheViewsHeight() {
        assertEquals(300, HyphenPaging.next(null, 100, 200))
        assertEquals(0, HyphenPaging.previous(null, 100, 200))
        assertEquals(100, HyphenPaging.previous(null, 300, 200))
        assertEquals(1 to 1, HyphenPaging.position(null, 100, 200))
    }
}
