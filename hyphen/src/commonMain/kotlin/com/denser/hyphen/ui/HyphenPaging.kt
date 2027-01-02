package com.denser.hyphen.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.ui.text.TextLayoutResult
import kotlin.math.roundToInt

/**
 * Page-by-page movement through a note, for a screen that is slow to change.
 *
 * Scrolling by a finger redraws the page many times on the way, and on e-ink each redraw
 * is a visible refresh. Turning a page redraws once. A page here ends with the last line
 * that is shown whole and the next page starts with the line after it, so that no line is
 * cut in half at the top of a page and none is skipped.
 *
 * ```kotlin
 * var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
 * val scroll = rememberScrollState()
 * HyphenBasicTextEditor(state, scrollState = scroll, onTextLayout = { layout = it() })
 * // on the page-down key:
 * scope.launch { scroll.scrollTo(HyphenPaging.next(layout, scroll.value, scroll.viewportSize)) }
 * ```
 *
 * The editor must have no padding above its text inside the scrolled area, so that the
 * scroll value and the layout measure from the same place.
 */
object HyphenPaging {

    /**
     * Where to scroll to for the page after the one showing.
     *
     * @param layout the text's layout, from the editor's `onTextLayout`; with none yet the
     *   page moves by the height of the view
     * @param scroll how far the text is scrolled now, in pixels
     * @param viewport the height of the editor on screen, in pixels
     * @return the new scroll value; the last page's when it is already showing
     */
    fun next(layout: TextLayoutResult?, scroll: Int, viewport: Int): Int {
        if (layout == null || layout.lineCount == 0) return (scroll + viewport).coerceAtLeast(0)
        return nextPage(layout.lineCount, layout::getLineTop, layout::getLineBottom, scroll, viewport)
    }

    /**
     * Where to scroll to for the page before the one showing: the page that ends with the
     * line above the first line shown whole now.
     */
    fun previous(layout: TextLayoutResult?, scroll: Int, viewport: Int): Int {
        if (layout == null || layout.lineCount == 0) return (scroll - viewport).coerceAtLeast(0)
        return previousPage(layout.lineCount, layout::getLineTop, layout::getLineBottom, scroll, viewport)
    }

    /** How many pages the note has at this size, and which one is showing, counted from 1. */
    fun position(layout: TextLayoutResult?, scroll: Int, viewport: Int): Pair<Int, Int> {
        if (layout == null || layout.lineCount == 0 || viewport <= 0) return 1 to 1
        var page = 1
        var showing = 1
        var at = 0
        val end = lastPageStart(layout.lineCount, layout::getLineBottom, viewport)
        while (at < end) {
            val following = nextPage(layout.lineCount, layout::getLineTop, layout::getLineBottom, at, viewport)
            if (following <= at) break
            at = following
            page++
            if (at <= scroll) showing = page
        }
        return showing to page
    }

    /** The furthest the text can be scrolled: its end at the bottom of the view. */
    internal fun lastPageStart(lineCount: Int, lineBottom: (Int) -> Float, viewport: Int): Int =
        (lineBottom(lineCount - 1).roundToInt() - viewport).coerceAtLeast(0)

    internal fun nextPage(
        lineCount: Int,
        lineTop: (Int) -> Float,
        lineBottom: (Int) -> Float,
        scroll: Int,
        viewport: Int,
    ): Int {
        val last = lastPageStart(lineCount, lineBottom, viewport)
        if (viewport <= 0 || scroll >= last) return last
        val pageEnd = scroll + viewport
        // The first line that is not shown whole on this page starts the next one.
        var line = firstLineEndingAfter(lineCount, lineBottom, pageEnd.toFloat())
        if (line >= lineCount) return last
        val top = lineTop(line).roundToInt()
        // A line taller than the view, or one that starts at the top already, would not
        // move the page: then the view moves by its own height.
        val target = if (top <= scroll) pageEnd else top
        return target.coerceAtMost(last)
    }

    internal fun previousPage(
        lineCount: Int,
        lineTop: (Int) -> Float,
        lineBottom: (Int) -> Float,
        scroll: Int,
        viewport: Int,
    ): Int {
        if (viewport <= 0 || scroll <= 0) return 0
        // The first line shown whole now; the page before ends with the line above it.
        var first = 0
        while (first < lineCount && lineTop(first).roundToInt() < scroll) first++
        if (first == 0) return 0
        val pageEnd = lineBottom(first - 1)
        var start = first - 1
        while (start > 0 && pageEnd - lineTop(start - 1) <= viewport) start--
        val top = lineTop(start).roundToInt()
        // One line taller than the view: the view moves back by its own height.
        val target = if (pageEnd - top > viewport) scroll - viewport else top
        return target.coerceIn(0, (scroll - 1).coerceAtLeast(0))
    }

    /** The first line whose bottom lies below [y], or [lineCount] when there is none. */
    private fun firstLineEndingAfter(lineCount: Int, lineBottom: (Int) -> Float, y: Float): Int {
        var low = 0
        var high = lineCount
        while (low < high) {
            val middle = (low + high) ushr 1
            // Half a pixel of rounding does not make a line count as cut off.
            if (lineBottom(middle) <= y + 0.5f) low = middle + 1 else high = middle
        }
        return low
    }
}

/** Shows the page after the one showing, without animation. See [HyphenPaging]. */
suspend fun ScrollState.pageDown(layout: TextLayoutResult?) {
    scrollTo(HyphenPaging.next(layout, value, viewportSize))
}

/** Shows the page before the one showing, without animation. See [HyphenPaging]. */
suspend fun ScrollState.pageUp(layout: TextLayoutResult?) {
    scrollTo(HyphenPaging.previous(layout, value, viewportSize))
}
