package com.denser.hyphen.markdown

import com.denser.hyphen.model.AlertRange
import com.denser.hyphen.model.AlertType
import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange

/**
 * Finds GitHub alerts in the text of an editor.
 *
 * Nothing is kept for an alert: it is read off the text and the quote lines each time it is
 * asked for. So an alert can never disagree with its text: it is there as soon as the marker
 * line is, gone when that line changes, and as long as the quote is.
 *
 * The rules:
 * - The quote is one the editor draws: its lines start with `>` and a space at the start of
 *   the line. A quote inside a quote or inside a list item is no alert, as on GitHub.
 * - Its first line holds the marker and nothing else but spaces: `> [!NOTE]`. The name may be
 *   in any case. Text after the marker, or a name that is none of the five, makes it a
 *   plain quote.
 * - The marker is plain text in the file: no part of it is escaped, styled or a link.
 * - The line above it is not part of the same quote. See [startsItsQuote].
 */
internal object Alerts {

    /** False when [text] cannot hold an alert. Costs one pass over the text. */
    fun mayHoldOne(text: CharSequence): Boolean = text.indexOf("[!") != -1

    /** The alerts of [text], in the order they stand in it. */
    fun find(text: CharSequence, spans: List<MarkupStyleRange>): List<AlertRange> {
        if (spans.isEmpty() || !mayHoldOne(text)) return emptyList()
        var quoteLines: ArrayList<MarkupStyleRange>? = null
        for (span in spans) {
            if (span.style is MarkupStyle.Blockquote) {
                (quoteLines ?: ArrayList<MarkupStyleRange>().also { quoteLines = it }).add(span)
            }
        }
        val lines = quoteLines ?: return emptyList()
        lines.sortBy { it.start }

        var found: ArrayList<AlertRange>? = null
        var i = 0
        while (i < lines.size) {
            // The lines of one quote follow each other with nothing between them.
            val first = lines[i]
            var end = first.end
            var next = i + 1
            while (next < lines.size && lines[next].start <= end + 1) {
                if (lines[next].end > end) end = lines[next].end
                next++
            }
            i = next

            val start = first.start
            if (start < 0 || start >= text.length || (start > 0 && text[start - 1] != '\n')) continue
            val markerStart = markerStartOf(text, start)
            if (markerStart == -1) continue
            val nameEnd = nameEndOf(text, markerStart)
            if (nameEnd == -1) continue
            val type = AlertType.of(text.subSequence(markerStart + 2, nameEnd)) ?: continue
            val markerEnd = nameEnd + 1
            if (!isPlain(spans, markerStart, markerEnd) || !startsItsQuote(text, start)) continue
            (found ?: ArrayList<AlertRange>().also { found = it })
                .add(AlertRange(type, start, end.coerceAtMost(text.length), markerStart, markerEnd))
        }
        return found ?: emptyList()
    }

    /**
     * Where the `[!` of a marker starts on the quote line at [lineStart], or -1 when the line
     * does not start with one: after the `>`, its one space or tab, and up to three more
     * spaces, which a paragraph may be indented by.
     */
    private fun markerStartOf(text: CharSequence, lineStart: Int): Int {
        var i = lineStart
        if (text[i] != '>') return -1
        i++
        if (i >= text.length || (text[i] != ' ' && text[i] != '\t')) return -1
        i++
        var indent = 0
        while (i < text.length && text[i] == ' ' && indent < MAX_INDENT) {
            i++
            indent++
        }
        return if (i + 1 < text.length && text[i] == '[' && text[i + 1] == '!') i else -1
    }

    /**
     * Where the `]` of the marker that starts at [markerStart] is, or -1 when what follows
     * `[!` is no name in brackets with only spaces after it on its line.
     */
    private fun nameEndOf(text: CharSequence, markerStart: Int): Int {
        var i = markerStart + 2
        while (i < text.length && (text[i] in 'a'..'z' || text[i] in 'A'..'Z')) i++
        if (i == markerStart + 2 || i >= text.length || text[i] != ']') return -1
        var after = i + 1
        while (after < text.length && (text[after] == ' ' || text[after] == '\t')) after++
        return if (after == text.length || text[after] == '\n') i else -1
    }

    /**
     * True when nothing but the quote itself, and the raw piece the marker may be kept as,
     * lies on the marker. Anything else there means the file writes more than the marker:
     * a backslash, a style's markers, a link.
     */
    private fun isPlain(spans: List<MarkupStyleRange>, markerStart: Int, markerEnd: Int): Boolean {
        for (span in spans) {
            if (span.end <= markerStart || span.start >= markerEnd) continue
            when (span.style) {
                is MarkupStyle.Blockquote -> {}
                is MarkupStyle.Passthrough -> if (span.start != markerStart || span.end != markerEnd) return false
                else -> return false
            }
        }
        return true
    }

    /**
     * True when the quote line at [lineStart] is the first line of its quote.
     *
     * A line the editor does not draw as a quote can still belong to one: `>text` with no
     * space, a `>` after spaces, and a line of a paragraph that goes on without its `>`.
     * So the lines above are looked at up to the first empty one: a `>` line among them
     * means the quote started there.
     */
    private fun startsItsQuote(text: CharSequence, lineStart: Int): Boolean {
        var end = lineStart - 1
        while (end >= 0) {
            var start = end
            while (start > 0 && text[start - 1] != '\n') start--
            var first = start
            while (first < end && (text[first] == ' ' || text[first] == '\t')) first++
            if (first == end) return true
            if (text[first] == '>') return false
            end = start - 1
        }
        return true
    }

    private const val MAX_INDENT = 3
}
