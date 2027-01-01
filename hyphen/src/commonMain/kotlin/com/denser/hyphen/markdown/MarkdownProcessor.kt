package com.denser.hyphen.markdown

import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.model.TriggerConfig

internal object MarkdownProcessor {

    data class ProcessResult(
        val cleanText: String,
        val newSpans: List<MarkupStyleRange>,
        val newCursorPosition: Int,
        val explicitlyClosedStyles: Set<MarkupStyle> = emptySet(),
        val rawDeletions: List<IntRange> = emptyList(),
        /** Where each top-level block starts in the text that was read; empty when not known. */
        val blockStarts: List<Int> = emptyList(),
    ) {
        fun mapRawToClean(rawOffset: Int): Int =
            MarkdownProcessor.mapRawToClean(rawOffset, rawDeletions, cleanText.length)
    }

    data class IncrementalResult(
        val replaceStart: Int,
        val replaceEnd: Int,
        val replacementText: String,
        val cleanLength: Int,
        val newSpans: List<MarkupStyleRange>,
        val newCursorPosition: Int,
        val explicitlyClosedStyles: Set<MarkupStyle> = emptySet(),
        val rawDeletions: List<IntRange> = emptyList(),
    )

    /**
     * For tests only: called with the text before every read. A test makes it throw to
     * stand in for input the parser cannot handle, and sets it back to `null` afterwards.
     */
    internal var beforeRead: ((CharSequence) -> Unit)? = null

    /**
     * How backslashes are treated when text is read.
     *
     * A file writes `\*` for a `*` that is only a character. The editor shows such a
     * character without its backslash, so the two kinds of text that are read need
     * different treatment:
     *
     * - [FromFile]: the text of a file. A backslash before a punctuation character is an
     *   escape: it is taken out of the text and the character is marked
     *   [MarkupStyle.Escaped].
     * - [shielding]: the editor's own text. No backslash in it is an escape (one that is
     *   there is a backslash the writer typed), and the characters at the given places
     *   came from escapes, so they must not be read as markers.
     * - [None]: text that is read as it is.
     */
    class Escapes private constructor(
        /** True when a backslash before a punctuation character is an escape. */
        val read: Boolean,
        /** Places of characters that are never markers, in rising order. */
        val shielded: IntArray,
    ) {
        /** The same for the part of the text from [start] to [end], counted from [start]. */
        fun within(start: Int, end: Int): Escapes {
            if (shielded.isEmpty()) return this
            var count = 0
            for (place in shielded) if (place in start until end) count++
            if (count == 0) return if (read) FromFile else None
            val local = IntArray(count)
            var next = 0
            for (place in shielded) if (place in start until end) local[next++] = place - start
            return Escapes(read, local)
        }

        companion object {
            val None = Escapes(read = false, shielded = IntArray(0))
            val FromFile = Escapes(read = true, shielded = IntArray(0))

            fun shielding(places: IntArray): Escapes = if (places.isEmpty()) None else Escapes(false, places)
        }
    }

    /** True for the characters a backslash can escape: ASCII punctuation. */
    fun isEscapable(c: Char): Boolean =
        c in '!'..'/' || c in ':'..'@' || c in '['..'`' || c in '{'..'~'

    fun process(
        rawText: String,
        cursorPosition: Int = 0,
        triggerConfigs: List<TriggerConfig> = emptyList(),
        parseRange: IntRange? = null,
        escapes: Escapes = Escapes.None,
    ): ProcessResult? {
        beforeRead?.invoke(rawText)
        return JetBrainsMarkdownEngine.process(rawText, cursorPosition, triggerConfigs, parseRange, escapes)
    }

    fun processIncremental(
        rawText: CharSequence,
        cursorPosition: Int = 0,
        triggerConfigs: List<TriggerConfig> = emptyList(),
        parseRange: IntRange? = null,
        escapes: Escapes = Escapes.None,
    ): IncrementalResult? {
        beforeRead?.invoke(rawText)
        return JetBrainsMarkdownEngine.processIncremental(rawText, cursorPosition, triggerConfigs, parseRange, escapes)
    }

    internal class DeletionMapper(deletions: List<IntRange>) {
        private val size = deletions.size
        private val starts = IntArray(size)
        private val endsExcl = IntArray(size)
        private val prefixRemoved = IntArray(size)

        init {
            var removed = 0
            for (i in 0 until size) {
                val del = deletions[i]
                starts[i] = del.first
                endsExcl[i] = del.last + 1
                prefixRemoved[i] = removed
                removed += endsExcl[i] - starts[i]
            }
        }

        fun map(rawOffset: Int, cleanLength: Int): Int {
            if (size == 0) return rawOffset.coerceIn(0, cleanLength)
            var lo = 0
            var hi = size - 1
            var lastIdx = -1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                if (starts[mid] < rawOffset) {
                    lastIdx = mid
                    lo = mid + 1
                } else {
                    hi = mid - 1
                }
            }
            if (lastIdx == -1) return rawOffset.coerceIn(0, cleanLength)
            val start = starts[lastIdx]
            val endExcl = endsExcl[lastIdx]
            val removedBefore = prefixRemoved[lastIdx]
            return if (rawOffset < endExcl) {
                (start - removedBefore).coerceIn(0, cleanLength)
            } else {
                (rawOffset - (removedBefore + (endExcl - start))).coerceIn(0, cleanLength)
            }
        }
    }

    internal fun mapRawToClean(
        rawOffset: Int,
        deletions: List<IntRange>,
        cleanLength: Int,
    ): Int = DeletionMapper(deletions).map(rawOffset, cleanLength)
}

internal fun isHorizontalRule(rawMarkdown: String): Boolean {
    val line = rawMarkdown.trimStart().lineSequence().firstOrNull()?.trim().orEmpty()
    if (line.length < 3) return false
    val marker = line.firstOrNull { it == '-' || it == '*' || it == '_' } ?: return false
    var count = 0
    for (ch in line) {
        when (ch) {
            marker -> count++
            ' ', '\t' -> {}
            else -> return false
        }
    }
    return count >= 3
}
