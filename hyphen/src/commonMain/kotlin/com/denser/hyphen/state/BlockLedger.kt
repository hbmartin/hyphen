package com.denser.hyphen.state

import com.denser.hyphen.markdown.MarkdownProcessor
import com.denser.hyphen.model.MarkupStyleRange

/**
 * How a file was written, apart from its text: whether it starts with a byte order mark,
 * and which line ending it uses most.
 */
internal data class FileFormat(
    val byteOrderMark: Boolean,
    val lineEnding: String,
) {
    companion object {
        val Plain = FileFormat(byteOrderMark = false, lineEnding = "\n")

        const val BYTE_ORDER_MARK = '\uFEFF'

        fun of(source: String): FileFormat {
            var crlf = 0
            var lf = 0
            var cr = 0
            var i = 0
            while (i < source.length) {
                when (source[i]) {
                    '\n' -> lf++
                    '\r' -> if (i + 1 < source.length && source[i + 1] == '\n') {
                        crlf++
                        i++
                    } else {
                        cr++
                    }
                }
                i++
            }
            val ending = when {
                crlf > lf && crlf >= cr -> "\r\n"
                cr > lf && cr > crlf -> "\r"
                else -> "\n"
            }
            return FileFormat(source.startsWith(BYTE_ORDER_MARK), ending)
        }
    }
}

/** One stretch of the editor's text, as the ledger sees it. */
internal sealed class LedgerBlock {
    /** How many characters of the editor's text the block covers. */
    abstract val length: Int
}

/**
 * A top-level block of the file that has not been touched.
 *
 * @property source The block exactly as the file wrote it, line endings included.
 * @property clean The text the editor showed for it when the file was read.
 * @property spans The styles inside it when the file was read, counted from the block's
 * start, in the order saving relies on.
 */
internal class KeptBlock(
    val source: String,
    val clean: String,
    val spans: List<MarkupStyleRange>,
) : LedgerBlock() {
    override val length: Int get() = clean.length
}

/** Text that an edit has touched. It is saved from the editor's text and styles. */
internal class EditedBlock(override val length: Int) : LedgerBlock()

/**
 * Remembers which parts of the editor's text are still exactly what the file held, so that
 * saving writes those parts back from the file's own characters.
 *
 * Reading a file turns it into text and styles, and saving turns those back into Markdown.
 * The way back is not exact for everything a file can hold: an edit in one paragraph would
 * then rewrite details all over the file. The ledger keeps every top-level block of the
 * file (a paragraph, a whole list, a whole quote, a table, a fenced block) next to the text
 * it became. Saving writes a block from the file's characters for as long as its text and
 * its styles are what was read, and from the editor's text and styles once they are not.
 *
 * A ledger is never changed: [synced] and [load] return a new one. That lets undo keep the
 * ledger that belongs to each step, so that undoing an edit also brings back the file's own
 * characters for the block it touched.
 *
 * @property blocks The blocks in order. Their lengths add up to the length of [text].
 * @property text The editor text the blocks describe.
 */
internal class BlockLedger private constructor(
    val blocks: List<LedgerBlock>,
    val text: String,
    val format: FileFormat,
) {

    /**
     * The ledger for [current], the editor's text now. Every block that the change since
     * [text] reaches is marked as edited. Returns this ledger when nothing changed.
     */
    fun synced(current: CharSequence): BlockLedger {
        val old = text
        val shortest = minOf(old.length, current.length)
        var prefix = 0
        while (prefix < shortest && old[prefix] == current[prefix]) prefix++
        if (prefix == old.length && prefix == current.length) return this

        var suffix = 0
        while (suffix < shortest - prefix &&
            old[old.length - 1 - suffix] == current[current.length - 1 - suffix]
        ) {
            suffix++
        }
        // The change replaced old[prefix, oldEnd) with current[prefix, ...).
        var oldEnd = old.length - suffix
        val delta = current.length - old.length

        if (prefix + suffix == current.length && prefix < oldEnd) {
            // Text was only removed. Where the same text could have been removed a little
            // earlier, and that would be whole blocks, it was whole blocks: removing a
            // paragraph then leaves the one after it untouched.
            val aligned = wholeBlocksStart(old, prefix, oldEnd)
            if (aligned != -1) {
                oldEnd -= prefix - aligned
                prefix = aligned
            }
        }

        val result = ArrayList<LedgerBlock>(blocks.size + 1)
        var position = 0
        var editedLength = -1
        var placed = false
        for (index in blocks.indices) {
            val block = blocks[index]
            val start = position
            val end = position + block.length
            position = end
            val touched = if (prefix == oldEnd) {
                // Text was only added. Added at the seam of two blocks, it belongs to the
                // block that follows. Added at the very end, it belongs to the last block,
                // unless that one ends with an empty line: then it is a block of its own,
                // as it would be with another block after it.
                (start <= prefix && prefix < end) ||
                    (prefix == old.length && index == blocks.lastIndex && !old.endsWith("\n\n"))
            } else {
                start < oldEnd && end > prefix
            }
            if (touched) {
                editedLength = (if (editedLength == -1) 0 else editedLength) + block.length
                continue
            }
            if (editedLength != -1 && !placed) {
                addEdited(result, editedLength + delta)
                placed = true
            }
            result.add(block)
        }
        if (!placed) {
            // The touched blocks ran to the end, or there were no blocks at all.
            addEdited(result, (if (editedLength == -1) 0 else editedLength) + delta)
        }
        return BlockLedger(result, current.toString(), format)
    }

    /**
     * Where the removal of old[from, to) starts when moved back to the nearest seam between
     * blocks, if the same text is removed there and it ends at a seam too; otherwise -1.
     */
    private fun wholeBlocksStart(old: String, from: Int, to: Int): Int {
        var seam = 0
        var position = 0
        var startsAtSeam = false
        for (block in blocks) {
            if (position > from) break
            seam = position
            position += block.length
        }
        if (position <= from) seam = position
        val shift = from - seam
        if (shift == 0) return -1
        // Moving the removal back by [shift] removes the same text when the characters that
        // leave the range at its end are the ones that enter it at its start.
        for (i in 0 until shift) {
            if (old[seam + i] != old[to - shift + i]) return -1
        }
        val end = to - shift
        position = 0
        for (block in blocks) {
            if (position == end) startsAtSeam = true
            position += block.length
        }
        return if (startsAtSeam || end == position) seam else -1
    }

    /**
     * The Markdown for [text] with [spans], which must be the text this ledger is synced to.
     *
     * A block that is untouched is written from the file's characters. Every other block
     * is written by [writeRun], called with the block's start and end in [text], and given
     * the file's line ending. Blocks that a style runs across are written as one, and a
     * stretch of edited blocks is written in the parts its [Seams] divide it into.
     *
     * @param rewriteAll Write every block with [writeRun], as if all had been edited.
     * @param onPiece Told about each piece as it is written: the part of [text] it covers
     * and the part of the result it became.
     */
    fun write(
        text: CharSequence,
        spans: List<MarkupStyleRange>,
        rewriteAll: Boolean = false,
        onPiece: ((start: Int, end: Int, writtenStart: Int, writtenEnd: Int) -> Unit)? = null,
        writeRun: (start: Int, end: Int) -> String,
    ): String {
        val out = StringBuilder(text.length + 16)
        if (format.byteOrderMark) out.append(FileFormat.BYTE_ORDER_MARK)

        val sorted = inSavingOrder(spans)

        // A stretch of edited text is written paragraph by paragraph: each part between
        // two seams on its own. How one paragraph has to be written then never changes
        // how the next one is.
        fun flush(start: Int, end: Int) {
            if (start >= end) return
            var pieceStart = start
            for (seam in Seams.between(text, sorted, start, end)) {
                flushPiece(out, pieceStart, seam, writeRun, onPiece)
                pieceStart = seam
            }
            flushPiece(out, pieceStart, end, writeRun, onPiece)
        }

        if (text.length != this.text.length || blocks.isEmpty()) {
            flush(0, text.length)
            return out.toString()
        }

        var next = 0
        var reach = 0
        var runStart = -1
        var position = 0
        for (block in blocks) {
            val start = position
            val end = position + block.length
            position = end

            // Styles that begin before this block: one that reaches into it crosses its edge.
            while (next < sorted.size && sorted[next].start < start) {
                if (sorted[next].end > reach) reach = sorted[next].end
                next++
            }
            val crossed = reach > start
            val kept = !rewriteAll && !crossed && block is KeptBlock &&
                isAsRead(block, text, sorted, next, start, end)
            if (runStart != -1 && !crossed) {
                flush(runStart, start)
                runStart = -1
            }
            if (kept) {
                val from = out.length
                out.append((block as KeptBlock).source)
                onPiece?.invoke(start, end, from, out.length)
            } else if (runStart == -1) {
                runStart = start
            }
        }
        if (runStart != -1) flush(runStart, position)
        return out.toString()
    }

    private fun flushPiece(
        out: StringBuilder,
        start: Int,
        end: Int,
        writeRun: (start: Int, end: Int) -> String,
        onPiece: ((start: Int, end: Int, writtenStart: Int, writtenEnd: Int) -> Unit)?,
    ) {
        val written = writeRun(start, end)
        val from = out.length
        out.append(withLineEndings(written))
        onPiece?.invoke(start, end, from, out.length)
    }

    /** [written], which has `\n` line endings, with the file's line ending. */
    fun withLineEndings(written: String): String =
        if (format.lineEnding == "\n") written else written.replace("\n", format.lineEnding)

    /** True when the block between [start] and [end] has the text and styles it was read with. */
    private fun isAsRead(
        block: KeptBlock,
        text: CharSequence,
        sorted: List<MarkupStyleRange>,
        from: Int,
        start: Int,
        end: Int,
    ): Boolean {
        val stored = block.spans
        var found = 0
        var index = from
        while (index < sorted.size && sorted[index].start < end) {
            val span = sorted[index]
            if (span.end > end || found >= stored.size) return false
            val expected = stored[found]
            if (span.start - start != expected.start || span.end - start != expected.end ||
                span.style != expected.style || span.origin != expected.origin
            ) {
                return false
            }
            found++
            index++
        }
        if (found != stored.size) return false

        val clean = block.clean
        for (i in clean.indices) if (text[start + i] != clean[i]) return false
        return true
    }

    /** How many blocks are still written from the file's characters, for tests and reports. */
    val keptCount: Int get() = blocks.count { it is KeptBlock }

    /**
     * The ledgers of the text before [offset] and of the text from it on, or `null` when
     * [offset] lies inside a block of the file: that block could then no longer be
     * written from the file's characters.
     */
    fun splitAt(offset: Int): Pair<BlockLedger, BlockLedger>? {
        if (offset < 0 || offset > text.length) return null
        val first = ArrayList<LedgerBlock>()
        val second = ArrayList<LedgerBlock>()
        var position = 0
        for (block in blocks) {
            val start = position
            val end = position + block.length
            position = end
            when {
                end <= offset -> first.add(block)
                start >= offset -> second.add(block)
                block is EditedBlock -> {
                    first.add(EditedBlock(offset - start))
                    second.add(EditedBlock(end - offset))
                }
                else -> return null
            }
        }
        return BlockLedger(first, text.substring(0, offset), format) to
            BlockLedger(second, text.substring(offset), format.copy(byteOrderMark = false))
    }

    /** The ledger of this text followed by the text of [next]. */
    fun followedBy(next: BlockLedger): BlockLedger =
        BlockLedger(blocks + next.blocks, text + next.text, format)

    companion object {

        /** A ledger for text that did not come from a file: all of it is saved from the editor. */
        fun edited(text: String, format: FileFormat = FileFormat.Plain): BlockLedger =
            BlockLedger(if (text.isEmpty()) emptyList() else listOf(EditedBlock(text.length)), text, format)

        /**
         * The ledger for a file that has just been read.
         *
         * @param source The file's text as it was given, before anything was normalized.
         * @param normalized [source] without a byte order mark and with `\n` line endings:
         * the text that was parsed.
         * @param blockStarts Where each top-level block starts in [normalized], or `null`
         * when the parser gave none; the text is then divided at its blank lines.
         * @param deletions The ranges of [normalized] that reading removed, in order.
         * @param cleanText The text the editor shows.
         * @param spans The styles the editor holds for [cleanText].
         * @param knownFormat The format of the file that [source] is a part of, when it is
         * one section of a longer note. Left out, the format is read from [source].
         */
        fun load(
            source: String,
            normalized: String,
            blockStarts: List<Int>?,
            deletions: List<IntRange>,
            cleanText: String,
            spans: List<MarkupStyleRange>,
            knownFormat: FileFormat? = null,
        ): BlockLedger {
            val format = knownFormat ?: FileFormat.of(source)
            if (cleanText.isEmpty() || normalized.isEmpty()) return edited(cleanText, format)

            val sourceLines = lineStarts(source, if (format.byteOrderMark) 1 else 0)
            val normalizedLines = lineStarts(normalized, 0)
            if (sourceLines.size != normalizedLines.size) return edited(cleanText, format)

            val mapper = MarkdownProcessor.DeletionMapper(deletions)
            val sorted = inSavingOrder(spans)

            // Candidate seams, as line numbers: a block starts on the line that holds its
            // first character.
            val seamLines = ArrayList<Int>()
            val starts = blockStarts ?: blankLineStarts(normalized)
            for (offset in starts) {
                val line = lineOf(normalizedLines, offset.coerceIn(0, normalized.length))
                if (line > 0 && (seamLines.isEmpty() || seamLines.last() < line)) seamLines.add(line)
            }

            val blocks = ArrayList<LedgerBlock>(seamLines.size + 1)
            var blockLine = 0
            var blockClean = 0
            var next = 0
            fun close(endLine: Int, endClean: Int) {
                val sourceStart = sourceLines[blockLine]
                val sourceEnd = if (endLine < sourceLines.size) sourceLines[endLine] else source.length
                val inside = ArrayList<MarkupStyleRange>()
                while (next < sorted.size && sorted[next].start < endClean) {
                    val span = sorted[next]
                    inside.add(span.copy(start = span.start - blockClean, end = span.end - blockClean))
                    next++
                }
                blocks.add(
                    KeptBlock(source.substring(sourceStart, sourceEnd), cleanText.substring(blockClean, endClean), inside),
                )
                blockLine = endLine
                blockClean = endClean
            }

            var reach = 0
            var scanned = 0
            for (line in seamLines) {
                val clean = mapper.map(normalizedLines[line], cleanText.length)
                // A seam needs text on both sides, and no style may run across it.
                if (clean <= blockClean || clean >= cleanText.length) continue
                while (scanned < sorted.size && sorted[scanned].start < clean) {
                    if (sorted[scanned].end > reach) reach = sorted[scanned].end
                    scanned++
                }
                if (reach > clean) continue
                close(line, clean)
            }
            close(sourceLines.size, cleanText.length)
            return BlockLedger(blocks, cleanText, format)
        }

        private fun addEdited(result: MutableList<LedgerBlock>, length: Int) {
            if (length > 0) result.add(EditedBlock(length))
        }

        /**
         * Spans in the order saving compares them in: by where they start, the longest
         * first. Spans over exactly the same text keep the order of the list, which saving
         * gives a meaning to.
         */
        private fun inSavingOrder(spans: List<MarkupStyleRange>): List<MarkupStyleRange> {
            var ordered = true
            for (i in 1 until spans.size) {
                val a = spans[i - 1]
                val b = spans[i]
                if (a.start > b.start || (a.start == b.start && a.end < b.end)) {
                    ordered = false
                    break
                }
            }
            return if (ordered) spans else spans.sortedWith(compareBy<MarkupStyleRange>({ it.start }, { -it.end }))
        }

        /** Where each line of [text] starts, the first at [from]. Ends with a line per terminator. */
        private fun lineStarts(text: String, from: Int): IntArray {
            var count = 1
            var i = from
            while (i < text.length) {
                val ch = text[i]
                if (ch == '\n') {
                    count++
                } else if (ch == '\r') {
                    count++
                    if (i + 1 < text.length && text[i + 1] == '\n') i++
                }
                i++
            }
            val starts = IntArray(count)
            starts[0] = from
            var line = 1
            i = from
            while (i < text.length) {
                val ch = text[i]
                if (ch == '\n') {
                    starts[line++] = i + 1
                } else if (ch == '\r') {
                    if (i + 1 < text.length && text[i + 1] == '\n') i++
                    starts[line++] = i + 1
                }
                i++
            }
            return starts
        }

        /** The number of the line that holds [offset]. */
        private fun lineOf(lineStarts: IntArray, offset: Int): Int {
            var low = 0
            var high = lineStarts.size - 1
            while (low < high) {
                val mid = (low + high + 1) ushr 1
                if (lineStarts[mid] <= offset) low = mid else high = mid - 1
            }
            return low
        }

        /** The start of every line that follows a blank line and is not blank itself. */
        private fun blankLineStarts(text: String): List<Int> {
            val starts = ArrayList<Int>()
            var lineStart = 0
            var previousBlank = false
            while (lineStart <= text.length) {
                val newline = text.indexOf('\n', lineStart)
                val lineEnd = if (newline == -1) text.length else newline
                var blank = true
                for (i in lineStart until lineEnd) {
                    if (text[i] != ' ' && text[i] != '\t') {
                        blank = false
                        break
                    }
                }
                if (previousBlank && !blank) starts.add(lineStart)
                previousBlank = blank
                if (newline == -1) break
                lineStart = newline + 1
            }
            return starts
        }
    }
}
