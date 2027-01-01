package com.denser.hyphen.state

import com.denser.hyphen.markdown.MarkdownSerializer
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.StyleSets

internal object SpanManager {

    fun shiftSpans(
        currentSpans: List<MarkupStyleRange>,
        changeStart: Int,
        lengthDifference: Int,
        push: Boolean = false
    ): List<MarkupStyleRange> {
        if (lengthDifference == 0) return currentSpans
        val deleteEnd = if (lengthDifference < 0) changeStart - lengthDifference else changeStart

        return currentSpans.mapNotNull { span ->
            val isAtomic = span.style is MarkupStyle.Mention || span.style is MarkupStyle.Link ||
                           span.style is MarkupStyle.Passthrough || span.style is MarkupStyle.Escaped
            
            when {
                changeStart > span.end || (changeStart == span.end && (isAtomic || !push)) -> span
                changeStart < span.start || (changeStart == span.start && ((isAtomic && lengthDifference > 0) || push)) -> {
                    if (lengthDifference < 0 && changeStart < span.start && deleteEnd > span.start) {
                        val newEnd = (span.end + lengthDifference).coerceAtLeast(changeStart)
                        if (changeStart == newEnd) null else span.copy(start = changeStart, end = newEnd)
                    } else {
                        val newStart = (span.start + lengthDifference).coerceAtLeast(0)
                        val newEnd = (span.end + lengthDifference).coerceAtLeast(newStart)
                        if (newStart == newEnd) null else span.copy(start = newStart, end = newEnd)
                    }
                }
                else -> {
                    val newEnd = if (lengthDifference < 0 && deleteEnd > span.end) {
                        changeStart
                    } else {
                        span.end + lengthDifference
                    }.coerceAtLeast(span.start)
                    if (span.start == newEnd) null else span.copy(end = newEnd)
                }
            }
        }
    }

    /**
     * Adds the spans a re-read [found] to the [existing] ones, which are already in place
     * for [text], the text that was re-read.
     */
    fun mergeSpans(
        existing: List<MarkupStyleRange>,
        found: List<MarkupStyleRange>,
        text: CharSequence? = null,
    ): List<MarkupStyleRange> {
        val markdown = keepWrittenLinks(existing, found, text)
        val inlineMarkdownKeys = markdown
            .filter { !BlockStyleManager.isBlockStyle(it.style) }
            .map { Triple(it.style::class, it.start, it.end) }
            .toHashSet()

        val replaceableNewRanges = markdown.filter {
            it.style is MarkupStyle.Link ||
                it.style is MarkupStyle.InlineCode ||
                it.style is MarkupStyle.Passthrough
        }

        val keptExisting = existing.filter { span ->
            if (BlockStyleManager.isBlockStyle(span.style)) return@filter false
            if (Triple(span.style::class, span.start, span.end) in inlineMarkdownKeys) return@filter false
            val replacedByOverlap = replaceableNewRanges.any { newer ->
                newer.style::class == span.style::class &&
                    span.start < newer.end &&
                    newer.start < span.end
            }
            !replacedByOverlap
        }
        return keptExisting + markdown
    }

    /**
     * A re-read finds an address in the text and makes a bare link of it. Where a link the
     * file wrote out already stands, that link wins: its address, its title and its
     * brackets are not in the text, so the re-read cannot know them. Only a bare link gives
     * way to the one found, which is how it follows its text.
     */
    private fun keepWrittenLinks(
        existing: List<MarkupStyleRange>,
        found: List<MarkupStyleRange>,
        text: CharSequence?,
    ): List<MarkupStyleRange> {
        if (text == null || found.none { it.style is MarkupStyle.Link }) return found
        val written = existing.filter { span ->
            val style = span.style
            style is MarkupStyle.Link && span.end <= text.length &&
                (span.origin != null || !regionEquals(text, span.start, span.end, style.url))
        }
        if (written.isEmpty()) return found
        return found.filterNot { span ->
            span.style is MarkupStyle.Link && span.origin == null &&
                written.any { it.start < span.end && span.start < it.end }
        }
    }

    private fun regionEquals(text: CharSequence, start: Int, end: Int, other: String): Boolean {
        if (start < 0 || end - start != other.length) return false
        for (i in other.indices) if (text[start + i] != other[i]) return false
        return true
    }

    /**
     * Joins inline spans of one style that overlap or touch, and drops repeated links.
     *
     * The order of the list is kept: a joined span stands where its first part stood. Saving
     * relies on that order for styles that cover exactly the same text, which it nests in
     * list order. A span that is not joined with anything is kept as it is, with its origin.
     * So is a span with an origin that lies inside another span of its own style, for the
     * styles a file can write inside themselves, like `*a *b* c*`. Any other style is only
     * ever there once over a piece of text, and keeps the markers of its first part.
     */
    fun consolidateSpans(spans: List<MarkupStyleRange>): List<MarkupStyleRange> {
        val slots = arrayOfNulls<MarkupStyleRange>(spans.size)
        var groups: LinkedHashMap<MarkupStyle, MutableList<Int>>? = null
        var seenAtomic: HashSet<MarkupStyleRange>? = null

        for (i in spans.indices) {
            val span = spans[i]
            val style = span.style
            when {
                BlockStyleManager.isBlockStyle(style) -> slots[i] = span
                span.start >= span.end -> {}
                isAtomic(style) -> {
                    val seen = seenAtomic ?: HashSet<MarkupStyleRange>().also { seenAtomic = it }
                    if (seen.add(span.copy(origin = null))) slots[i] = span
                }
                else -> {
                    val map = groups ?: LinkedHashMap<MarkupStyle, MutableList<Int>>().also { groups = it }
                    map.getOrPut(style) { mutableListOf() }.add(i)
                }
            }
        }

        groups?.forEach { (style, indices) ->
            if (indices.size == 1) {
                slots[indices[0]] = spans[indices[0]]
                return@forEach
            }
            val sorted = indices.sortedWith(
                compareBy<Int>({ spans[it].start }, { -spans[it].end }, { it }),
            )
            val nests = style in StyleSets.nestable
            var runStart = -1
            var runEnd = -1
            var runSlot = -1
            var runWhole: MarkupStyleRange? = null

            fun closeRun() {
                if (runSlot == -1) return
                val whole = runWhole
                slots[runSlot] = when {
                    whole == null -> MarkupStyleRange(style, runStart, runEnd)
                    whole.start == runStart && whole.end == runEnd -> whole
                    // A heading is its line however much of it was typed since: the parts
                    // are one heading, written the way its first part was.
                    style in StyleSets.allHeadings -> whole.copy(start = runStart, end = runEnd)
                    else -> MarkupStyleRange(style, runStart, runEnd)
                }
            }

            for (index in sorted) {
                val span = spans[index]
                when {
                    runSlot == -1 || span.start > runEnd -> {
                        closeRun()
                        runStart = span.start
                        runEnd = span.end
                        runSlot = index
                        runWhole = span
                    }
                    nests && span.origin != null && span.end <= runEnd -> slots[index] = span
                    else -> {
                        runEnd = maxOf(runEnd, span.end)
                        runSlot = minOf(runSlot, index)
                    }
                }
            }
            closeRun()
        }

        val result = ArrayList<MarkupStyleRange>(spans.size)
        for (slot in slots) if (slot != null) result += slot
        return result
    }

    private fun isAtomic(style: MarkupStyle): Boolean =
        style is MarkupStyle.Mention || style is MarkupStyle.Link ||
            style is MarkupStyle.CheckboxChecked || style is MarkupStyle.CheckboxUnchecked ||
            style is MarkupStyle.Passthrough || style is MarkupStyle.Escaped

    fun toggleStyle(
        currentSpans: List<MarkupStyleRange>,
        style: MarkupStyle,
        start: Int,
        end: Int
    ): List<MarkupStyleRange> {
        val fullyEncloses = currentSpans.any { it.style == style && it.start <= start && it.end >= end }
        val newSpans = if (fullyEncloses) {
            currentSpans.flatMap { span ->
                if (span.style == style && span.start < end && span.end > start) {
                    subtractRange(span, start, end)
                } else {
                    listOf(span)
                }
            }
        } else {
            currentSpans + MarkupStyleRange(style, start, end)
        }
        return consolidateSpans(newSpans)
    }

    fun applyTypingOverrides(
        currentSpans: List<MarkupStyleRange>,
        activeStyles: List<MarkupStyle>,
        changeOrigin: Int,
        insertEnd: Int
    ): List<MarkupStyleRange> {
        val inactiveStyles = StyleSets.allInline.filter { it !in activeStyles }.toHashSet()
        val updated = currentSpans.flatMap { span ->
            if (span.style in inactiveStyles && span.start < insertEnd && span.end > changeOrigin) {
                subtractRange(span, changeOrigin, insertEnd)
            } else {
                listOf(span)
            }
        }
        return updated + activeStyles.map { MarkupStyleRange(it, changeOrigin, insertEnd) }
    }

    fun subtractRange(span: MarkupStyleRange, start: Int, end: Int): List<MarkupStyleRange> = when {
        span.end <= start || span.start >= end -> listOf(span)
        span.start >= start && span.end <= end -> emptyList()
        span.start < start && span.end > end -> listOf(
            span.copy(end = start),
            span.copy(start = end),
        )
        span.start < start -> listOf(span.copy(end = start))
        else -> listOf(span.copy(start = end))
    }

    fun spliceRange(
        spans: List<MarkupStyleRange>,
        removeStart: Int,
        removeEnd: Int,
        insertedLength: Int,
        push: Boolean = false,
    ): List<MarkupStyleRange> {
        val withoutDeleted = if (removeEnd > removeStart) {
            shiftSpans(spans, removeStart, -(removeEnd - removeStart))
        } else {
            spans
        }
        return shiftSpans(withoutDeleted, removeStart, insertedLength, push)
    }

    /**
     * Gives every raw block the text it now covers in [text].
     *
     * A raw block is saved and drawn from a stored copy of its text. An operation that
     * changes lines in place without re-reading them (indenting, for one) calls this with
     * the text it has just produced, so no block keeps a copy of text that is gone.
     */
    fun refreshRawBlocks(spans: List<MarkupStyleRange>, text: CharSequence): List<MarkupStyleRange> {
        var result: MutableList<MarkupStyleRange?>? = null
        for (i in spans.indices) {
            val span = spans[i]
            val style = span.style as? MarkupStyle.Passthrough ?: continue
            val start = span.start.coerceIn(0, text.length)
            val end = span.end.coerceIn(start, text.length)
            val current = start == span.start && end == span.end &&
                MarkdownSerializer.matchesStoredRaw(text, start, end, style.rawMarkdown)
            if (current) continue

            val refreshed = if (start < end) {
                MarkupStyleRange(MarkupStyle.Passthrough(text.substring(start, end)), start, end)
            } else {
                null
            }
            val list = result ?: spans.toMutableList<MarkupStyleRange?>().also { result = it }
            list[i] = refreshed
        }
        return result?.filterNotNull() ?: spans
    }

    fun resolveChangeOrigin(cursorPosition: Int, lengthDifference: Int, textLength: Int): Int {
        val origin = if (lengthDifference > 0) cursorPosition - lengthDifference else cursorPosition
        return origin.coerceIn(0, textLength)
    }
}