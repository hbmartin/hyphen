package com.denser.hyphen.model

import androidx.compose.runtime.Immutable

/** How the text of a table column is aligned, as the row of dashes under the header says. */
enum class TableAlignment { None, Left, Center, Right }

/**
 * One cell of a table.
 *
 * @property source The cell as the file writes it, without the spaces around it and with
 *   `\|` as `|`. It is Markdown: `**bold**` is still written out.
 * @property start Where the cell's text starts in the table's source. Equal to [end] for a
 *   cell a short row does not have.
 * @property end Where the cell's text ends in the table's source.
 */
@Immutable
data class TableCell(val source: String, val start: Int, val end: Int)

/**
 * A GFM table, read from its source.
 *
 * The editor keeps a table as source: a [MarkupStyle.Passthrough] whose text is saved as it
 * is. This is the same table taken apart, for drawing it as a grid.
 *
 * Every row has [columnCount] cells: a row the file writes shorter is filled up with empty
 * cells, and the cells a row has too many are left out, as GFM does.
 *
 * @property alignments The alignment of each column.
 * @property header The header row.
 * @property rows The rows under the row of dashes, in order.
 */
@Immutable
class MarkdownTable internal constructor(
    val alignments: List<TableAlignment>,
    val header: List<TableCell>,
    val rows: List<List<TableCell>>,
) {
    val columnCount: Int get() = alignments.size

    /** The cells of source line [line]: 0 is the header, 1 the row of dashes (null), 2 the first row. */
    fun cellsOfLine(line: Int): List<TableCell>? = when {
        line == 0 -> header
        line >= 2 -> rows.getOrNull(line - 2)
        else -> null
    }

    companion object {
        /**
         * Reads [source] as a table, or returns null when it is none: it needs a header
         * row, a row of dashes under it with as many cells, and nothing in it but rows.
         *
         * The row of dashes needs a pipe. Without one the two lines are a heading with a
         * line of dashes under it, which is what GitHub shows as well.
         */
        fun parse(source: String): MarkdownTable? {
            val firstEnd = source.indexOf('\n')
            if (firstEnd == -1) return null
            val secondEnd = source.indexOf('\n', firstEnd + 1).let { if (it == -1) source.length else it }
            if (!looksLikeOne(source)) return null
            val alignments = alignmentsOf(source, firstEnd + 1, secondEnd) ?: return null
            val header = cellsOf(source, 0, firstEnd, alignments.size, exact = true) ?: return null
            val rows = ArrayList<List<TableCell>>()
            var lineStart = secondEnd + 1
            while (lineStart <= source.length && secondEnd < source.length) {
                val lineEnd = source.indexOf('\n', lineStart).let { if (it == -1) source.length else it }
                if (isBlank(source, lineStart, lineEnd)) {
                    // Only the end of the source may be empty.
                    if (lineEnd < source.length && !isBlank(source, lineEnd, source.length)) return null
                    break
                }
                rows += cellsOf(source, lineStart, lineEnd, alignments.size, exact = false) ?: return null
                if (lineEnd == source.length) break
                lineStart = lineEnd + 1
            }
            return MarkdownTable(alignments, header, rows)
        }

        /**
         * True when the second line of [source] is a row of dashes, which is what makes the
         * lines around it a table. Cheaper than [parse], for telling a table from other source.
         */
        fun looksLikeOne(source: String): Boolean {
            val firstEnd = source.indexOf('\n')
            if (firstEnd == -1) return false
            val secondEnd = source.indexOf('\n', firstEnd + 1).let { if (it == -1) source.length else it }
            var dashes = false
            var pipes = false
            for (i in firstEnd + 1 until secondEnd) {
                when (source[i]) {
                    '-' -> dashes = true
                    '|' -> pipes = true
                    ':', ' ', '\t', '\r' -> {}
                    else -> return false
                }
            }
            return dashes && pipes
        }

        /** The alignments the row of dashes from [start] to [end] gives, or null when it is no such row. */
        private fun alignmentsOf(source: String, start: Int, end: Int): List<TableAlignment>? {
            val cells = cellsOf(source, start, end, -1, exact = true) ?: return null
            if (cells.isEmpty()) return null
            val out = ArrayList<TableAlignment>(cells.size)
            for (cell in cells) {
                val text = cell.source
                val left = text.startsWith(':')
                val right = text.length > 1 && text.endsWith(':')
                val from = if (left) 1 else 0
                val to = if (right) text.length - 1 else text.length
                if (from >= to) return null
                for (i in from until to) if (text[i] != '-') return null
                out += when {
                    left && right -> TableAlignment.Center
                    left -> TableAlignment.Left
                    right -> TableAlignment.Right
                    else -> TableAlignment.None
                }
            }
            return out
        }

        /**
         * The cells of the row from [start] to [end]. With [count] of -1 as many as the row
         * has; else [count] of them: filled up or cut off, or with [exact] null when the row
         * has another number.
         */
        private fun cellsOf(source: String, start: Int, end: Int, count: Int, exact: Boolean): List<TableCell>? {
            var from = start
            var to = end
            if (to > from && source[to - 1] == '\r') to--
            while (from < to && (source[from] == ' ' || source[from] == '\t')) from++
            while (to > from && (source[to - 1] == ' ' || source[to - 1] == '\t')) to--
            if (from == to) return null
            if (source[from] == '|') from++
            // The pipe that closes the row, unless a backslash makes it text.
            if (to > from && source[to - 1] == '|' && !isEscaped(source, from, to - 1)) to--

            val cells = ArrayList<TableCell>()
            var cellStart = from
            var i = from
            while (i <= to) {
                if (i == to || source[i] == '|') {
                    cells += cell(source, cellStart, i)
                    cellStart = i + 1
                } else if (source[i] == '\\' && i + 1 < to) {
                    i++
                }
                i++
            }
            if (count == -1 || cells.size == count) return cells
            if (exact) return null
            if (cells.size > count) return cells.subList(0, count)
            while (cells.size < count) cells += TableCell("", to, to)
            return cells
        }

        /** True when the character at [at] has an odd number of backslashes before it, back to [from]. */
        private fun isEscaped(source: String, from: Int, at: Int): Boolean {
            var backslashes = 0
            var i = at - 1
            while (i >= from && source[i] == '\\') {
                backslashes++
                i--
            }
            return backslashes % 2 == 1
        }

        private fun cell(source: String, start: Int, end: Int): TableCell {
            var from = start
            var to = end
            while (from < to && (source[from] == ' ' || source[from] == '\t')) from++
            while (to > from && (source[to - 1] == ' ' || source[to - 1] == '\t')) to--
            val text = source.substring(from, to)
            return TableCell(if (text.contains("\\|")) text.replace("\\|", "|") else text, from, to)
        }

        private fun isBlank(source: String, start: Int, end: Int): Boolean {
            for (i in start until end) {
                val char = source[i]
                if (char != ' ' && char != '\t' && char != '\r' && char != '\n') return false
            }
            return true
        }
    }
}

/**
 * One table in the text of an editor.
 *
 * @property start Where the table's source starts in the text.
 * @property end Where it ends.
 * @property table The table, taken apart.
 */
@Immutable
data class TableRange(val start: Int, val end: Int, val table: MarkdownTable)
