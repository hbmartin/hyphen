package com.denser.hyphen.state

import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.insert
import androidx.compose.ui.text.TextRange
import com.denser.hyphen.markdown.CodeFenceUtils
import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.model.StyleSets

internal object BlockStyleManager {

    private fun isSpace(c: Char): Boolean = c == ' '

    /**
     * The start of the line that holds [index]. Offset 0 is always the start of the first
     * line, also when the text begins with a line break.
     */
    internal fun lineStartAt(text: CharSequence, index: Int): Int {
        if (index <= 0) return 0
        val prevNl = text.lastIndexOf('\n', index - 1)
        return if (prevNl == -1) 0 else prevNl + 1
    }

    internal fun lineEndAt(text: CharSequence, lineStart: Int): Int {
        val nextNl = text.indexOf('\n', lineStart)
        return if (nextNl == -1) text.length else nextNl
    }

    internal fun leadingIndentLength(text: CharSequence, start: Int = 0, end: Int = text.length): Int {
        var i = start
        while (i < end && (text[i] == ' ' || text[i] == '\t')) i++
        return i - start
    }

    internal fun selectedLineStarts(
        text: CharSequence,
        selStart: Int,
        selEnd: Int,
        excludeTrailingNewlineBoundary: Boolean = true,
    ): List<Int> {
        val lineStarts = mutableListOf(lineStartAt(text, selStart))
        var currentStart = lineStarts[0]
        while (currentStart < selEnd) {
            val nextNewline = text.indexOf('\n', currentStart)
            if (nextNewline == -1 || nextNewline >= selEnd) break
            if (excludeTrailingNewlineBoundary && nextNewline == selEnd - 1 && selStart != selEnd) break
            currentStart = nextNewline + 1
            lineStarts.add(currentStart)
        }
        return lineStarts
    }

    /**
     * What a list line starts with, measured from the first character after its indent.
     *
     * The marker is `-`, `*` or `+` (or the bullet the editor draws), or a number followed
     * by `.` or `)`. A task item has a checkbox after it: one to four spaces, then `[ ]`,
     * `[x]` or `[X]`, then a space.
     */
    internal class ListPrefix(
        /** The characters of the marker itself: one for a bullet, the digits and `.` or `)` for a number. */
        val markerLength: Int,
        val ordered: Boolean,
        /** Where the `[` of the checkbox is, or -1 for an item without one. */
        val boxStart: Int,
        val checked: Boolean,
        /** The whole prefix, with the space that ends it. */
        val length: Int,
    ) {
        val hasCheckbox: Boolean get() = boxStart >= 0

        /** The marker with the space after it, as an item without a checkbox has it. */
        val markerPrefixLength: Int get() = markerLength + 1
    }

    internal fun isBulletMarker(c: Char): Boolean = c == '-' || c == '*' || c == '+' || c == '•'

    internal fun isOrderedDelimiter(c: Char): Boolean = c == '.' || c == ')'

    /** The list prefix of the line that holds `text[start until end]`, which starts after the indent. */
    internal fun listPrefix(text: CharSequence, start: Int = 0, end: Int = text.length): ListPrefix? {
        if (start >= end) return null
        var i = start
        val ordered: Boolean
        if (isBulletMarker(text[i])) {
            i++
            ordered = false
        } else {
            while (i < end && text[i] in '0'..'9') i++
            if (i == start || i >= end || !isOrderedDelimiter(text[i])) return null
            i++
            ordered = true
        }
        val markerLength = i - start
        if (i >= end || !isSpace(text[i])) return null

        var box = i
        while (box < end && isSpace(text[box])) box++
        // The editor's own bullet is never written to a file, so it has no checkbox.
        val hasBox = box - i in 1..4 && box + 3 < end && text[start] != '•' &&
            text[box] == '[' && text[box + 2] == ']' && isSpace(text[box + 3]) &&
            (text[box + 1] == ' ' || text[box + 1] == '\t' || text[box + 1] == 'x' || text[box + 1] == 'X')
        return if (hasBox) {
            ListPrefix(markerLength, ordered, box - start, text[box + 1] == 'x' || text[box + 1] == 'X', box + 4 - start)
        } else {
            ListPrefix(markerLength, ordered, -1, false, markerLength + 1)
        }
    }

    private fun matchCheckboxPrefixLength(unindentedLine: String, checked: Boolean): Int {
        val prefix = listPrefix(unindentedLine) ?: return 0
        return if (prefix.hasCheckbox && prefix.checked == checked) prefix.length else 0
    }

    internal fun matchCheckboxUncheckedPrefixLength(unindentedLine: String): Int =
        matchCheckboxPrefixLength(unindentedLine, checked = false)

    internal fun matchCheckboxCheckedPrefixLength(unindentedLine: String): Int =
        matchCheckboxPrefixLength(unindentedLine, checked = true)

    /** The bullet and the space after it. A task item matches too: ask for its checkbox first. */
    internal fun matchBulletPrefixLength(unindentedLine: String): Int {
        val prefix = listPrefix(unindentedLine) ?: return 0
        return if (prefix.ordered) 0 else prefix.markerPrefixLength
    }

    /** The number, its `.` or `)` and the space after it. A numbered task item matches too. */
    internal fun matchOrderedPrefixLength(unindentedLine: String): Int {
        val prefix = listPrefix(unindentedLine) ?: return 0
        return if (prefix.ordered) prefix.markerPrefixLength else 0
    }

    /**
     * Where the two spaces that stand in for the checkbox of a task item start, in the
     * text. A bullet is hidden with its checkbox; a number stays and the checkbox follows it.
     */
    internal fun checkboxSlotStart(text: CharSequence, spanStart: Int, spanEnd: Int): Int {
        val prefix = listPrefix(text, spanStart, lineEndWithin(text, spanStart, spanEnd)) ?: return spanStart
        return if (prefix.hasCheckbox && prefix.ordered) spanStart + prefix.boxStart else spanStart
    }

    /** Where the prefix of the task item that starts at [spanStart] ends, or [spanStart] if it has none. */
    internal fun checkboxPrefixEnd(text: CharSequence, spanStart: Int, spanEnd: Int): Int {
        val prefix = listPrefix(text, spanStart, lineEndWithin(text, spanStart, spanEnd)) ?: return spanStart
        return if (prefix.hasCheckbox) spanStart + prefix.length else spanStart
    }

    private fun lineEndWithin(text: CharSequence, start: Int, end: Int): Int {
        val limit = end.coerceIn(start.coerceAtMost(text.length), text.length)
        for (i in start until limit) if (text[i] == '\n') return i
        return limit
    }

    /**
     * How much of the line from [lineStart] to [lineEnd] is quote markers: each `>` and the
     * one space after it, for a quote in a quote too. Zero when the line does not start
     * with a `>` that the editor draws as a quote, which is one followed by a space, or
     * one that is alone on its line.
     *
     * What follows the markers is the line as it would be without the quote: a paragraph,
     * a list item with its indent, a heading.
     */
    internal fun quoteLeadLength(text: CharSequence, lineStart: Int, lineEnd: Int): Int {
        if (lineStart >= lineEnd || text[lineStart] != '>') return 0
        if (lineStart + 1 < lineEnd && text[lineStart + 1] != ' ' && text[lineStart + 1] != '\t') return 0
        var i = lineStart
        while (i < lineEnd && text[i] == '>') {
            i++
            if (i < lineEnd && text[i] == ' ') i++
        }
        return i - lineStart
    }

    internal fun matchBlockquotePrefixLength(line: String): Int {
        if (line.length < 2) return 0
        if (line[0] != '>' || !isSpace(line[1])) return 0
        return 2
    }

    /** True for a task item with nothing after its checkbox, with or without the last space. */
    private fun isCheckboxPrefixOnly(unindentedLine: String): Boolean {
        val prefix = listPrefix("$unindentedLine ") ?: return false
        return prefix.hasCheckbox && unindentedLine.length in prefix.length - 1..prefix.length
    }

    private fun isBulletPrefixOnly(unindentedLine: String): Boolean {
        if (unindentedLine.length !in 1..2) return false
        if (!isBulletMarker(unindentedLine[0])) return false
        return unindentedLine.length == 1 || isSpace(unindentedLine[1])
    }

    private fun isOrderedPrefixOnly(unindentedLine: String): Boolean {
        var i = 0
        while (i < unindentedLine.length && unindentedLine[i] in '0'..'9') i++
        if (i == 0 || i >= unindentedLine.length || !isOrderedDelimiter(unindentedLine[i])) return false
        return i + 1 == unindentedLine.length ||
            (i + 2 == unindentedLine.length && isSpace(unindentedLine[i + 1]))
    }

    private fun isBlockquotePrefixOnly(fullLineText: String): Boolean {
        if (fullLineText.length !in 1..2) return false
        if (fullLineText[0] != '>') return false
        return fullLineText.length == 1 || isSpace(fullLineText[1])
    }

    fun isBlockStyle(style: MarkupStyle): Boolean {
        return style in StyleSets.allBlock
    }

    fun hasBlockStyle(text: CharSequence, selection: TextRange, style: MarkupStyle): Boolean {
        val selStart = minOf(selection.start, selection.end)
        val selEnd = maxOf(selection.start, selection.end)
        val lineStarts = selectedLineStarts(text, selStart, selEnd, excludeTrailingNewlineBoundary = false)

        return lineStarts.any { start ->
            val end = lineEndAt(text, start)
            val lineText = text.substring(start, end)
            // A list item in a quote starts after the quote's markers.
            val afterQuote = lineText.substring(quoteLeadLength(lineText, 0, lineText.length))
            val unindented = afterQuote.substring(leadingIndentLength(afterQuote))

            when (style) {
                is MarkupStyle.CheckboxUnchecked -> matchCheckboxUncheckedPrefixLength(unindented) > 0
                is MarkupStyle.CheckboxChecked -> matchCheckboxCheckedPrefixLength(unindented) > 0
                is MarkupStyle.BulletList -> matchBulletPrefixLength(unindented) > 0 &&
                    matchCheckboxUncheckedPrefixLength(unindented) == 0 &&
                    matchCheckboxCheckedPrefixLength(unindented) == 0
                is MarkupStyle.OrderedList -> matchOrderedPrefixLength(unindented) > 0
                is MarkupStyle.Blockquote -> matchBlockquotePrefixLength(lineText) > 0
                is MarkupStyle.H1 -> startsWithAt(text, start, "# ")
                is MarkupStyle.H2 -> startsWithAt(text, start, "## ")
                is MarkupStyle.H3 -> startsWithAt(text, start, "### ")
                is MarkupStyle.H4 -> startsWithAt(text, start, "#### ")
                is MarkupStyle.H5 -> startsWithAt(text, start, "##### ")
                is MarkupStyle.H6 -> startsWithAt(text, start, "###### ")
                else -> false
            }
        }
    }

    private fun startsWithAt(text: CharSequence, start: Int, prefix: String): Boolean {
        if (start < 0 || start + prefix.length > text.length) return false
        for (i in prefix.indices) {
            if (text[start + i] != prefix[i]) return false
        }
        return true
    }

    fun handleSmartEnter(state: HyphenTextState, buffer: TextFieldBuffer): Boolean {
        val bufferText = buffer.asCharSequence()
        val cursor = buffer.selection.start
        if (cursor <= 0) return false

        val lineStart = lineStartAt(bufferText, cursor)
        val lineEnd = lineEndAt(bufferText, lineStart)
        val fullLineText = bufferText.substring(lineStart, lineEnd)

        // In a quote, a list item starts after the quote's markers, and so does its
        // indent. The next line starts with the same markers.
        val lead = if (state.isStyleAt(lineStart, MarkupStyle.Blockquote)) {
            quoteLeadLength(fullLineText, 0, fullLineText.length)
        } else {
            0
        }
        val quote = fullLineText.substring(0, lead)
        val indentLen = leadingIndentLength(fullLineText, lead, fullLineText.length)
        val indent = fullLineText.substring(lead, lead + indentLen)
        val unindentedLine = fullLineText.substring(lead + indentLen)

        val styleCheckIndex = lineStart + lead + indentLen

        if (cursor >= lineEnd) {
            val fenceInfo = CodeFenceUtils.parseOpening(fullLineText)
            if (fenceInfo != null && fenceInfo.openingLineEnd == fullLineText.length) {
                val overlapsExistingFence = state.spans.any { span ->
                    val passthrough = span.style as? MarkupStyle.Passthrough ?: return@any false
                    val isClosed = CodeFenceUtils.parseOpening(passthrough.rawMarkdown)?.closingLineStart != null
                    (isClosed && styleCheckIndex in span.start until span.end) ||
                        (lineStart > span.start && lineStart <= span.end)
                }
                if (!overlapsExistingFence) {
                    val closingFence = "\n\n${fenceInfo.indent}${fenceInfo.marker}"
                    buffer.insert(cursor, closingFence)
                    buffer.selection = TextRange(cursor + 1)
                    return true
                }
            }
        }

        val prefixEndOffset = when {
            state.isStyleAt(styleCheckIndex, MarkupStyle.CheckboxUnchecked) ->
                matchCheckboxUncheckedPrefixLength(unindentedLine)
            state.isStyleAt(styleCheckIndex, MarkupStyle.CheckboxChecked) ->
                matchCheckboxCheckedPrefixLength(unindentedLine)
            state.isStyleAt(styleCheckIndex, MarkupStyle.BulletList) ->
                matchBulletPrefixLength(unindentedLine)
            state.isStyleAt(styleCheckIndex, MarkupStyle.OrderedList) ->
                matchOrderedPrefixLength(unindentedLine)
            else -> 0
        }

        // Enter in front of the text of an item or a quote line, among its markers, is an
        // ordinary line break.
        if (prefixEndOffset > 0 && cursor < lineStart + lead + indentLen + prefixEndOffset) {
            return false
        }
        if (lead >= 2 && cursor < lineStart + lead) {
            return false
        }

        return when {
            state.isStyleAt(styleCheckIndex, MarkupStyle.CheckboxUnchecked) ||
                state.isStyleAt(styleCheckIndex, MarkupStyle.CheckboxChecked) -> {
                if (isCheckboxPrefixOnly(unindentedLine)) {
                    // An empty item ends its list. In a quote the line stays a quote.
                    buffer.replace(lineStart + lead, lineEnd, "")
                } else {
                    // The next item has the marker of this one: the same bullet, or the
                    // next number with the same `.` or `)`.
                    val item = listPrefix(unindentedLine)
                    val marker = when {
                        item == null -> "-"
                        item.ordered -> nextNumber(unindentedLine, item)
                        else -> unindentedLine.substring(0, 1)
                    }
                    buffer.insert(cursor, "\n$quote$indent$marker [ ] ")
                }
                true
            }

            state.isStyleAt(styleCheckIndex, MarkupStyle.BulletList) -> {
                if (isBulletPrefixOnly(unindentedLine)) {
                    buffer.replace(lineStart + lead, lineEnd, "")
                } else {
                    val prefix = if (unindentedLine.isNotEmpty()) {
                        val firstChar = unindentedLine[0]
                        if (isBulletMarker(firstChar)) {
                            if (unindentedLine.length >= 2 && isSpace(unindentedLine[1])) {
                                unindentedLine.take(2)
                            } else {
                                "$firstChar "
                            }
                        } else "- "
                    } else "- "
                    buffer.insert(cursor, "\n$quote$indent$prefix")
                }
                true
            }

            state.isStyleAt(styleCheckIndex, MarkupStyle.OrderedList) -> {
                if (isOrderedPrefixOnly(unindentedLine)) {
                    buffer.replace(lineStart + lead, lineEnd, "")
                } else {
                    val item = listPrefix(unindentedLine)
                    val marker = if (item != null && item.ordered) nextNumber(unindentedLine, item) else "2."
                    buffer.insert(cursor, "\n$quote$indent$marker ")
                }
                true
            }

            state.isStyleAt(lineStart, MarkupStyle.Blockquote) -> {
                if (isBlockquotePrefixOnly(fullLineText) || (lead > 0 && lead + indentLen == fullLineText.length)) {
                    // A quote line with nothing on it ends the quote.
                    buffer.replace(lineStart, lineEnd, "")
                } else {
                    buffer.insert(cursor, if (lead > 0) "\n$quote" else "\n> ")
                }
                true
            }

            else -> false
        }
    }

    /** The marker of the item after the numbered item [line] starts with: one more, same delimiter. */
    private fun nextNumber(line: String, item: ListPrefix): String {
        val number = line.substring(0, item.markerLength - 1).toIntOrNull() ?: 1
        return "${number + 1}${line[item.markerLength - 1]}"
    }

    @Suppress("REDUNDANT_ELSE_IN_WHEN")
    fun applyBlockStyle(
        buffer: TextFieldBuffer,
        spans: List<MarkupStyleRange>,
        selection: TextRange,
        style: MarkupStyle
    ): List<MarkupStyleRange> {
        val prefix = when (style) {
            is MarkupStyle.BulletList -> "- "
            is MarkupStyle.OrderedList -> "1. "
            is MarkupStyle.Blockquote -> "> "
            is MarkupStyle.CheckboxUnchecked -> "- [ ] "
            is MarkupStyle.CheckboxChecked -> "- [x] "
            else -> return spans
        }

        val selStart = minOf(selection.start, selection.end)
        val selEnd = maxOf(selection.start, selection.end)
        val bufferText = buffer.asCharSequence().toString()
        val lineStarts = selectedLineStarts(bufferText, selStart, selEnd, excludeTrailingNewlineBoundary = true)

        // What looks like a list or quote marker is text when the line starts with styled
        // or escaped text and is no list item or quote: the heading `## 1. Introduction`
        // shows "1. Introduction", and `\- x` shows "- x". That text is kept.
        fun isBlockLine(lineStart: Int): Boolean {
            var first = lineStart
            while (first < bufferText.length && (bufferText[first] == ' ' || bufferText[first] == '\t')) first++
            var startsStyled = false
            for (span in spans) {
                if (isBlockStyle(span.style)) {
                    if (span.start <= lineStart && span.end > lineStart) return true
                } else if (span.start <= first && span.end > first && span.style !is MarkupStyle.Passthrough) {
                    startsStyled = true
                }
            }
            return !startsStyled
        }

        // A line is a task item when the file says so, not when its text reads like one:
        // `+ **[x] one**` is a bullet whose bold text starts with "[x]", and those
        // brackets are its text. Taking them for a checkbox would delete them.
        fun isTaskLine(lineStart: Int, lineEnd: Int): Boolean = spans.any {
            (it.style is MarkupStyle.CheckboxChecked || it.style is MarkupStyle.CheckboxUnchecked) &&
                it.start < lineEnd && it.end > lineStart
        }

        fun checkboxLengthOf(unindented: String, lineStart: Int, lineEnd: Int): Int =
            if (!isTaskLine(lineStart, lineEnd)) {
                0
            } else {
                maxOf(matchCheckboxUncheckedPrefixLength(unindented), matchCheckboxCheckedPrefixLength(unindented))
            }

        // A quote holds the lines inside it: a list item or a task item in a quote starts
        // after the quote's markers, and that is where its marker is put, changed or taken
        // away. The quote itself is put on and taken off at the start of the line.
        fun leadOf(lineStart: Int, lineEnd: Int): Int =
            if (isBlockLine(lineStart)) quoteLeadLength(bufferText, lineStart, lineEnd) else 0

        val firstLineEnd = lineEndAt(bufferText, lineStarts.first())
        val firstLead = leadOf(lineStarts.first(), firstLineEnd)
        val firstAfterQuote = bufferText.substring(lineStarts.first() + firstLead, firstLineEnd)
        val firstUnindented = firstAfterQuote.substring(leadingIndentLength(firstAfterQuote))

        val firstCheckboxLen = checkboxLengthOf(firstUnindented, lineStarts.first(), firstLineEnd)
        val isRemoving = isBlockLine(lineStarts.first()) && when (style) {
            is MarkupStyle.CheckboxUnchecked, is MarkupStyle.CheckboxChecked -> firstCheckboxLen > 0
            is MarkupStyle.OrderedList -> matchOrderedPrefixLength(firstUnindented) > 0
            is MarkupStyle.BulletList -> matchBulletPrefixLength(firstUnindented) > 0 && firstCheckboxLen == 0
            is MarkupStyle.Blockquote -> firstLead > 0
            else -> false
        }

        var currentSpans = spans.toList()
        // How many of the selected lines were given a number they did not have.
        var freshItems = 0
        // New numbers are written as the list they join writes its own: `1)` next to `2)`.
        val orderedDelimiter = if (style is MarkupStyle.OrderedList) {
            neighbourDelimiter(bufferText, lineStarts.first(), lineStarts.last())
        } else {
            '.'
        }

        for (i in lineStarts.indices.reversed()) {
            val lineStart = lineStarts[i]
            val lineEnd = bufferText.indexOf('\n', lineStart).let { if (it == -1) buffer.length else it }

            val marked = isBlockLine(lineStart)
            val lead = leadOf(lineStart, lineEnd)

            if (style is MarkupStyle.Blockquote) {
                if (isRemoving) {
                    if (lead > 0) {
                        // One quote is taken off: its `>` and the space after it.
                        val markerLength = if (lineStart + 1 < lineEnd && bufferText[lineStart + 1] == ' ') 2 else 1
                        buffer.replace(lineStart, lineStart + markerLength, "")
                        currentSpans = SpanManager.shiftSpans(currentSpans, lineStart, -markerLength)
                    }
                } else if (lead == 0) {
                    buffer.insert(lineStart, prefix)
                    currentSpans = SpanManager.shiftSpans(currentSpans, lineStart, prefix.length, push = true)
                }
                continue
            }

            val lineText = bufferText.substring(lineStart + lead, lineEnd)
            val leadingIndentLen = leadingIndentLength(lineText)
            val unindentedText = lineText.substring(leadingIndentLen)

            val orderedLen = if (marked) matchOrderedPrefixLength(unindentedText) else 0
            val checkboxLen = if (marked) checkboxLengthOf(unindentedText, lineStart, lineEnd) else 0
            val bulletLen = if (marked) matchBulletPrefixLength(unindentedText) else 0

            // A task item's prefix is its marker and its checkbox together.
            val existingPrefixLen = when {
                checkboxLen > 0 -> checkboxLen
                orderedLen > 0 -> orderedLen
                bulletLen > 0 -> bulletLen
                else -> 0
            }

            val prefixStart = lineStart + lead + leadingIndentLen

            if (isRemoving) {
                val matchTarget = when (style) {
                    is MarkupStyle.CheckboxUnchecked, is MarkupStyle.CheckboxChecked -> checkboxLen > 0
                    is MarkupStyle.OrderedList -> orderedLen > 0
                    is MarkupStyle.BulletList -> bulletLen > 0 && checkboxLen == 0
                    else -> false
                }

                if (matchTarget && existingPrefixLen > 0) {
                    // Taking the checkbox off a numbered item leaves the item its number.
                    val keptNumber = if (orderedLen > 0 && checkboxLen > 0 &&
                        (style is MarkupStyle.CheckboxUnchecked || style is MarkupStyle.CheckboxChecked)
                    ) {
                        orderedLen
                    } else {
                        0
                    }
                    val removed = existingPrefixLen - keptNumber
                    buffer.replace(prefixStart + keptNumber, prefixStart + existingPrefixLen, "")
                    currentSpans = SpanManager.shiftSpans(currentSpans, prefixStart + keptNumber, -removed)
                }
            } else {
                // An item that stays in a bullet list keeps its bullet: another one would
                // start a new list in the file.
                val ownBullet = unindentedText.firstOrNull()
                    ?.takeIf { bulletLen > 0 && (it == '*' || it == '+') }
                val actualPrefix = when {
                    style is MarkupStyle.OrderedList -> "1$orderedDelimiter "
                    ownBullet != null -> ownBullet + prefix.substring(1)
                    else -> prefix
                }

                if (existingPrefixLen > 0) {
                    val existingPrefix = unindentedText.take(existingPrefixLen)
                    if (existingPrefix != actualPrefix) {
                        buffer.replace(prefixStart, prefixStart + existingPrefixLen, actualPrefix)
                        val diff = actualPrefix.length - existingPrefixLen
                        currentSpans = if (diff < 0) {
                            // The end of the old marker is what goes: the item's styles
                            // start after the new marker, and the line starts where it did.
                            SpanManager.shiftSpans(currentSpans, prefixStart + actualPrefix.length, diff)
                        } else {
                            SpanManager.shiftSpans(currentSpans, prefixStart, diff, push = true)
                        }
                    }
                } else {
                    buffer.insert(prefixStart, actualPrefix)
                    currentSpans = SpanManager.shiftSpans(currentSpans, prefixStart, actualPrefix.length, push = true)
                }
                if (style is MarkupStyle.OrderedList && orderedLen == 0) freshItems++
            }
        }

        if (style is MarkupStyle.OrderedList) {
            val toggledEnd = lineEndAt(bufferText, lineStarts.last()) + (buffer.length - bufferText.length)
            currentSpans = renumberListAround(buffer, currentSpans, lineStarts.first(), toggledEnd, freshItems)
        }
        return currentSpans
    }

    /**
     * The `.` or `)` of the numbered item right above the line at [firstLineStart] or right
     * below the line at [lastLineStart], when it has the same indent; `.` when there is none.
     */
    private fun neighbourDelimiter(text: String, firstLineStart: Int, lastLineStart: Int): Char {
        // A list in a quote is looked at after the quote's markers; a line with other
        // quote markers is no neighbour.
        fun leadOf(lineStart: Int): Int = quoteLeadLength(text, lineStart, lineEndAt(text, lineStart))

        fun indentOf(lineStart: Int): Int =
            leadingIndentLength(text, lineStart + leadOf(lineStart), lineEndAt(text, lineStart))

        fun delimiterAt(lineStart: Int, lead: Int, indent: Int): Char? {
            val lineEnd = lineEndAt(text, lineStart)
            if (leadOf(lineStart) != lead) return null
            val from = lineStart + lead
            if (leadingIndentLength(text, from, lineEnd) != indent) return null
            val item = listPrefix(text, from + indent, lineEnd) ?: return null
            return if (item.ordered) text[from + indent + item.markerLength - 1] else null
        }

        if (firstLineStart > 0) {
            delimiterAt(lineStartAt(text, firstLineStart - 1), leadOf(firstLineStart), indentOf(firstLineStart))?.let { return it }
        }
        val below = lineEndAt(text, lastLineStart) + 1
        if (below <= text.length && below > 0 && text[below - 1] == '\n') {
            delimiterAt(below, leadOf(lastLineStart), indentOf(lastLineStart))?.let { return it }
        }
        return '.'
    }

    /**
     * Numbers the ordered list that holds the line starting at [anchor], and no other.
     *
     * The list is the run of lines around that line that are numbered items or the lines of
     * a bullet list nested in one. It ends at any other line, so at a blank line, a
     * paragraph, and the start or end of a fenced block; a line inside a raw block (a
     * fenced block, a table) is never part of it, unless it is one of the lines that were
     * just toggled, which lie between [anchor] and [toggledEnd]. Items of one indent count up by one from
     * the number the list started with. When the items at the top of the list have only
     * just been given numbers ([freshItems] of them, starting at [anchor]), the list still
     * starts with the number its first item had before.
     */
    private fun renumberListAround(
        buffer: TextFieldBuffer,
        spans: List<MarkupStyleRange>,
        anchor: Int,
        toggledEnd: Int,
        freshItems: Int,
    ): List<MarkupStyleRange> {
        val text = buffer.asCharSequence().toString()
        val raw = spans.filter { it.style is MarkupStyle.Passthrough }

        fun isRaw(lineStart: Int, lineEnd: Int) =
            (lineStart < anchor || lineStart > toggledEnd) && raw.any { it.start < lineEnd && it.end > lineStart }

        val anchorStart = lineStartAt(text, anchor.coerceIn(0, text.length))
        // A list in a quote is the lines that have the quote's markers, looked at after them.
        val lead = quoteLeadLength(text, anchorStart, lineEndAt(text, anchorStart))

        // 2 for a numbered item, 1 for a line of a bullet list nested in the list, else 0.
        fun kind(lineStart: Int): Int {
            val lineEnd = lineEndAt(text, lineStart)
            if (lineStart == lineEnd || isRaw(lineStart, lineEnd)) return 0
            if (quoteLeadLength(text, lineStart, lineEnd) != lead) return 0
            val line = text.substring(lineStart + lead, lineEnd)
            val indent = leadingIndentLength(line)
            val unindented = line.substring(indent)
            if (matchOrderedPrefixLength(unindented) > 0) return 2
            return if (indent > 0 && matchBulletPrefixLength(unindented) > 0) 1 else 0
        }

        if (kind(anchorStart) == 0) return spans

        var first = anchorStart
        while (first > 0) {
            val previous = lineStartAt(text, first - 1)
            if (kind(previous) == 0) break
            first = previous
        }

        // The lines of the list, top to bottom, with their new numbers worked out before
        // any is written, so that writing one does not move the others.
        class Item(val prefixStart: Int, val prefixLength: Int, val prefix: String)
        val items = ArrayList<Item>()
        val counters = HashMap<Int, Int>()
        // `.` or `)` of the last item of each indent: items written with the other one
        // are a list of their own, which starts with its own number.
        val delimiters = HashMap<Int, Char>()
        var lineStart = first
        var freshLeft = if (first == anchorStart) freshItems else 0
        while (lineStart <= text.length) {
            val lineKind = kind(lineStart)
            if (lineKind == 0) break
            val lineEnd = lineEndAt(text, lineStart)
            val line = text.substring(lineStart + lead, lineEnd)
            val indent = leadingIndentLength(line)
            if (lineKind == 1) {
                counters.keys.removeAll { it >= indent }
            } else {
                val unindented = line.substring(indent)
                val length = matchOrderedPrefixLength(unindented)
                val delimiter = unindented[length - 2]
                counters.keys.removeAll { it > indent }
                val previous = counters[indent]?.takeIf { delimiters[indent] == delimiter }
                val number = if (previous != null) {
                    previous + 1
                } else if (freshLeft > 0) {
                    startNumberAfter(text, lineStart, lead, indent, freshLeft, ::kind)
                } else {
                    unindented.substring(0, length - 2).toIntOrNull() ?: 1
                }
                if (freshLeft > 0) freshLeft--
                counters[indent] = number
                delimiters[indent] = delimiter
                val prefix = "$number$delimiter "
                if (prefix != unindented.substring(0, length)) items.add(Item(lineStart + lead + indent, length, prefix))
            }
            if (lineEnd >= text.length) break
            lineStart = lineEnd + 1
        }

        var current = spans
        for (item in items.asReversed()) {
            buffer.replace(item.prefixStart, item.prefixStart + item.prefixLength, item.prefix)
            current = SpanManager.shiftSpans(current, item.prefixStart + item.prefixLength, item.prefix.length - item.prefixLength)
        }
        return current
    }

    /**
     * The number a list starts with when its first [fresh] items, from the line at
     * [lineStart] on, have only just been numbered: the number of the first item of the
     * same [indent] after them, or 1 when the list has no other item.
     */
    private fun startNumberAfter(
        text: String,
        lineStart: Int,
        lead: Int,
        indent: Int,
        fresh: Int,
        kind: (Int) -> Int,
    ): Int {
        var start = lineStart
        var skipped = 0
        while (start <= text.length) {
            val lineKind = kind(start)
            if (lineKind == 0) return 1
            val lineEnd = lineEndAt(text, start)
            val line = text.substring(start + lead, lineEnd)
            val lineIndent = leadingIndentLength(line)
            if (lineKind == 2) {
                if (skipped >= fresh && lineIndent == indent) {
                    val unindented = line.substring(lineIndent)
                    val length = matchOrderedPrefixLength(unindented)
                    return unindented.substring(0, length - 2).toIntOrNull() ?: 1
                }
                skipped++
            }
            if (lineIndent < indent && skipped >= fresh) return 1
            if (lineEnd >= text.length) return 1
            start = lineEnd + 1
        }
        return 1
    }

    fun toggleCheckbox(
        buffer: TextFieldBuffer,
        spans: List<MarkupStyleRange>,
        offset: Int,
        strictPrefixCheck: Boolean
    ): Pair<Boolean, List<MarkupStyleRange>> {
        val bufferText = buffer.asCharSequence()
        if (offset < 0 || offset > bufferText.length) return false to spans

        val lineStart = lineStartAt(bufferText, offset)
        val lineEnd = lineEndAt(bufferText, lineStart)
        // A task item in a quote starts after the quote's markers.
        val lead = quoteLeadLength(bufferText, lineStart, lineEnd)
        val lineText = bufferText.substring(lineStart + lead, lineEnd)

        val indentLen = leadingIndentLength(lineText)
        val unindented = lineText.substring(indentLen)
        val prefixStart = lineStart + lead + indentLen
        val prefix = listPrefix(unindented)
        if (prefix == null || !prefix.hasCheckbox) return false to spans
        val isInPrefix = offset >= lineStart && offset <= prefixStart + prefix.length

        if (!strictPrefixCheck || isInPrefix) {
            // Only the mark between the brackets changes: the item keeps the list marker
            // and the spacing it was written with.
            val mark = prefixStart + prefix.boxStart + 1
            buffer.replace(mark, mark + 1, if (prefix.checked) " " else "x")
            return true to spans
        }
        return false to spans
    }

    fun handleIndent(state: HyphenTextState, buffer: TextFieldBuffer, isShift: Boolean, indentSpaces: Int = 2): Boolean {
        val bufferText = buffer.asCharSequence()
        val selStart = minOf(buffer.selection.start, buffer.selection.end)
        val selEnd = maxOf(buffer.selection.start, buffer.selection.end)

        val lineStarts = selectedLineStarts(bufferText, selStart, selEnd, excludeTrailingNewlineBoundary = true)

        val indentString = " ".repeat(indentSpaces.coerceAtLeast(1))

        var modified = false
        var currentSpans = state.spans
        for (start in lineStarts.reversed()) {
            val lineEnd = bufferText.indexOf('\n', start).let { if (it == -1) buffer.length else it }
            // In a quote the line is indented after the quote's markers: spaces before
            // them would make the line something else than a quote.
            val quoted = currentSpans.any { it.style is MarkupStyle.Blockquote && it.start <= start && it.end > start }
            val from = start + if (quoted) quoteLeadLength(bufferText, start, lineEnd) else 0
            val indentLen = leadingIndentLength(bufferText, from, lineEnd)
            // A heading starts its line: spaces before it are not kept by a file.
            val isHeadingLine = currentSpans.any {
                it.style in StyleSets.allHeadings && it.start == from && it.end > from
            }
            if (isHeadingLine) continue

            if (!isShift) {
                buffer.insert(from, indentString)
                currentSpans = SpanManager.shiftSpans(currentSpans, from, indentString.length, push = true)
                modified = true
            } else {
                if (indentLen > 0) {
                    val removeCount = minOf(indentSpaces.coerceAtLeast(1), indentLen)
                    buffer.replace(from, from + removeCount, "")
                    currentSpans = SpanManager.shiftSpans(currentSpans, from, -removeCount)
                    modified = true
                }
            }
        }
        if (modified) {
            // Indenting changes lines in place, also inside a code block or a table.
            state.replaceSpans(SpanManager.refreshRawBlocks(currentSpans, buffer.asCharSequence()))
        }
        return modified
    }
}
