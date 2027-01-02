package com.denser.hyphen.markdown

import com.denser.hyphen.model.FootnoteRange
import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.model.NoteReferences
import com.denser.hyphen.model.ReferenceLinkRange

/**
 * Finds reference links and footnotes in the text of an editor.
 *
 * The editor keeps `[text][label]`, `[^1]` and every definition as they are written: each is
 * a raw piece, so nothing about them can change in a save. Whether a reference has a
 * definition is read off those pieces here, each time it is asked for. A reference whose
 * definition is deleted is at once a plain piece of source again, and nothing has to be
 * kept in step.
 *
 * The rules:
 * - A link definition is a raw piece that starts with `[label]:`. The first one for a label
 *   counts.
 * - A footnote definition is `[^label]:` at the start of a line. A footnote reference is any
 *   other `[^label]` whose label has a definition.
 * - A reference link is a raw piece of the form `[text][label]`, `[text][]` or `[label]`
 *   whose label has a link definition.
 * - Labels are compared as [NoteReferences.normalizedLabel] gives them.
 */
internal object References {

    class Found(
        val links: List<ReferenceLinkRange>,
        val footnotes: List<FootnoteRange>,
        /** What this text adds to a note: its own definitions and footnote uses, in order. */
        val own: Own,
    ) {
        companion object {
            val NONE = Found(emptyList(), emptyList(), Own.NONE)
        }
    }

    /** The definitions and footnote uses one text holds, for putting a note's together. */
    class Own(
        val linkDefinitions: Map<String, String>,
        val footnoteLabels: Set<String>,
        /**
         * Normalized labels of everything written as a footnote reference, in the order it
         * stands, repeats included, whether or not its definition is in this text.
         */
        val footnoteUses: List<String>,
    ) {
        companion object {
            val NONE = Own(emptyMap(), emptySet(), emptyList())
        }
    }

    /** False when [text] cannot hold a reference or a definition. Costs one pass over the text. */
    fun mayHoldOne(text: CharSequence): Boolean = text.indexOf('[') != -1

    /**
     * The reference links and footnotes of [text]. [outer] has the definitions of the rest
     * of the note, when [text] is a part of one: they count before those found here.
     */
    fun find(text: CharSequence, spans: List<MarkupStyleRange>, outer: NoteReferences = NoteReferences.None): Found {
        if (spans.isEmpty() || !mayHoldOne(text)) return Found.NONE
        var pieces: ArrayList<MarkupStyleRange>? = null
        for (span in spans) {
            if (span.style !is MarkupStyle.Passthrough || span.start < 0 || span.end > text.length) continue
            // An indented definition is kept with the spaces before it.
            var start = span.start
            while (start < span.end && text[start] == ' ' && start - span.start < MAX_INDENT) start++
            if (span.end - start >= 3 && text[start] == '[') {
                (pieces ?: ArrayList<MarkupStyleRange>().also { pieces = it })
                    .add(if (start == span.start) span else span.copy(start = start))
            }
        }
        val raw = pieces ?: return Found.NONE
        raw.sortBy { it.start }

        // First what is defined, then what refers to it: a definition may stand below its use.
        var linkDefinitions: LinkedHashMap<String, String>? = null
        var footnoteLabels: LinkedHashSet<String>? = null
        val kinds = IntArray(raw.size)
        for (i in raw.indices) {
            val piece = raw[i]
            val labelEnd = closingBracket(text, piece.start, piece.end)
            if (labelEnd == -1) continue
            val isNote = text[piece.start + 1] == '^' && labelEnd > piece.start + 2
            val atLineStart = startsItsLine(text, piece.start)
            when {
                // `[label]: address`, one raw piece.
                labelEnd + 1 < piece.end && text[labelEnd + 1] == ':' && atLineStart -> if (isNote) {
                    kinds[i] = NOTE_DEFINITION
                    (footnoteLabels ?: LinkedHashSet<String>().also { footnoteLabels = it })
                        .add(NoteReferences.normalizedLabel(text.subSequence(piece.start + 2, labelEnd)))
                } else {
                    kinds[i] = LINK_DEFINITION
                    val label = NoteReferences.normalizedLabel(text.subSequence(piece.start + 1, labelEnd))
                    val map = linkDefinitions ?: LinkedHashMap<String, String>().also { linkDefinitions = it }
                    if (label.isNotEmpty() && label !in map) map[label] = destination(text, labelEnd + 2, piece.end)
                }
                // `[^label]` with a colon after it: a footnote with more than one word.
                isNote && labelEnd + 1 == piece.end && atLineStart &&
                    piece.end < text.length && text[piece.end] == ':' -> {
                    kinds[i] = NOTE_DEFINITION
                    (footnoteLabels ?: LinkedHashSet<String>().also { footnoteLabels = it })
                        .add(NoteReferences.normalizedLabel(text.subSequence(piece.start + 2, labelEnd)))
                }
                isNote && labelEnd + 1 == piece.end -> kinds[i] = NOTE_REFERENCE
                else -> kinds[i] = LINK
            }
        }

        val ownDefinitions: Map<String, String> = linkDefinitions ?: emptyMap()
        val ownNotes: Set<String> = footnoteLabels ?: emptySet()
        var links: ArrayList<ReferenceLinkRange>? = null
        var footnotes: ArrayList<FootnoteRange>? = null
        var uses: ArrayList<String>? = null
        var numbers: HashMap<String, Int>? = null
        var definitionsToNumber: ArrayList<Int>? = null
        for (i in raw.indices) {
            val piece = raw[i]
            when (kinds[i]) {
                LINK -> {
                    if (ownDefinitions.isEmpty() && outer.linkDefinitions.isEmpty()) continue
                    val link = referenceLink(text, piece.start, piece.end) ?: continue
                    val label = NoteReferences.normalizedLabel(link.label)
                    val url = outer.linkDefinitions[label] ?: ownDefinitions[label] ?: continue
                    (links ?: ArrayList<ReferenceLinkRange>().also { links = it }).add(link.copy(url = url))
                }
                NOTE_REFERENCE -> {
                    val written = text.substring(piece.start + 2, piece.end - 1)
                    val label = NoteReferences.normalizedLabel(written)
                    // Kept even when nothing here defines it: the rest of the note may.
                    (uses ?: ArrayList<String>().also { uses = it }).add(label)
                    if (label !in ownNotes && label !in outer.footnoteLabels) continue
                    val counted = numbers ?: HashMap<String, Int>().also { numbers = it }
                    val number = outer.footnoteNumbers[label] ?: counted.getOrPut(label) { counted.size + 1 }
                    (footnotes ?: ArrayList<FootnoteRange>().also { footnotes = it })
                        .add(FootnoteRange(written, number, piece.start, piece.end, isDefinition = false))
                }
                NOTE_DEFINITION -> {
                    val labelEnd = closingBracket(text, piece.start, piece.end)
                    val list = footnotes ?: ArrayList<FootnoteRange>().also { footnotes = it }
                    (definitionsToNumber ?: ArrayList<Int>().also { definitionsToNumber = it }).add(list.size)
                    list.add(
                        FootnoteRange(text.substring(piece.start + 2, labelEnd), 0, piece.start, labelEnd + 1, isDefinition = true)
                    )
                }
            }
        }
        // A definition has the number of its footnote, which is known once every use is seen.
        val list = footnotes
        val pending = definitionsToNumber
        if (list != null && pending != null) {
            for (at in pending) {
                val label = NoteReferences.normalizedLabel(list[at].label)
                val number = outer.footnoteNumbers[label] ?: numbers?.get(label) ?: 0
                if (number != 0) list[at] = list[at].copy(number = number)
            }
        }
        return Found(
            links ?: emptyList(),
            list ?: emptyList(),
            Own(ownDefinitions, ownNotes, uses ?: emptyList()),
        )
    }

    /**
     * Puts the definitions and footnotes of the parts of a note together, in their order:
     * the first definition of a label counts, and footnotes are numbered by first use.
     */
    fun ofNote(parts: List<Own>): NoteReferences {
        val definitions = LinkedHashMap<String, String>()
        val labels = LinkedHashSet<String>()
        for (part in parts) {
            for ((label, url) in part.linkDefinitions) if (label !in definitions) definitions[label] = url
            labels.addAll(part.footnoteLabels)
        }
        val numbers = LinkedHashMap<String, Int>()
        for (part in parts) {
            for (label in part.footnoteUses) if (label in labels && label !in numbers) numbers[label] = numbers.size + 1
        }
        return if (definitions.isEmpty() && labels.isEmpty()) NoteReferences.None else NoteReferences(definitions, labels, numbers)
    }

    /**
     * Where the `]` is that closes the `[` at [start], or -1 when none does before [end].
     * A bracket after a backslash is no bracket, and a bracket inside closes its own.
     */
    private fun closingBracket(text: CharSequence, start: Int, end: Int): Int {
        var depth = 0
        var i = start
        while (i < end) {
            when (text[i]) {
                '\\' -> i++
                '[' -> depth++
                ']' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
            i++
        }
        return -1
    }

    /** True when only up to three spaces stand between the start of the line and [at]. */
    private fun startsItsLine(text: CharSequence, at: Int): Boolean {
        var i = at
        while (i > 0 && text[i - 1] == ' ' && at - i < MAX_INDENT) i--
        return i == 0 || text[i - 1] == '\n'
    }

    /**
     * The address of a link definition, which starts at or after [from]: in `<` and `>`, or
     * up to the first space. A backslash before punctuation is left out, as in any address.
     */
    private fun destination(text: CharSequence, from: Int, end: Int): String {
        var i = from
        while (i < end && (text[i] == ' ' || text[i] == '\t' || text[i] == '\n')) i++
        val out = StringBuilder()
        val inAngles = i < end && text[i] == '<'
        if (inAngles) i++
        while (i < end) {
            val char = text[i]
            if (inAngles && char == '>') break
            if (!inAngles && (char == ' ' || char == '\t' || char == '\n')) break
            if (char == '\\' && i + 1 < end && MarkdownProcessor.isEscapable(text[i + 1])) {
                out.append(text[i + 1])
                i += 2
            } else {
                out.append(char)
                i++
            }
        }
        return out.toString()
    }

    /**
     * The piece from [start] to [end] as a reference link with no address yet, or null when
     * it is not of the form `[text][label]`, `[text][]` or `[label]`.
     */
    private fun referenceLink(text: CharSequence, start: Int, end: Int): ReferenceLinkRange? {
        val textEnd = closingBracket(text, start, end)
        if (textEnd == -1 || textEnd == start + 1) return null
        if (textEnd + 1 == end) {
            return ReferenceLinkRange(start, end, start + 1, textEnd, text.substring(start + 1, textEnd), "")
        }
        if (text[textEnd + 1] != '[') return null
        val labelEnd = closingBracket(text, textEnd + 1, end)
        if (labelEnd == -1 || labelEnd + 1 != end) return null
        val label = if (labelEnd == textEnd + 2) text.substring(start + 1, textEnd) else text.substring(textEnd + 2, labelEnd)
        return ReferenceLinkRange(start, end, start + 1, textEnd, label, "")
    }

    private const val MAX_INDENT = 3
    private const val LINK = 1
    private const val LINK_DEFINITION = 2
    private const val NOTE_REFERENCE = 3
    private const val NOTE_DEFINITION = 4
}
