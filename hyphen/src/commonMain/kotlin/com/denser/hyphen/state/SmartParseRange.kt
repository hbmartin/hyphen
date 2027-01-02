package com.denser.hyphen.state

import com.denser.hyphen.markdown.RawRegions
import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.model.StyleSets

internal object SmartParseRange {

    fun compute(
        previousText: CharSequence,
        newText: CharSequence,
        changeOrigin: Int,
        cursorPosition: Int,
        rawLengthDifference: Int,
        isPasting: Boolean,
        isNewlineInsertion: Boolean,
        deletedNewlines: Boolean,
        safeSpans: List<MarkupStyleRange>,
    ): IntRange? {
        if (isPasting) return null

        val editEnd = if (rawLengthDifference > 0) cursorPosition else changeOrigin
        val lineStart = BlockStyleManager.lineStartAt(newText, changeOrigin)
        val safeLineEnd = maxOf(lineStart, BlockStyleManager.lineEndAt(newText, editEnd.coerceAtMost(newText.length)))

        val editedLine = newText.substring(lineStart, safeLineEnd)
        val prevLineStart = BlockStyleManager.lineStartAt(previousText, changeOrigin)
        val prevLineEnd = BlockStyleManager.lineEndAt(previousText, changeOrigin.coerceAtMost(previousText.length))
        val prevLine = if (prevLineStart <= prevLineEnd) previousText.substring(prevLineStart, prevLineEnd) else ""

        val trimmedNew = editedLine.trimStart()
        val trimmedPrev = prevLine.trimStart()
        val touchesFenceOrTable = trimmedNew.startsWith("```") ||
            trimmedNew.startsWith("~~~") ||
            trimmedPrev.startsWith("```") ||
            trimmedPrev.startsWith("~~~") ||
            trimmedNew.startsWith("|") ||
            trimmedPrev.startsWith("|")

        val touchesHtmlBlock = startsLikeHtmlTagOrAutolink(trimmedNew) ||
            startsLikeHtmlTagOrAutolink(trimmedPrev)

        val newIsQuote = trimmedNew.startsWith(">")
        val prevIsQuote = trimmedPrev.startsWith(">")
        val quoteChanged = newIsQuote != prevIsQuote
        val quoteMayNestStructure = newIsQuote && !isNewlineInsertion && !deletedNewlines &&
            trimmedNew.removePrefix(">").trimStart().let {
                it.startsWith(">") || it.startsWith("```") || it.startsWith("~~~") ||
                    it.startsWith("|") || startsLikeHtmlTagOrAutolink(it)
            }

        if (touchesFenceOrTable || touchesHtmlBlock || quoteChanged || quoteMayNestStructure) return null

        val overlapsPassthrough = safeSpans.any { span ->
            span.style is MarkupStyle.Passthrough &&
                span.start <= editEnd &&
                span.end >= changeOrigin
        }
        if (overlapsPassthrough) return null

        // A line that became a list item, or stopped being one, changes what the lines
        // after it are: `2. two` is an item after `1. one` and plain text after `1.a one`.
        // The same for an item in a quote: an empty item below `> - one` is an item of its
        // own, and below `> -x one` it is a line of that quote's paragraph.
        val listItemChanged = isListItem(trimmedNew) != isListItem(trimmedPrev)

        // A comment starts at `%%` and ends at the next one, on whatever line that is.
        if (editedLine.contains("%%") || prevLine.contains("%%")) return null
        // Front matter is the first lines of a note up to a line of `---` or `...`. Which
        // lines those are is read from the start of the text.
        if (mayChangeFrontMatter(newText, lineStart, editedLine) || mayChangeFrontMatter(previousText, prevLineStart, prevLine)) {
            return null
        }

        // Math may start on one line and end on another: `$$` above a formula and below it.
        val mayTouchMath = editedLine.contains('$') || prevLine.contains('$')

        if (isNewlineInsertion || deletedNewlines || listItemChanged || mayTouchMath) {
            if (newIsQuote || prevIsQuote) return null
            var blockStart = lineStart
            while (blockStart > 0) {
                val prevNl = newText.lastIndexOf('\n', (blockStart - 2).coerceAtLeast(0))
                val prevStart = if (prevNl == -1) 0 else prevNl + 1
                val prevLineEmpty = (prevStart until (blockStart - 1)).all { newText[it].isWhitespace() }
                if (prevLineEmpty) break
                blockStart = prevStart
            }
            var blockEnd = safeLineEnd
            while (blockEnd < newText.length) {
                val nextStart = blockEnd + 1
                val nextEnd = BlockStyleManager.lineEndAt(newText, nextStart)
                val nextLineEmpty = (nextStart until nextEnd).all { newText[it].isWhitespace() }
                if (nextLineEmpty) break
                blockEnd = nextEnd
            }
            val overlapsBlockPassthrough = safeSpans.any { span ->
                span.style is MarkupStyle.Passthrough &&
                    span.start <= blockEnd &&
                    span.end >= blockStart
            }
            if (overlapsBlockPassthrough) return null
            return blockStart until blockEnd
        }

        // A raw piece that starts on the edited line and ends on another, such as
        // `[[a` and `b]]` on two lines, is found only by reading both.
        val rawCrossesTheLine = safeSpans.any { span ->
            span.style is MarkupStyle.Passthrough &&
                span.start <= prevLineEnd && span.end >= prevLineStart &&
                (span.start < prevLineStart || span.end > prevLineEnd)
        }
        if (rawCrossesTheLine) return null

        return lineStart until safeLineEnd
    }

    /**
     * True when a change to [line], which starts at [lineStart] of [text], may make front
     * matter of the start of [text] or unmake it: the text starts with `---`, and the
     * line is one of the three that decide it. Those are the first line, the line after
     * it, which has to be a setting, and a line of `---` that closes it.
     */
    private fun mayChangeFrontMatter(text: CharSequence, lineStart: Int, line: String): Boolean {
        if (text.length < 3 || text[0] != '-' || text[1] != '-' || text[2] != '-') return false
        if (lineStart == 0) return true
        if (RawRegions.isClosingLine(line, 0, line.trimEnd().length)) return true
        return lineStart == BlockStyleManager.lineEndAt(text, 0) + 1
    }

    /** True when [line], or what follows its quote markers, starts with a list marker. */
    private fun isListItem(line: String): Boolean {
        val lead = BlockStyleManager.quoteLeadLength(line, 0, line.length)
        val inside = if (lead == 0) line else line.substring(lead).trimStart()
        return BlockStyleManager.listPrefix(inside) != null
    }

    fun isEditStrictlyInsideCodeFenceBody(
        span: MarkupStyleRange,
        previousText: CharSequence,
        newText: CharSequence,
        changeOrigin: Int,
        rawLengthDifference: Int,
    ): Boolean {
        val style = span.style as? MarkupStyle.Passthrough ?: return false
        val raw = style.rawMarkdown
        if (!raw.startsWith("```") && !raw.startsWith("~~~")) return false
        if (raw.length != span.end - span.start) return false

        val firstNl = raw.indexOf('\n')
        val lastNl = raw.lastIndexOf('\n')
        if (firstNl == -1 || lastNl <= firstNl) return false

        val bodyStartAbs = span.start + firstNl + 1
        val bodyEndAbs = span.start + lastNl
        val editEndPrev = if (rawLengthDifference < 0) changeOrigin - rawLengthDifference else changeOrigin
        if (changeOrigin < bodyStartAbs || editEndPrev > bodyEndAbs) return false

        val editEndNew = (if (rawLengthDifference > 0) changeOrigin + rawLengthDifference else changeOrigin)
            .coerceAtMost(newText.length)
        val newLineStart = BlockStyleManager.lineStartAt(newText, changeOrigin)
        val newLineEnd = BlockStyleManager.lineEndAt(newText, editEndNew)
        val prevLineStart = BlockStyleManager.lineStartAt(previousText, changeOrigin)
        val prevLineEnd = BlockStyleManager.lineEndAt(previousText, editEndPrev.coerceAtMost(previousText.length))

        return !anyLineStartsWithFence(newText, newLineStart, maxOf(newLineStart, newLineEnd)) &&
            !anyLineStartsWithFence(previousText, prevLineStart, maxOf(prevLineStart, prevLineEnd))
    }

    private fun anyLineStartsWithFence(text: CharSequence, start: Int, end: Int): Boolean {
        var pos = start
        while (pos <= end) {
            var linePos = pos
            while (linePos < end && (text[linePos] == ' ' || text[linePos] == '\t')) {
                linePos++
            }
            if (linePos + 3 <= text.length &&
                ((text[linePos] == '`' && text[linePos + 1] == '`' && text[linePos + 2] == '`') ||
                    (text[linePos] == '~' && text[linePos + 1] == '~' && text[linePos + 2] == '~'))
            ) {
                return true
            }
            val nextNl = text.indexOf('\n', pos)
            if (nextNl == -1 || nextNl >= end) break
            pos = nextNl + 1
        }
        return false
    }

    private fun startsLikeHtmlTagOrAutolink(trimmed: String): Boolean {
        if (trimmed.length < 2 || trimmed[0] != '<') return false
        val next = trimmed[1]
        return next.isLetter() || next == '/' || next == '!' || next == '?'
    }

    /**
     * Takes inline styles off the text of code spans and raw blocks that a re-read found
     * ([suppressors]): a style cannot start or end inside one.
     *
     * A style that reaches around the whole of a raw piece inside a line stays as it is:
     * `_[x]_` is what a file says, reading the file gives exactly that, and the raw piece
     * is found again by every re-read of its line. A raw block of several lines is a block
     * of its own, which no inline style runs across. A code span found by a re-read has
     * just been typed, and typing one around styled text takes the style off it.
     */
    fun suppressInlineStylesInRanges(
        spans: List<MarkupStyleRange>,
        suppressors: List<MarkupStyleRange>,
    ): List<MarkupStyleRange> {
        var result = spans
        for (suppressor in suppressors) {
            val insideALine = (suppressor.style as? MarkupStyle.Passthrough)?.rawMarkdown?.contains('\n') == false
            result = result.flatMap { span ->
                val isSuppressible = span.style in StyleSets.allInline &&
                    span.style !in StyleSets.allHeadings &&
                    span.style !is MarkupStyle.InlineCode
                val reachesAround = insideALine && span.start <= suppressor.start && span.end >= suppressor.end
                if (!isSuppressible || reachesAround) {
                    listOf(span)
                } else {
                    SpanManager.subtractRange(span, suppressor.start, suppressor.end)
                }
            }
        }
        return result
    }
}
