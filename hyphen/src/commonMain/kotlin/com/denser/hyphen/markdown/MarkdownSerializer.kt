package com.denser.hyphen.markdown

import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.model.SpanOrigin

object MarkdownSerializer {
    private class Insertion(
        val index: Int,
        val symbol: String,
        val isClosing: Boolean,
        val spanStart: Int,
        val spanEnd: Int,
        /** The span's place in the list. */
        val order: Int,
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

    fun serialize(text: String, spans: List<MarkupStyleRange>): String = serialize(text, spans, Markers.Checked)

    internal fun serialize(text: String, spans: List<MarkupStyleRange>, choice: Markers): String {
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

        for (order in spans.indices) {
            val span = spans[order]
            val safeSpanStart = span.start.coerceIn(0, text.length)
            val safeSpanEnd = span.end.coerceIn(safeSpanStart, text.length)
            val markers = markersFor(span, text, safeSpanStart, safeSpanEnd, choice) ?: continue
            insertions.add(Insertion(span.start, markers.open, isClosing = false, span.start, span.end, order))
            if (markers.close.isNotEmpty()) {
                insertions.add(Insertion(span.end, markers.close, isClosing = true, span.start, span.end, order))
            }
        }

        if (insertions.isEmpty()) {
            return if (base is String) base else base.toString()
        }

        // Markers that meet at one place are written so that styles nest: a style closes
        // before another opens, the style that opened last closes first, and the style that
        // reaches furthest opens first. Styles over exactly the same text keep the order of
        // the list, which is the order they were nested in when the file was read.
        insertions.sortWith(Comparator { a, b ->
            when {
                a.index != b.index -> a.index.compareTo(b.index)
                a.isClosing != b.isClosing -> b.isClosing.compareTo(a.isClosing)
                a.isClosing -> when {
                    a.spanStart != b.spanStart -> b.spanStart.compareTo(a.spanStart)
                    else -> b.order.compareTo(a.order)
                }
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

        return out.toString()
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
        val keeps = originFits(span.style, origin, text, start, end) &&
            origin != defaultMarkers(span.style, text, start, end)
        return if (keeps) span else span.copy(origin = null)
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
            if (isBareAutolinkUrl(style.url) && regionEquals(text, start, end, style.url)) null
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
            is MarkupStyle.Link -> origin.open != "<" || regionEquals(text, start, end, style.url)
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

    /** True for an address the serializer writes as a bare URL when the link text equals it. */
    internal fun isBareAutolinkUrl(url: String): Boolean =
        (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) &&
            url.none { it.isWhitespace() }
}
