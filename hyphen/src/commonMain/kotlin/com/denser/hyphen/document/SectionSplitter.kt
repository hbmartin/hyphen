package com.denser.hyphen.document

import com.denser.hyphen.markdown.MarkdownProcessor
import com.denser.hyphen.state.Seams

/**
 * Cuts the text of a Markdown file into sections of about a given size.
 *
 * A cut is made only where one top-level block ends and the next begins after an empty
 * line, and never between two parts of a list (see [Seams]). So a code fence, a table, a
 * list or a quote is always whole inside one section, and each section reads the same on
 * its own as it does in the file. The sections put back together are the file, character
 * for character.
 */
internal object SectionSplitter {

    /**
     * The sections of [source], which must not start with a byte order mark. Each is at
     * least [limit] characters long where the file allows a cut, except the last.
     */
    fun split(source: String, limit: Int): List<String> {
        if (source.length <= limit) return listOf(source)
        val cuts = cuts(source, limit)
        if (cuts.isEmpty()) return listOf(source)
        val sections = ArrayList<String>(cuts.size + 1)
        var start = 0
        for (cut in cuts) {
            sections.add(source.substring(start, cut))
            start = cut
        }
        sections.add(source.substring(start))
        return sections
    }

    /** Where [source] is cut, in rising order. */
    fun cuts(source: String, limit: Int): List<Int> {
        // The parser reads `\n` line ends. Blocks are found in such a copy and carried back
        // to the file's own characters line by line.
        val plain = source.indexOf('\r') == -1
        val normalized = if (plain) source else source.replace("\r\n", "\n").replace('\r', '\n')
        val blockStarts = try {
            MarkdownProcessor.cutPlaces(normalized)
        } catch (_: Exception) {
            return emptyList()
        }
        val sourceLines = if (plain) null else lineStarts(source)
        val normalizedLines = if (plain) null else lineStarts(normalized)
        if (sourceLines != null && normalizedLines != null && sourceLines.size != normalizedLines.size) return emptyList()

        val cuts = ArrayList<Int>()
        var sectionStart = 0
        for (blockStart in blockStarts) {
            if (blockStart - sectionStart < limit) continue
            if (!Seams.isSeamInText(normalized, blockStart)) continue
            cuts.add(if (sourceLines == null || normalizedLines == null) blockStart else sourceLines[lineOf(normalizedLines, blockStart)])
            sectionStart = blockStart
        }
        return cuts
    }

    private fun lineStarts(text: String): IntArray {
        var count = 1
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\n') count++ else if (c == '\r') {
                count++
                if (i + 1 < text.length && text[i + 1] == '\n') i++
            }
            i++
        }
        val starts = IntArray(count)
        var line = 1
        i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\n') starts[line++] = i + 1 else if (c == '\r') {
                if (i + 1 < text.length && text[i + 1] == '\n') i++
                starts[line++] = i + 1
            }
            i++
        }
        return starts
    }

    /** The line that holds [offset], which is the start of a line. */
    private fun lineOf(lineStarts: IntArray, offset: Int): Int {
        var low = 0
        var high = lineStarts.size - 1
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            if (lineStarts[mid] <= offset) low = mid else high = mid - 1
        }
        return low
    }
}
