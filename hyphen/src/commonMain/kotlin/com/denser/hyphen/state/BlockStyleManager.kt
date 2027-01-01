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

    private fun matchCheckboxPrefixLength(unindentedLine: String, checked: Boolean): Int {
        if (unindentedLine.length < 6) return 0
        val marker = unindentedLine[0]
        if (marker != '-' && marker != '*') return 0
        if (!isSpace(unindentedLine[1])) return 0
        if (unindentedLine[2] != '[' || unindentedLine[4] != ']') return 0
        val checkChar = unindentedLine[3]
        val validCheck = if (checked) checkChar == 'x' || checkChar == 'X' else checkChar == ' ' || checkChar == '\t'
        if (!validCheck || !isSpace(unindentedLine[5])) return 0
        return 6
    }

    internal fun matchCheckboxUncheckedPrefixLength(unindentedLine: String): Int =
        matchCheckboxPrefixLength(unindentedLine, checked = false)

    internal fun matchCheckboxCheckedPrefixLength(unindentedLine: String): Int =
        matchCheckboxPrefixLength(unindentedLine, checked = true)

    internal fun matchBulletPrefixLength(unindentedLine: String): Int {
        if (unindentedLine.length < 2) return 0
        val marker = unindentedLine[0]
        if (marker != '-' && marker != '*' && marker != '•') return 0
        if (!isSpace(unindentedLine[1])) return 0
        return 2
    }

    internal fun matchOrderedPrefixLength(unindentedLine: String): Int {
        var i = 0
        while (i < unindentedLine.length && unindentedLine[i] in '0'..'9') i++
        if (i == 0 || i + 1 >= unindentedLine.length) return 0
        if (unindentedLine[i] != '.') return 0
        if (!isSpace(unindentedLine[i + 1])) return 0
        return i + 2
    }

    internal fun matchBlockquotePrefixLength(line: String): Int {
        if (line.length < 2) return 0
        if (line[0] != '>' || !isSpace(line[1])) return 0
        return 2
    }

    private fun isCheckboxPrefixOnly(unindentedLine: String): Boolean {
        if (unindentedLine.length !in 5..6) return false
        val marker = unindentedLine[0]
        if (marker != '-' && marker != '*') return false
        if (!isSpace(unindentedLine[1])) return false
        if (unindentedLine[2] != '[' || unindentedLine[4] != ']') return false
        return unindentedLine.length == 5 || isSpace(unindentedLine[5])
    }

    private fun isBulletPrefixOnly(unindentedLine: String): Boolean {
        if (unindentedLine.length !in 1..2) return false
        val marker = unindentedLine[0]
        if (marker != '-' && marker != '*' && marker != '•') return false
        return unindentedLine.length == 1 || isSpace(unindentedLine[1])
    }

    private fun isOrderedPrefixOnly(unindentedLine: String): Boolean {
        var i = 0
        while (i < unindentedLine.length && unindentedLine[i] in '0'..'9') i++
        if (i == 0 || i >= unindentedLine.length || unindentedLine[i] != '.') return false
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
            val unindented = lineText.substring(leadingIndentLength(lineText))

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

        val indentLen = leadingIndentLength(fullLineText)
        val indent = fullLineText.substring(0, indentLen)
        val unindentedLine = fullLineText.substring(indentLen)

        val styleCheckIndex = lineStart + indentLen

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
            state.isStyleAt(styleCheckIndex, MarkupStyle.Blockquote) ->
                matchBlockquotePrefixLength(fullLineText)
            else -> 0
        }

        if (prefixEndOffset > 0 && cursor < lineStart + indentLen + prefixEndOffset) {
            return false
        }

        return when {
            state.isStyleAt(styleCheckIndex, MarkupStyle.CheckboxUnchecked) ||
                state.isStyleAt(styleCheckIndex, MarkupStyle.CheckboxChecked) -> {
                if (isCheckboxPrefixOnly(unindentedLine)) {
                    buffer.replace(lineStart, lineEnd, "")
                } else {
                    val prefix = if (unindentedLine.startsWith("*")) "* [ ] " else "- [ ] "
                    buffer.insert(cursor, "\n$indent$prefix")
                }
                true
            }

            state.isStyleAt(styleCheckIndex, MarkupStyle.BulletList) -> {
                if (isBulletPrefixOnly(unindentedLine)) {
                    buffer.replace(lineStart, lineEnd, "")
                } else {
                    val prefix = if (unindentedLine.isNotEmpty()) {
                        val firstChar = unindentedLine[0]
                        if (firstChar == '-' || firstChar == '*' || firstChar == '•') {
                            if (unindentedLine.length >= 2 && isSpace(unindentedLine[1])) {
                                unindentedLine.take(2)
                            } else {
                                "$firstChar "
                            }
                        } else "- "
                    } else "- "
                    buffer.insert(cursor, "\n$indent$prefix")
                }
                true
            }

            state.isStyleAt(styleCheckIndex, MarkupStyle.OrderedList) -> {
                if (isOrderedPrefixOnly(unindentedLine)) {
                    buffer.replace(lineStart, lineEnd, "")
                } else {
                    val dotIndex = unindentedLine.indexOf('.')
                    val currentNumber = if (dotIndex != -1) unindentedLine.substring(0, dotIndex).toIntOrNull() ?: 1 else 1
                    buffer.insert(cursor, "\n$indent${currentNumber + 1}. ")
                }
                true
            }

            state.isStyleAt(styleCheckIndex, MarkupStyle.Blockquote) -> {
                if (isBlockquotePrefixOnly(fullLineText)) {
                    buffer.replace(lineStart, lineEnd, "")
                } else {
                    buffer.insert(cursor, "\n> ")
                }
                true
            }

            else -> false
        }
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

        val firstLineEnd = lineEndAt(bufferText, lineStarts.first())
        val firstLineText = bufferText.substring(lineStarts.first(), firstLineEnd)
        val firstUnindented = firstLineText.substring(leadingIndentLength(firstLineText))

        val isRemoving = isBlockLine(lineStarts.first()) && when (style) {
            is MarkupStyle.CheckboxUnchecked, is MarkupStyle.CheckboxChecked ->
                matchCheckboxUncheckedPrefixLength(firstUnindented) > 0 ||
                    matchCheckboxCheckedPrefixLength(firstUnindented) > 0
            is MarkupStyle.OrderedList -> matchOrderedPrefixLength(firstUnindented) > 0
            is MarkupStyle.BulletList -> matchBulletPrefixLength(firstUnindented) > 0 &&
                matchCheckboxUncheckedPrefixLength(firstUnindented) == 0 &&
                matchCheckboxCheckedPrefixLength(firstUnindented) == 0
            is MarkupStyle.Blockquote -> matchBlockquotePrefixLength(firstLineText) > 0
            else -> false
        }

        var currentSpans = spans.toList()
        // How many of the selected lines were given a number they did not have.
        var freshItems = 0

        for (i in lineStarts.indices.reversed()) {
            val lineStart = lineStarts[i]
            val lineEnd = bufferText.indexOf('\n', lineStart).let { if (it == -1) buffer.length else it }
            val lineText = bufferText.substring(lineStart, lineEnd)

            val leadingIndentLen = leadingIndentLength(lineText)
            val unindentedText = lineText.substring(leadingIndentLen)

            val marked = isBlockLine(lineStart)
            val orderedLen = if (marked) matchOrderedPrefixLength(unindentedText) else 0
            val checkboxLen = if (marked) {
                maxOf(
                    matchCheckboxUncheckedPrefixLength(unindentedText),
                    matchCheckboxCheckedPrefixLength(unindentedText)
                )
            } else {
                0
            }
            val bulletLen = if (marked) matchBulletPrefixLength(unindentedText) else 0
            val blockquoteLen = if (marked) matchBlockquotePrefixLength(lineText) else 0

            val existingPrefixLen = when {
                orderedLen > 0 -> orderedLen
                checkboxLen > 0 -> checkboxLen
                bulletLen > 0 -> bulletLen
                blockquoteLen > 0 -> blockquoteLen
                else -> 0
            }

            val prefixStart = lineStart + leadingIndentLen

            if (isRemoving) {
                val matchTarget = when (style) {
                    is MarkupStyle.CheckboxUnchecked, is MarkupStyle.CheckboxChecked -> checkboxLen > 0
                    is MarkupStyle.OrderedList -> orderedLen > 0
                    is MarkupStyle.BulletList -> bulletLen > 0 && checkboxLen == 0
                    is MarkupStyle.Blockquote -> blockquoteLen > 0
                    else -> false
                }

                if (matchTarget && existingPrefixLen > 0) {
                    buffer.replace(prefixStart, prefixStart + existingPrefixLen, "")
                    currentSpans = SpanManager.shiftSpans(currentSpans, prefixStart, -existingPrefixLen)
                }
            } else {
                val actualPrefix = if (style is MarkupStyle.OrderedList) "1. " else prefix

                if (existingPrefixLen > 0) {
                    val existingPrefix = unindentedText.take(existingPrefixLen)
                    if (existingPrefix != actualPrefix) {
                        buffer.replace(prefixStart, prefixStart + existingPrefixLen, actualPrefix)
                        val diff = actualPrefix.length - existingPrefixLen
                        currentSpans = SpanManager.shiftSpans(currentSpans, prefixStart, diff, push = true)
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

        // 2 for a numbered item, 1 for a line of a bullet list nested in the list, else 0.
        fun kind(lineStart: Int): Int {
            val lineEnd = lineEndAt(text, lineStart)
            if (lineStart == lineEnd || isRaw(lineStart, lineEnd)) return 0
            val line = text.substring(lineStart, lineEnd)
            val indent = leadingIndentLength(line)
            val unindented = line.substring(indent)
            if (matchOrderedPrefixLength(unindented) > 0) return 2
            return if (indent > 0 && matchBulletPrefixLength(unindented) > 0) 1 else 0
        }

        val anchorStart = lineStartAt(text, anchor.coerceIn(0, text.length))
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
        var lineStart = first
        var freshLeft = if (first == anchorStart) freshItems else 0
        while (lineStart <= text.length) {
            val lineKind = kind(lineStart)
            if (lineKind == 0) break
            val lineEnd = lineEndAt(text, lineStart)
            val line = text.substring(lineStart, lineEnd)
            val indent = leadingIndentLength(line)
            if (lineKind == 1) {
                counters.keys.removeAll { it >= indent }
            } else {
                val unindented = line.substring(indent)
                val length = matchOrderedPrefixLength(unindented)
                counters.keys.removeAll { it > indent }
                val previous = counters[indent]
                val number = if (previous != null) {
                    previous + 1
                } else if (freshLeft > 0) {
                    startNumberAfter(text, lineStart, indent, freshLeft, ::kind)
                } else {
                    unindented.substring(0, length - 2).toIntOrNull() ?: 1
                }
                if (freshLeft > 0) freshLeft--
                counters[indent] = number
                val prefix = "$number. "
                if (prefix != unindented.substring(0, length)) items.add(Item(lineStart + indent, length, prefix))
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
            val line = text.substring(start, lineEnd)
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
        val lineText = bufferText.substring(lineStart, lineEnd)

        val indentLen = leadingIndentLength(lineText)
        val unindented = lineText.substring(indentLen)
        val prefixStart = lineStart + indentLen
        val isInPrefix = offset >= lineStart && offset <= prefixStart + 6

        if (!strictPrefixCheck || isInPrefix) {
            // Only the mark between the brackets changes: the item keeps the list marker
            // and the spacing it was written with.
            if (matchCheckboxUncheckedPrefixLength(unindented) > 0) {
                buffer.replace(prefixStart + 3, prefixStart + 4, "x")
                return true to spans
            }
            if (matchCheckboxCheckedPrefixLength(unindented) > 0) {
                buffer.replace(prefixStart + 3, prefixStart + 4, " ")
                return true to spans
            }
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
            val lineText = bufferText.substring(start, lineEnd)
            val indentLen = leadingIndentLength(lineText)
            // A heading starts its line: spaces before it are not kept by a file.
            val isHeadingLine = currentSpans.any {
                it.style in StyleSets.allHeadings && it.start == start && it.end > start
            }
            if (isHeadingLine) continue

            if (!isShift) {
                buffer.insert(start, indentString)
                currentSpans = SpanManager.shiftSpans(currentSpans, start, indentString.length, push = true)
                modified = true
            } else {
                if (indentLen > 0) {
                    val removeCount = minOf(indentSpaces.coerceAtLeast(1), indentLen)
                    buffer.replace(start, start + removeCount, "")
                    currentSpans = SpanManager.shiftSpans(currentSpans, start, -removeCount)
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
