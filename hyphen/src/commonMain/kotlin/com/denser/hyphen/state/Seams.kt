package com.denser.hyphen.state

import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange

/**
 * Where a text can be divided into two parts that mean the same apart as together.
 *
 * Markdown is read block by block, but not every blank line ends a block: a list goes on
 * after one, and so does a code fence. A seam is a place where nothing carries over. The
 * text before it ends with an empty line, the text after it starts a block of its own at
 * the left edge, and no style runs across. Saving writes the parts on each side of a seam
 * separately, and a long note is cut into sections at seams.
 *
 * The rules look at the text the editor shows, in which a list item still has its marker.
 * They are stricter than Markdown needs. That costs a few places that would have been
 * seams and never makes one where the two parts belong together.
 */
internal object Seams {

    /**
     * True when [text] can be divided at [at] as far as the text tells: an empty line
     * comes before, a character that is no space comes after, and the text on the two
     * sides of the empty line is not part of a list on both, nor a quote on both.
     *
     * [isMarker] is asked about a line that starts like a list item: whether the
     * characters at its start are a marker, or only look like one (the star of the heading
     * `# *` is text). Left out, they always count as a marker.
     *
     * The caller has to see for itself that no style runs across [at].
     */
    fun isSeamInText(text: CharSequence, at: Int, isMarker: (lineStart: Int) -> Boolean = { true }): Boolean {
        if (at < 2 || at >= text.length) return false
        if (text[at - 1] != '\n' || text[at - 2] != '\n') return false
        val first = text[at]
        if (first == ' ' || first == '\t' || first == '\n') return false
        val item = startsListItem(text, at) && isMarker(at)
        val quote = first == '>'
        if (!item && !quote) return true

        // The lines above the empty lines, up to the next empty line. A list item among
        // them, or text indented under one, means the item at [at] may go on the same
        // list; all of them are looked at, because the last can be a line of an item's
        // paragraph that is not indented. And a quote above means a quote at [at] is read
        // as more of the same quote: the parser does not end a quote at an empty line.
        var end = at - 2
        while (end > 0 && text[end - 1] == '\n') end--
        while (end > 0) {
            var lineStart = end
            while (lineStart > 0 && text[lineStart - 1] != '\n') lineStart--
            if (lineStart == end) break
            val above = text[lineStart]
            if (quote && above == '>') return false
            if (item && (above == ' ' || above == '\t' || (startsListItem(text, lineStart) && isMarker(lineStart)))) return false
            end = lineStart - 1
        }
        return true
    }

    /** True when the line at [lineStart] starts with what reads as a list marker. */
    fun startsListItem(text: CharSequence, lineStart: Int): Boolean {
        if (lineStart >= text.length) return false
        fun endsMarker(index: Int) = index >= text.length || text[index] == ' ' || text[index] == '\t' || text[index] == '\n'
        val c = text[lineStart]
        if (c == '-' || c == '+' || c == '*') return endsMarker(lineStart + 1)
        var i = lineStart
        while (i < text.length && text[i] in '0'..'9') i++
        return i > lineStart && i < text.length && (text[i] == '.' || text[i] == ')') && endsMarker(i + 1)
    }

    /**
     * Says of a line that starts like a list item whether it is one, going by [spans]: it
     * is not when styled text starts the line (a heading, bold text, a character that came
     * from an escape) and no list style covers its start.
     */
    fun isMarkerBy(spans: List<MarkupStyleRange>, lineStart: Int): Boolean {
        var styledText = false
        for (span in spans) {
            if (span.start > lineStart || span.end <= lineStart) continue
            val style = span.style
            if (style is MarkupStyle.BulletList || style is MarkupStyle.OrderedList ||
                style is MarkupStyle.CheckboxChecked || style is MarkupStyle.CheckboxUnchecked
            ) {
                return true
            }
            if (span.start == lineStart && style !is MarkupStyle.Passthrough && style !is MarkupStyle.Blockquote) styledText = true
        }
        return !styledText
    }

    /** [isMarkerBy] for styles in order of their starts, without reading all of them. */
    private fun isMarkerBySorted(sortedSpans: List<MarkupStyleRange>, lineStart: Int): Boolean {
        // Styles that start at the line's start: found by their place in the order.
        var low = 0
        var high = sortedSpans.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (sortedSpans[mid].start < lineStart) low = mid + 1 else high = mid
        }
        var styledText = false
        var i = low
        while (i < sortedSpans.size && sortedSpans[i].start == lineStart) {
            val style = sortedSpans[i].style
            if (style is MarkupStyle.BulletList || style is MarkupStyle.OrderedList ||
                style is MarkupStyle.CheckboxChecked || style is MarkupStyle.CheckboxUnchecked
            ) {
                return true
            }
            if (style !is MarkupStyle.Passthrough && style !is MarkupStyle.Blockquote && sortedSpans[i].end > lineStart) styledText = true
            i++
        }
        return !styledText
    }

    /**
     * True when the closing marker of [span] is written at the start of the line after its
     * text: the file had it there, as in a code span that ends with a line end. A style
     * made in the editor is closed before the line end.
     */
    fun closesOnTheNextLine(span: MarkupStyleRange, text: CharSequence): Boolean =
        span.origin != null && span.end > span.start && span.end <= text.length && text[span.end - 1] == '\n'

    /**
     * The seams of [text] strictly between [start] and [end], in rising order, given its
     * styles [sortedSpans] in order of their starts. Empty when there are none.
     */
    fun between(text: CharSequence, sortedSpans: List<MarkupStyleRange>, start: Int, end: Int): IntArray {
        var seams: IntArray? = null
        var count = 0
        // Styles that start before [start] end there at the latest: the caller divides
        // only a stretch that no style reaches into.
        var low = 0
        var high = sortedSpans.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (sortedSpans[mid].start < start) low = mid + 1 else high = mid
        }
        var next = low
        var reach = 0
        var rawReach = 0
        var closeReach = 0
        var at = text.indexOf("\n\n", start)
        while (at != -1 && at + 2 < end) {
            // The first place after the run of line ends.
            var place = at + 2
            while (place < end && text[place] == '\n') place++
            if (place >= end) break
            while (next < sortedSpans.size && sortedSpans[next].start < place) {
                val span = sortedSpans[next]
                if (span.end > reach) reach = span.end
                if (span.style is MarkupStyle.Passthrough && span.end > rawReach) rawReach = span.end
                if (closesOnTheNextLine(span, text) && span.end > closeReach) closeReach = span.end
                next++
            }
            // A raw block that takes in the line end after its last line was never closed:
            // a code fence in a list item that ends only because the item does. On its own
            // it would go on to the end of the text, so nothing is divided after it.
            // And a style whose closing marker is written after its last line end puts it
            // on the line below, which then is not empty in the file.
            if (reach <= place && rawReach <= at && closeReach <= at &&
                isSeamInText(text, place) { isMarkerBySorted(sortedSpans, it) }
            ) {
                val array = seams ?: IntArray(8).also { seams = it }
                val grown = if (count == array.size) array.copyOf(count * 2).also { seams = it } else array
                grown[count++] = place
            }
            at = text.indexOf("\n\n", place)
        }
        return seams?.copyOf(count) ?: NONE
    }

    private val NONE = IntArray(0)

    private fun CharSequence.indexOf(needle: String, from: Int): Int {
        var i = from.coerceAtLeast(0)
        val last = length - needle.length
        while (i <= last) {
            var j = 0
            while (j < needle.length && this[i + j] == needle[j]) j++
            if (j == needle.length) return i
            i++
        }
        return -1
    }
}
