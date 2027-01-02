package com.denser.hyphen.markdown

import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.model.SpanOrigin
import com.denser.hyphen.model.StyleSets
import com.denser.hyphen.state.BlockStyleManager

object MarkdownSerializer {
    private class Insertion(
        val index: Int,
        val symbol: String,
        val isClosing: Boolean,
        val spanStart: Int,
        val spanEnd: Int,
        /** The span's place in the list. */
        val order: Int,
        /** How far in the markers go where several meet: one of the `RANK_` values. */
        val rank: Int,
    )

    fun serialize(text: String, spans: List<MarkupStyleRange>, start: Int, end: Int): String {
        if (start >= end) return ""

        val safeStart = start.coerceIn(0, text.length)
        val safeEnd = end.coerceIn(safeStart, text.length)
        val selectedText = text.substring(safeStart, safeEnd)

        val selectedSpans = spans.mapNotNull { span ->
            val intersectStart = maxOf(safeStart, span.start)
            val intersectEnd = minOf(safeEnd, span.end)

            if (intersectStart < intersectEnd) {
                span.copy(start = intersectStart - safeStart, end = intersectEnd - safeStart)
            } else null
        }

        return serialize(selectedText, selectedSpans)
    }

    /** True when [raw] is exactly the text between [start] and [end]. */
    internal fun matchesStoredRaw(text: CharSequence, start: Int, end: Int, raw: String): Boolean =
        regionEquals(text, start, end, raw)

    /** Which markers a style is saved with. */
    internal enum class Markers {
        /** The markers read from the file, without asking whether they still fit the text. */
        AsWritten,

        /** The markers read from the file while they fit the text, otherwise the editor's own. */
        Checked,

        /** The editor's own markers. */
        Own,
    }

    /** Where the markers of an inline style are written. */
    internal enum class Placement {
        /** Exactly where the style starts and ends. */
        AsStyled,

        /**
         * Where they work: inside the spaces at the style's ends, after a list or quote
         * marker, and closed and opened again where a style cannot run on (see [forEachPiece]).
         */
        WhereTheyWork,

        /** Like [WhereTheyWork], and closed and opened again at every line end. */
        EveryLine,
    }

    fun serialize(text: String, spans: List<MarkupStyleRange>): String = serialize(text, spans, Markers.Checked)

    internal fun serialize(
        text: String,
        spans: List<MarkupStyleRange>,
        choice: Markers,
        placement: Placement = Placement.WhereTheyWork,
    ): String = write(text, spans, choice, placement, alsoEscape = null, mapped = false).markdown

    /**
     * What was written, and where each piece of it came from.
     *
     * @property markdown The Markdown.
     * @property insertedAt For every run of characters that was added to the text (a
     * marker, or the backslash of an escape), in the order written: the place in the text
     * it was added before.
     * @property insertedLength The length of each such run.
     */
    internal class Written(val markdown: String, val insertedAt: IntArray, val insertedLength: IntArray) {
        /**
         * Calls [onText] for every place in [markdown] between [from] and [to] that holds a
         * character of the text, with that character's place in the text.
         */
        inline fun forEachTextCharIn(from: Int, to: Int, onText: (textIndex: Int) -> Unit) {
            var written = 0
            var textIndex = 0
            var run = 0
            while (written < to) {
                // Runs added before this character of the text.
                while (run < insertedAt.size && insertedAt[run] <= textIndex) {
                    written += insertedLength[run]
                    run++
                }
                if (written >= to) break
                if (written >= from) onText(textIndex)
                written++
                textIndex++
            }
        }

        /**
         * Where in [markdown] the place [textIndex] of the text is: after everything that
         * was added before or at that place.
         */
        fun placeOf(textIndex: Int): Int {
            var place = textIndex
            for (run in insertedAt.indices) {
                if (insertedAt[run] > textIndex) break
                place += insertedLength[run]
            }
            return place
        }

        /** Where in [markdown] the run with number [run] starts. */
        fun startOfRun(run: Int): Int {
            var start = insertedAt[run]
            for (earlier in 0 until run) start += insertedLength[earlier]
            return start
        }
    }

    /**
     * Writes [text] with [spans] as Markdown.
     *
     * @param alsoEscape Places in [text] that get a backslash before them on top of those
     * of the [MarkupStyle.Escaped] spans, in rising order.
     * @param mapped Whether [Written.insertedAt] is filled in.
     */
    internal fun write(
        text: String,
        spans: List<MarkupStyleRange>,
        choice: Markers,
        placement: Placement,
        alsoEscape: IntArray?,
        mapped: Boolean,
    ): Written {
        val passthroughSpans = spans
            .filter { it.style is MarkupStyle.Passthrough }
            .sortedBy { it.start }

        val base: CharSequence = if (passthroughSpans.isEmpty()) {
            text
        } else {
            val sb = StringBuilder(text.length)
            var pos = 0
            for (pSpan in passthroughSpans) {
                val style = pSpan.style as MarkupStyle.Passthrough
                val safeStart = pSpan.start.coerceIn(0, text.length)
                val safeEnd = pSpan.end.coerceIn(safeStart, text.length)
                if (safeStart < pos) continue
                if (safeStart > pos) sb.appendRange(text, pos, safeStart)
                // The text on screen is what the writer sees, so it wins whenever the stored
                // copy disagrees: after an edit the block missed, or when only part of the
                // block is being serialized.
                if (matchesStoredRaw(text, safeStart, safeEnd, style.rawMarkdown)) {
                    sb.append(style.rawMarkdown)
                } else {
                    sb.appendRange(text, safeStart, safeEnd)
                }
                pos = safeEnd
            }
            if (pos < text.length) sb.appendRange(text, pos, text.length)
            sb
        }

        val insertions = mutableListOf<Insertion>()
        var lines: LineStyles? = null
        var literal: LiteralRanges? = null

        fun escape(at: Int) {
            if (at !in text.indices || !MarkdownProcessor.isEscapable(text[at])) return
            val ranges = literal ?: LiteralRanges(spans).also { literal = it }
            // Inside code and raw blocks a backslash is a backslash.
            if (ranges.holds(at)) return
            insertions.add(Insertion(at, "\\", isClosing = false, at, at + 1, Int.MAX_VALUE, RANK_ESCAPE))
        }

        if (alsoEscape != null) for (at in alsoEscape) escape(at)

        for (order in spans.indices) {
            val span = spans[order]
            val safeSpanStart = span.start.coerceIn(0, text.length)
            val safeSpanEnd = span.end.coerceIn(safeSpanStart, text.length)
            if (span.style is MarkupStyle.Escaped) {
                for (at in safeSpanStart until safeSpanEnd) {
                    if (alsoEscape == null || !alsoEscape.holdsSorted(at)) escape(at)
                }
                continue
            }
            val rank = when {
                span.style in StyleSets.allHeadings -> RANK_HEADING
                span.style is MarkupStyle.InlineCode -> RANK_CODE
                else -> RANK_STYLE
            }

            /** Adds the markers of the part of the span from [from] to [to]. */
            fun place(from: Int, to: Int, whole: Boolean) {
                // Markers are not written around a line end at either edge of a style:
                // `<u>line\n</u>` puts the closing tag on the line below, and if that line
                // was empty the two paragraphs are one in the file. Only a style read from
                // a file that had it so keeps its place. A link that keeps its title from
                // the file does not: an edit can have put the line end at its edge.
                val asStyled = placement == Placement.AsStyled &&
                    (span.origin?.aroundLineEnds == true || !hasLineEndAtAnEdge(span.style, text, from, to))
                if (asStyled || !needsPieces(span.style, text, from, to)) {
                    val markers = markersFor(span, text, from, to, choice) ?: return
                    val at = if (whole) span.start else from
                    val until = if (whole) span.end else to
                    insertions.add(Insertion(at, markers.open, isClosing = false, at, until, order, rank))
                    if (markers.close.isNotEmpty()) {
                        insertions.add(Insertion(until, markers.close, isClosing = true, at, until, order, rank))
                    }
                    return
                }
                val lineStyles = lines ?: LineStyles(spans).also { lines = it }
                val everyLine = placement == Placement.EveryLine
                forEachPiece(span.style, text, from, to, everyLine, lineStyles) { pieceStart, pieceEnd ->
                    val markers = markersFor(span, text, pieceStart, pieceEnd, choice)
                    if (markers != null) {
                        insertions.add(Insertion(pieceStart, markers.open, isClosing = false, pieceStart, pieceEnd, order, rank))
                        if (markers.close.isNotEmpty()) {
                            insertions.add(Insertion(pieceEnd, markers.close, isClosing = true, pieceStart, pieceEnd, order, rank))
                        }
                    }
                }
            }

            // Nothing inside code is read as a marker, so another style cannot start or
            // end inside a code span: the code is written as one span on each side of
            // that place, as in `a `**`b`**` c`.
            val cuts = if (span.style is MarkupStyle.InlineCode && placement != Placement.AsStyled) {
                edgesOfOtherStylesInside(spans, safeSpanStart, safeSpanEnd)
            } else {
                null
            }
            if (cuts == null) {
                place(safeSpanStart, safeSpanEnd, whole = true)
            } else {
                var from = safeSpanStart
                for (cut in cuts) {
                    place(from, cut, whole = false)
                    from = cut
                }
                place(from, safeSpanEnd, whole = false)
            }
        }

        if (insertions.isEmpty()) {
            return Written(if (base is String) base else base.toString(), NO_PLACES, NO_PLACES)
        }

        // Markers that meet at one place are written so that styles nest: a style closes
        // before another opens, the style that opened last closes first, and the style that
        // reaches furthest opens first. Styles over exactly the same text keep the order of
        // the list, which is the order they were nested in when the file was read. A
        // heading's markers are always the outermost: they belong to the line. The backslash
        // of an escape comes last, right before its character.
        insertions.sortWith(Comparator { a, b ->
            when {
                a.index != b.index -> a.index.compareTo(b.index)
                a.isClosing != b.isClosing -> b.isClosing.compareTo(a.isClosing)
                a.isClosing -> when {
                    a.rank != b.rank -> b.rank.compareTo(a.rank)
                    a.spanStart != b.spanStart -> b.spanStart.compareTo(a.spanStart)
                    else -> b.order.compareTo(a.order)
                }
                a.rank != b.rank -> a.rank.compareTo(b.rank)
                a.spanEnd != b.spanEnd -> b.spanEnd.compareTo(a.spanEnd)
                else -> a.order.compareTo(b.order)
            }
        })

        var extraChars = 0
        for (i in insertions.indices) {
            extraChars += insertions[i].symbol.length
        }
        val baseLen = base.length
        val out = StringBuilder(baseLen + extraChars)
        var pos = 0
        for (i in insertions.indices) {
            val insertion = insertions[i]
            val safeIndex = insertion.index.coerceIn(0, baseLen)
            if (safeIndex > pos) {
                out.appendRange(base, pos, safeIndex)
                pos = safeIndex
            }
            out.append(insertion.symbol)
        }
        if (pos < baseLen) {
            out.appendRange(base, pos, baseLen)
        }

        if (!mapped) return Written(out.toString(), NO_PLACES, NO_PLACES)
        return Written(
            out.toString(),
            IntArray(insertions.size) { insertions[it].index.coerceIn(0, baseLen) },
            IntArray(insertions.size) { insertions[it].symbol.length },
        )
    }

    private val NO_PLACES = IntArray(0)

    /** A heading's markers go outside all others: they belong to the line. */
    private const val RANK_HEADING = 0
    private const val RANK_STYLE = 1

    /** Code goes inside every other style: `**` inside backticks would be two stars. */
    private const val RANK_CODE = 2

    /** The backslash of an escape goes right before its character. */
    private const val RANK_ESCAPE = 3

    /**
     * The places strictly between [start] and [end] where a style with markers of its own
     * starts or ends, in rising order, or `null` when there are none.
     */
    private fun edgesOfOtherStylesInside(spans: List<MarkupStyleRange>, start: Int, end: Int): IntArray? {
        var edges: MutableList<Int>? = null
        for (other in spans) {
            val style = other.style
            if (style !in StyleSets.nestable && style !is MarkupStyle.Underline && style !is MarkupStyle.Link) continue
            if (other.start >= other.end) continue
            if (other.start in (start + 1) until end) (edges ?: mutableListOf<Int>().also { edges = it }).add(other.start)
            if (other.end in (start + 1) until end) (edges ?: mutableListOf<Int>().also { edges = it }).add(other.end)
        }
        val found = edges ?: return null
        return found.distinct().sorted().toIntArray()
    }

    /** The text of code spans and raw blocks, where nothing is escaped. */
    private class LiteralRanges(spans: List<MarkupStyleRange>) {
        private val ranges = spans
            .filter { it.style is MarkupStyle.InlineCode || it.style is MarkupStyle.Passthrough }
            .sortedBy { it.start }

        fun holds(at: Int): Boolean {
            for (range in ranges) {
                if (range.start > at) return false
                if (at < range.end) return true
            }
            return false
        }
    }

    // ---- where markers go ----------------------------------------------------------

    /**
     * Styles whose markers cannot stay where the style starts and ends in every case: they
     * do not work across a paragraph break or a list item, and some not next to a space.
     */
    private fun isCutIntoPieces(style: MarkupStyle): Boolean =
        style in StyleSets.nestable || style is MarkupStyle.Underline || style is MarkupStyle.InlineCode ||
            (style is MarkupStyle.Link)

    /** Styles whose markers must touch the text: `**bold **` is not read as bold. */
    private fun mustTouchText(style: MarkupStyle): Boolean = style in StyleSets.nestable

    /**
     * True when the text of a style that is [isCutIntoPieces] has a line end as its first
     * or last character. Such a style keeps the record of its markers even when they are
     * the editor's own: the record says the file had them around the line end.
     */
    internal fun hasLineEndAtAnEdge(style: MarkupStyle, text: CharSequence, start: Int, end: Int): Boolean =
        start < end && isCutIntoPieces(style) && (text[start] == '\n' || text[end - 1] == '\n')

    /** True when the markers of [style] may have to go elsewhere than at [start] and [end]. */
    private fun needsPieces(style: MarkupStyle, text: CharSequence, start: Int, end: Int): Boolean {
        if (start >= end || !isCutIntoPieces(style)) return false
        if (mustTouchText(style) && (text[start].isWhitespace() || text[end - 1].isWhitespace())) return true
        // A style that starts at the start of a line may start on the line's list marker.
        if (start == 0 || text[start - 1] == '\n') return true
        for (i in start until end) if (text[i] == '\n') return true
        return false
    }

    /**
     * Calls [use] with each stretch of the text between [start] and [end] that gets its own
     * pair of markers when a span of [style] covers it.
     *
     * The style is cut at a line end where markers cannot run on: before and after an empty
     * line, before a line that is a list item or a quote, and before and after a heading.
     * With [everyLine] it is cut at every line end. A stretch that starts on a line's list
     * or quote marker starts after it, and for a style whose markers must touch the text,
     * spaces at either end are left outside. Line ends at either end are left outside for
     * every style. A stretch with nothing left is not reported.
     */
    private inline fun forEachPiece(
        style: MarkupStyle,
        text: CharSequence,
        start: Int,
        end: Int,
        everyLine: Boolean,
        lines: LineStyles,
        use: (pieceStart: Int, pieceEnd: Int) -> Unit,
    ) {
        val touches = mustTouchText(style)
        var pieceStart = start
        var i = start
        while (pieceStart < end) {
            var cut = -1
            while (i < end) {
                if (text[i] == '\n' && (everyLine || lines.cutsAt(text, i))) {
                    cut = i
                    break
                }
                i++
            }
            var from = pieceStart
            var to = if (cut == -1) end else cut
            val content = lines.contentStart(text, lineStartOf(text, from))
            if (from < content) from = minOf(content, to)
            if (touches) {
                while (from < to && text[from].isWhitespace()) from++
                while (to > from && text[to - 1].isWhitespace()) to--
            } else {
                // Any style's markers stay on the lines of its text.
                while (from < to && text[from] == '\n') from++
                while (to > from && text[to - 1] == '\n') to--
            }
            if (from < to) use(from, to)
            if (cut == -1) break
            i = cut + 1
            pieceStart = i
        }
    }

    /**
     * The spans as saving places their markers: each inline style as the stretches that
     * get a pair of markers of their own, with every line end cutting a style. Two lists of
     * spans that are equal this way look the same on screen; they can differ only in
     * whether a style also covers a line end, the spaces at its ends, or a list marker.
     */
    internal fun asSaved(spans: List<MarkupStyleRange>, text: CharSequence): List<MarkupStyleRange> {
        var lines: LineStyles? = null
        var result: ArrayList<MarkupStyleRange>? = null
        for (index in spans.indices) {
            val span = spans[index]
            val start = span.start.coerceIn(0, text.length)
            val end = span.end.coerceIn(start, text.length)
            if (!needsPieces(span.style, text, start, end)) {
                result?.add(span)
                continue
            }
            val out = result ?: ArrayList<MarkupStyleRange>(spans.size + 4).also {
                for (earlier in 0 until index) it.add(spans[earlier])
                result = it
            }
            val lineStyles = lines ?: LineStyles(spans).also { lines = it }
            forEachPiece(span.style, text, start, end, everyLine = true, lineStyles) { pieceStart, pieceEnd ->
                out.add(if (pieceStart == span.start && pieceEnd == span.end) span else span.copy(start = pieceStart, end = pieceEnd))
            }
        }
        return result ?: spans
    }

    /** Which lines are list items or quotes, and which are headings, from the spans that say so. */
    internal class LineStyles(spans: List<MarkupStyleRange>) {
        private val blockStarts: IntArray
        private val blockReach: IntArray
        private val quoteStarts: IntArray
        private val quoteReach: IntArray
        private val itemStarts: IntArray
        private val itemReach: IntArray
        private val headingStarts: IntArray
        private val headingReach: IntArray

        init {
            val blocks = spans.filter { it.style in StyleSets.allBlock }.sortedBy { it.start }
            blockStarts = IntArray(blocks.size) { blocks[it].start }
            blockReach = reach(blocks)
            val quotes = blocks.filter { it.style is MarkupStyle.Blockquote }
            quoteStarts = IntArray(quotes.size) { quotes[it].start }
            quoteReach = reach(quotes)
            val items = blocks.filter { it.style !is MarkupStyle.Blockquote }
            itemStarts = IntArray(items.size) { items[it].start }
            itemReach = reach(items)
            val headings = spans.filter { it.style in StyleSets.allHeadings }.sortedBy { it.start }
            headingStarts = IntArray(headings.size) { headings[it].start }
            headingReach = reach(headings)
        }

        private fun reach(sorted: List<MarkupStyleRange>): IntArray {
            var furthest = -1
            return IntArray(sorted.size) {
                if (sorted[it].end > furthest) furthest = sorted[it].end
                furthest
            }
        }

        private fun covers(starts: IntArray, reach: IntArray, offset: Int): Boolean {
            var low = 0
            var high = starts.size - 1
            var found = -1
            while (low <= high) {
                val mid = (low + high) ushr 1
                if (starts[mid] <= offset) {
                    found = mid
                    low = mid + 1
                } else {
                    high = mid - 1
                }
            }
            return found != -1 && reach[found] > offset
        }

        /** True when the line starting at [lineStart] is a list item, a checkbox item or a quote. */
        fun isBlockLine(lineStart: Int): Boolean = covers(blockStarts, blockReach, lineStart)

        /**
         * Where the text of the line starting at [lineStart] starts: after the markers it
         * has as a quote, a list item or a task item, and at [lineStart] when it is none.
         *
         * A quote line holds a list item only where a style says so. `> 1. x` with no
         * item is the text `1. x` in a quote, which a style can start with: bold, it is
         * written `> **1. x**`, and no marker of a style goes after the number.
         */
        fun contentStart(text: CharSequence, lineStart: Int): Int {
            if (covers(quoteStarts, quoteReach, lineStart)) {
                val lineEnd = lineEndOf(text, lineStart)
                val after = lineStart + BlockStyleManager.quoteLeadLength(text, lineStart, lineEnd)
                if (after == lineStart) return contentStartOfLine(text, lineStart)
                val item = after + BlockStyleManager.leadingIndentLength(text, after, lineEnd)
                return if (item < lineEnd && covers(itemStarts, itemReach, item)) contentStartOfLine(text, lineStart) else after
            }
            return if (covers(itemStarts, itemReach, lineStart)) contentStartOfLine(text, lineStart) else lineStart
        }

        private fun isHeadingLine(text: CharSequence, lineStart: Int): Boolean {
            if (headingStarts.isEmpty()) return false
            val lineEnd = lineEndOf(text, lineStart)
            // A heading reaches the end of its line, and starts after the markers of a
            // quote or a list item when its line has them. An empty line cannot be one.
            return lineStart < lineEnd && covers(headingStarts, headingReach, lineEnd - 1)
        }

        /** True when a style cannot run on across the line end at [newline]. */
        fun cutsAt(text: CharSequence, newline: Int): Boolean {
            val lineStart = lineStartOf(text, newline)
            val nextStart = newline + 1
            if (isBlank(text, lineStart, newline)) return true
            if (isBlank(text, nextStart, lineEndOf(text, nextStart))) return true
            if (isBlockLine(nextStart)) return true
            return isHeadingLine(text, lineStart) || isHeadingLine(text, nextStart)
        }
    }

    /** True when this array, which is in rising order, holds [value]. */
    private fun IntArray.holdsSorted(value: Int): Boolean {
        var low = 0
        var high = size - 1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val found = this[mid]
            if (found == value) return true
            if (found < value) low = mid + 1 else high = mid - 1
        }
        return false
    }

    private fun isBlank(text: CharSequence, start: Int, end: Int): Boolean {
        for (i in start until end) if (!text[i].isWhitespace()) return false
        return true
    }

    private fun lineStartOf(text: CharSequence, offset: Int): Int {
        var i = offset
        while (i > 0 && text[i - 1] != '\n') i--
        return i
    }

    private fun lineEndOf(text: CharSequence, offset: Int): Int {
        var i = offset
        while (i < text.length && text[i] != '\n') i++
        return i
    }

    /**
     * Where the text of a list item or quote line starts: after its indent, its quote
     * markers, its list marker and its checkbox.
     */
    internal fun contentStartOfLine(text: CharSequence, lineStart: Int): Int {
        val lineEnd = lineEndOf(text, lineStart)
        var i = lineStart
        fun skipSpaces() {
            while (i < lineEnd && (text[i] == ' ' || text[i] == '\t')) i++
        }
        skipSpaces()
        while (i < lineEnd && text[i] == '>') {
            i++
            skipSpaces()
        }
        // A marker the editor knows, with its checkbox wherever that stands after it.
        val item = if (i < lineEnd && text[i] != '•') BlockStyleManager.listPrefix(text, i, lineEnd) else null
        if (item != null) return i + item.length
        if (i + 1 < lineEnd && (text[i] == '-' || text[i] == '*' || text[i] == '+') && (text[i + 1] == ' ' || text[i + 1] == '\t')) {
            i += 2
        } else {
            var digits = i
            while (digits < lineEnd && text[digits] in '0'..'9') digits++
            if (digits > i && digits + 1 < lineEnd && (text[digits] == '.' || text[digits] == ')') &&
                (text[digits + 1] == ' ' || text[digits + 1] == '\t')
            ) {
                i = digits + 2
            }
        }
        if (i + 3 < lineEnd && text[i] == '[' && text[i + 2] == ']' &&
            (text[i + 1] == ' ' || text[i + 1] == 'x' || text[i + 1] == 'X') &&
            (text[i + 3] == ' ' || text[i + 3] == '\t')
        ) {
            i += 4
        }
        return i
    }

    /**
     * The markers [span] is saved with: the ones it was written with in the file while they
     * still fit the text, otherwise the editor's own. `null` for a style saved without
     * markers (a list line, a raw block, a bare URL).
     */
    internal fun markersFor(
        span: MarkupStyleRange,
        text: CharSequence,
        start: Int = span.start,
        end: Int = span.end,
        choice: Markers = Markers.Checked,
    ): SpanOrigin? {
        val origin = span.origin
        if (origin != null && choice != Markers.Own && start < end &&
            (choice == Markers.AsWritten || originFits(span.style, origin, text, start, end))
        ) {
            return origin
        }
        return defaultMarkers(span.style, text, start, end)
    }

    /** [span] with its origin removed when saving would not use it or would write the same without it. */
    internal fun withEffectiveOrigin(span: MarkupStyleRange, text: CharSequence): MarkupStyleRange {
        val origin = span.origin ?: return span
        val start = span.start.coerceIn(0, text.length)
        val end = span.end.coerceIn(start, text.length)
        if (!originFits(span.style, origin, text, start, end)) return span.copy(origin = null)
        // That the file had the markers around a line end says nothing once no line end is
        // at an edge of the text.
        val used = if (origin.aroundLineEnds && !hasLineEndAtAnEdge(span.style, text, start, end)) {
            origin.copy(aroundLineEnds = false)
        } else {
            origin
        }
        return when {
            used == defaultMarkers(span.style, text, start, end) -> span.copy(origin = null)
            used != origin -> span.copy(origin = used)
            else -> span
        }
    }

    /** The markers the editor writes for [style] by itself. */
    internal fun defaultMarkers(style: MarkupStyle, text: CharSequence, start: Int, end: Int): SpanOrigin? = when (style) {
        is MarkupStyle.Bold -> BOLD
        is MarkupStyle.Italic -> ITALIC
        is MarkupStyle.Underline -> UNDERLINE
        is MarkupStyle.Strikethrough -> STRIKETHROUGH
        is MarkupStyle.Highlight -> HIGHLIGHT
        is MarkupStyle.InlineCode -> {
            val fence = inlineCodeFence(text, start, end)
            val needsPad = start < end && fence.length > 1 && (
                text[start] == '`' ||
                    text[end - 1] == '`' ||
                    (text[start] == ' ' && text[end - 1] == ' ' && !isAllSpaces(text, start, end))
                )
            if (needsPad) SpanOrigin("$fence ", " $fence") else SpanOrigin(fence, fence)
        }
        is MarkupStyle.H1 -> H1
        is MarkupStyle.H2 -> H2
        is MarkupStyle.H3 -> H3
        is MarkupStyle.H4 -> H4
        is MarkupStyle.H5 -> H5
        is MarkupStyle.H6 -> H6
        is MarkupStyle.Link ->
            if (Addresses.bareAddressOf(text, start, end) == style.url) null
            else SpanOrigin("[", "](${style.url})")
        is MarkupStyle.Mention ->
            if (style.id.any { it.isWhitespace() }) SpanOrigin("[", "](<${style.scheme}:${style.id}>)")
            else SpanOrigin("[", "](${style.scheme}:${style.id})")
        else -> null
    }

    /**
     * Whether markers read from the file can still be written around the text between
     * [start] and [end] and be read back as the same style over the same text.
     */
    private fun originFits(style: MarkupStyle, origin: SpanOrigin, text: CharSequence, start: Int, end: Int): Boolean {
        if (start >= end) return false
        return when (style) {
            is MarkupStyle.InlineCode -> codeMarkersFit(origin, text, start, end)
            // <address>: only while the text is still the address itself.
            is MarkupStyle.Link -> origin.open != "<" || Addresses.angleAddressOf(text, start, end) == style.url
            else -> true
        }
    }

    /**
     * A code span's markers fit when the text holds no run of backticks as long as the
     * markers', and when reading strips exactly the padding the markers carry: one space at
     * each end is stripped when both ends have one and the text is not all spaces.
     */
    private fun codeMarkersFit(origin: SpanOrigin, text: CharSequence, start: Int, end: Int): Boolean {
        val ticks = origin.open.takeWhile { it == '`' }.length
        if (ticks == 0 || origin.close.takeLastWhile { it == '`' }.length != ticks) return false
        val padOpen = origin.open.substring(ticks)
        val padClose = origin.close.substring(0, origin.close.length - ticks)
        if (padOpen.isNotEmpty() != padClose.isNotEmpty()) return false
        if (padOpen.isNotEmpty() && (padOpen != " " || padClose != " ")) return false

        var run = 0
        for (i in start until end) {
            if (text[i] == '`') {
                run++
            } else {
                if (run == ticks) return false
                run = 0
            }
        }
        if (run == ticks) return false

        val padded = padOpen.isNotEmpty()
        val allSpaces = isAllSpaces(text, start, end)
        return if (padded) {
            !allSpaces
        } else {
            text[start] != '`' && text[end - 1] != '`' &&
                !(text[start] == ' ' && text[end - 1] == ' ' && !allSpaces)
        }
    }

    private fun isAllSpaces(text: CharSequence, start: Int, end: Int): Boolean {
        for (i in start until end) if (text[i] != ' ') return false
        return true
    }

    private fun regionEquals(text: CharSequence, start: Int, end: Int, other: String): Boolean {
        if (end - start != other.length) return false
        for (i in other.indices) if (text[start + i] != other[i]) return false
        return true
    }

    private val BOLD = SpanOrigin("**", "**")
    private val ITALIC = SpanOrigin("*", "*")
    private val UNDERLINE = SpanOrigin("<u>", "</u>")
    private val STRIKETHROUGH = SpanOrigin("~~", "~~")
    private val HIGHLIGHT = SpanOrigin("==", "==")
    private val H1 = SpanOrigin("# ", "")
    private val H2 = SpanOrigin("## ", "")
    private val H3 = SpanOrigin("### ", "")
    private val H4 = SpanOrigin("#### ", "")
    private val H5 = SpanOrigin("##### ", "")
    private val H6 = SpanOrigin("###### ", "")

    private fun inlineCodeFence(text: CharSequence, start: Int, end: Int): String {
        var maxRun = 0
        var currentRun = 0
        for (i in start until end) {
            if (text[i] == '`') {
                currentRun++
                if (currentRun > maxRun) maxRun = currentRun
            } else {
                currentRun = 0
            }
        }
        return "`".repeat(maxRun + 1)
    }

    /**
     * True when the link [span] is one because of its text: an address with nothing around
     * it or in angle brackets, whose text still spells where it goes.
     */
    internal fun isAddressByItsText(span: MarkupStyleRange, text: CharSequence): Boolean {
        val url = (span.style as? MarkupStyle.Link)?.url ?: return false
        val origin = span.origin
        return when {
            origin == null -> Addresses.bareAddressOf(text, span.start, span.end) == url
            origin.open == "<" -> Addresses.angleAddressOf(text, span.start, span.end) == url
            else -> false
        }
    }
}
