package com.denser.hyphen.testing

import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.MarkdownParser

/**
 * Splits Markdown into the top-level blocks an edit is allowed to rewrite.
 *
 * A block is a run of top-level nodes with no blank line between them, so a whole list,
 * quote, table or fence is one block, and so is a heading with the paragraph directly
 * under it. The stock GFM parser does the splitting, not Hyphen's own flavour, so a fault
 * in Hyphen's parser rules cannot hide itself here. Lines may end in any of the three ways
 * a file can end them.
 */
object BlockSegmenter {

    /** Blocks as `[start, end)` offsets into [markdown], in order, not touching. */
    fun blocks(source: String): List<IntRange> {
        // A byte order mark is no part of the first line.
        val mark = if (source.startsWith('\uFEFF')) 1 else 0
        val markdown = withPlainLineEnds(source.substring(mark))
        val nodes = try {
            MarkdownParser(GFMFlavourDescriptor())
                .buildMarkdownTreeFromString(markdown)
                .children
                .filter { it.type != MarkdownTokenTypes.EOL && it.type != MarkdownTokenTypes.WHITE_SPACE }
                .filter { it.endOffset > it.startOffset }
        } catch (t: Throwable) {
            // The splitter is a measuring tool. If it cannot read the text, the whole
            // text is one block and the per-block rule has nothing to say.
            return if (source.isEmpty()) emptyList() else listOf(0 until source.length)
        }

        val merged = mutableListOf<IntArray>()
        for (node in nodes) {
            val last = merged.lastOrNull()
            if (last != null && !hasBlankLine(markdown, last[1], node.startOffset)) {
                last[1] = node.endOffset
            } else {
                merged.add(intArrayOf(node.startOffset, node.endOffset))
            }
        }
        return merged.map { (it[0] + mark) until (it[1] + mark) }
    }

    /**
     * [source] with every line end as the parser knows it, and every character where it
     * was: the stock parser ends a line only at a line feed, so a carriage return alone
     * becomes one, and the carriage return of a pair becomes a space at the end of its line.
     */
    private fun withPlainLineEnds(source: String): String {
        if ('\r' !in source) return source
        val out = StringBuilder(source)
        for (i in source.indices) {
            if (source[i] != '\r') continue
            out[i] = if (i + 1 < source.length && source[i + 1] == '\n') ' ' else '\n'
        }
        return out.toString()
    }

    private fun hasBlankLine(text: String, from: Int, to: Int): Boolean {
        var newlines = 0
        for (i in from until to.coerceAtMost(text.length)) {
            if (text[i] == '\n') {
                newlines++
                if (newlines >= 2) return true
            }
        }
        return false
    }

    /**
     * The part of [before] an edit may rewrite, given where the edit sits in it: from the
     * end of the last block wholly before the edit to the start of the first block wholly
     * after it. Gaps next to a touched block belong to it, so joining and splitting blocks
     * stays legal.
     */
    fun allowedWindow(before: String, editStart: Int, editEnd: Int): Window {
        var windowStart = 0
        var windowEnd = before.length
        for (block in blocks(before)) {
            val blockEnd = block.last + 1
            if (blockEnd < editStart) windowStart = maxOf(windowStart, blockEnd)
            if (block.first > editEnd) windowEnd = minOf(windowEnd, block.first)
        }
        return Window(windowStart, windowEnd)
    }

    /** `[start, end)` in the text it was computed for. */
    data class Window(val start: Int, val end: Int)
}

/** Length of the longest common prefix of [a] and [b]. */
fun commonPrefixLength(a: String, b: String): Int {
    val max = minOf(a.length, b.length)
    var i = 0
    while (i < max && a[i] == b[i]) i++
    return i
}

/** Length of the longest common suffix of [a] and [b]. */
fun commonSuffixLength(a: String, b: String): Int {
    val max = minOf(a.length, b.length)
    var i = 0
    while (i < max && a[a.length - 1 - i] == b[b.length - 1 - i]) i++
    return i
}
