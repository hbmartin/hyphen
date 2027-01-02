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
     * - [readingSource]: the editor's own text with stretches of source in it: text that
     *   was in a raw block until this edit, where a backslash is an escape as in a file.
     * - [None]: text that is read as it is.
     */
    class Escapes private constructor(
        /** True when a backslash before a punctuation character is an escape everywhere. */
        val read: Boolean,
        /** Places of characters that are never markers, in rising order. */
        val shielded: IntArray,
        /** Stretches in which a backslash is an escape, as start and end pairs in rising order. */
        val source: IntArray = NO_PLACES,
        /** True when the text that is read starts a note, so that front matter may open it. */
        val opensNote: Boolean = false,
    ) {
        /** The same for text that starts a note. */
        fun atNoteStart(): Escapes = if (opensNote) this else Escapes(read, shielded, source, opensNote = true)

        /** True when a backslash at [place] is an escape. */
        fun readsAt(place: Int): Boolean {
            if (read) return true
            var i = 0
            while (i < source.size) {
                if (place < source[i]) return false
                if (place < source[i + 1]) return true
                i += 2
            }
            return false
        }

        /** True when the character at [place] came from an escape and is no marker. */
        fun isShielded(place: Int): Boolean {
            var low = 0
            var high = shielded.size - 1
            while (low <= high) {
                val mid = (low + high) ushr 1
                val value = shielded[mid]
                if (value == place) return true
                if (value < place) low = mid + 1 else high = mid - 1
            }
            return false
        }

        /** True when a backslash can be an escape somewhere. */
        val readsSomewhere: Boolean get() = read || source.isNotEmpty()

        /** The same for the part of the text from [start] to [end], counted from [start]. */
        fun within(start: Int, end: Int): Escapes {
            val opens = opensNote && start == 0
            if (shielded.isEmpty() && source.isEmpty()) {
                return if (opens == opensNote) this else Escapes(read, shielded, source, opens)
            }
            var count = 0
            for (place in shielded) if (place in start until end) count++
            val local = if (count == 0) NO_PLACES else IntArray(count)
            var next = 0
            if (count > 0) for (place in shielded) if (place in start until end) local[next++] = place - start

            val stretches = ArrayList<Int>()
            var i = 0
            while (i < source.size) {
                val from = maxOf(source[i], start)
                val to = minOf(source[i + 1], end)
                if (from < to) {
                    stretches.add(from - start)
                    stretches.add(to - start)
                }
                i += 2
            }
            if (count == 0 && stretches.isEmpty() && !opens) return if (read) FromFile else None
            return Escapes(read, local, if (stretches.isEmpty()) NO_PLACES else stretches.toIntArray(), opens)
        }

        /** The same, with a backslash also read as an escape in [stretches] (start and end pairs). */
        fun readingSource(stretches: IntArray): Escapes =
            if (stretches.isEmpty() || read) this else Escapes(read, shielded, stretches, opensNote)

        companion object {
            private val NO_PLACES = IntArray(0)
            val None = Escapes(read = false, shielded = NO_PLACES)
            val FromFile = Escapes(read = true, shielded = NO_PLACES)

            fun shielding(places: IntArray): Escapes = if (places.isEmpty()) None else Escapes(false, places)
        }
    }

    /** True for the characters a backslash can escape: ASCII punctuation. */
    fun isEscapable(c: Char): Boolean =
        c in '!'..'/' || c in ':'..'@' || c in '['..'`' || c in '{'..'~'

    /** Where [text] can be cut between two top-level blocks, found without reading the text inside them. */
    fun cutPlaces(text: String, opensNote: Boolean = true): List<Int> = JetBrainsMarkdownEngine.cutPlaces(text, opensNote)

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

    /**
     * True when [text] has a `%%` in it that starts a comment as soon as another `%%`
     * follows it. A section of a longer note that has one cannot stand alone once a
     * section after it has a `%%` too.
     */
    internal fun hasOpenComment(text: String, escapes: Escapes = Escapes.FromFile): Boolean =
        JetBrainsMarkdownEngine.hasOpenComment(text, escapes)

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
    // A rule is one line. Front matter starts with such a line and is none.
    val line = rawMarkdown.trim()
    if (line.length < 3 || line.indexOf('\n') != -1) return false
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
