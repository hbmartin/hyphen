package com.denser.hyphen.document

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import com.denser.hyphen.markdown.References
import com.denser.hyphen.model.NoteReferences
import com.denser.hyphen.markdown.MarkdownProcessor
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.model.TriggerConfig
import com.denser.hyphen.state.BlockLedger
import com.denser.hyphen.state.FileFormat
import com.denser.hyphen.state.HyphenSnapshot
import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.state.SaveCheck
import com.denser.hyphen.state.Seams
import com.denser.hyphen.state.SpanManager
import com.denser.hyphen.state.StateParts
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** A place in a [HyphenDocument]: a section and an offset in that section's text. */
data class SectionCaret(val section: Int, val offset: Int)

/** Text found by [HyphenDocument.find]: the section, and where in that section's text. */
data class DocumentMatch(val section: Int, val start: Int, val end: Int)

/**
 * A long note held as a row of sections, each with a [HyphenTextState] of its own.
 *
 * A text field lays out all of its text after every key, so one field for a long note is
 * slow however little changes. Cut into sections of a few thousand characters, with one
 * field for each, a key costs what its section costs. This class is the part of that
 * which needs no screen: it cuts the file, gives out the state of each section, keeps the
 * sections valid while they are edited, puts the file back together, and keeps one order
 * of undo steps for the whole note.
 *
 * **What a section is.** The file is cut only between top-level blocks that an empty line
 * separates, never inside a code fence, a table, a list or a quote. Each section then
 * reads the same alone as it does in the file, and the sections written out one after the
 * other are the file. A section's state is made when it is first asked for, so opening a
 * long note reads only what is shown.
 *
 * **Keeping sections valid.** An edit can take the ground from under a cut: the empty line
 * before it is deleted, a list grows across it, a code fence is opened above it. Make every
 * edit through [apply], or call [settle] after an edit made through a section's text
 * field. Sections whose cut no longer holds are joined, and a section that has grown
 * past twice the size is cut again. The states of joined and cut sections are new objects:
 * read [sectionCount] and [section] again afterwards; [structureVersion] tells that they
 * changed.
 *
 * **Undo.** The sections keep no history of their own. Every undo step of every section
 * is recorded here, with the joins and cuts that came with it, and [undo] takes back the
 * latest one wherever it was made. Calling `undo()` on a section's state does the same.
 *
 * A selection does not reach across sections.
 *
 * @param markdown The text of the file.
 * @param sectionSize About how many characters of the file go into a section.
 * @param triggerConfigs Passed to every section's state.
 * @param undoDebounceMillis Edits that a state reports as part of continued typing in the
 * same section within this time share an undo step.
 */
class HyphenDocument(
    markdown: String,
    sectionSize: Int = DEFAULT_SECTION_SIZE,
    private val triggerConfigs: List<TriggerConfig> = emptyList(),
    private val undoDebounceMillis: Long = 500,
) {
    private val sectionSize = sectionSize.coerceAtLeast(1)
    private val format: FileFormat = FileFormat.of(markdown)
    private val sectionFormat = format.copy(byteOrderMark = false)
    private val sections = ArrayList<Section>()

    /** Goes up whenever sections are joined or cut, or an undo brings others back. */
    var structureVersion by mutableIntStateOf(0)
        private set

    private class Section(var source: String?) {
        var state: HyphenTextState? = null
    }

    init {
        val body = if (format.byteOrderMark) markdown.substring(1) else markdown
        SectionSplitter.split(body, this.sectionSize).forEach { sections.add(Section(it)) }
    }

    // ---- sections -----------------------------------------------------------------------

    /** How many sections the note has now. */
    val sectionCount: Int get() = sections.size

    /** True when the state of section [index] has been made. */
    fun isLoaded(index: Int): Boolean = sections[index].state != null

    /** The state of section [index]. The first call for a section reads its text. */
    fun section(index: Int): HyphenTextState = stateOf(sections[index])

    /**
     * The state of section [index], with its text read off the calling thread the first
     * time. Use it for the sections that are about to scroll into view.
     */
    suspend fun loadSection(index: Int): HyphenTextState {
        val section = sections[index]
        section.state?.let { return it }
        val source = section.source ?: ""
        val state = HyphenTextState("", triggerConfigs, sectionFormat, null, startsNote = isFirst(section))
        state.setMarkdownAsync(source)
        // Someone may have read the section, or joined it to another, in the meantime.
        section.state?.let { return it }
        if (sections.none { it === section }) return section(index.coerceAtMost(sections.lastIndex))
        adopt(section, state)
        state.setStartsNote(isFirst(section))
        return state
    }

    private fun stateOf(section: Section): HyphenTextState =
        section.state ?: HyphenTextState(section.source ?: "", triggerConfigs, sectionFormat, null, startsNote = isFirst(section))
            .also { adopt(section, it) }

    /** What [shareReferences] last gave every section. */
    var noteReferences: NoteReferences = NoteReferences.None
        private set

    /**
     * Collects the link definitions and footnotes of the whole note and gives them to every
     * section, so that a reference finds a definition that stands in another section and
     * footnotes are numbered through the note. A section that is not read yet is read only
     * when its text has a `[` in it.
     *
     * Call it after loading and after an edit that may have changed a definition or a
     * footnote. Sections made later by a join or a cut are given the same until it is
     * called again. It changes how references are drawn and nothing else: the text, the
     * styles and the saved file do not depend on it.
     */
    fun shareReferences(): NoteReferences {
        val parts = ArrayList<References.Own>(sections.size)
        for (section in sections) {
            val unread = section.source
            if (section.state == null && unread != null && !References.mayHoldOne(unread)) continue
            parts += stateOf(section).ownReferences()
        }
        val shared = References.ofNote(parts)
        noteReferences = shared
        for (section in sections) section.state?.noteReferences = shared
        return shared
    }

    /**
     * Where the footnote at [offset] of section [index] leads, in any section: from a
     * reference to the start of its definition, and from a definition to the first
     * reference to it. Null when there is no footnote there or it has no other end.
     */
    fun footnoteCounterpart(index: Int, offset: Int): SectionCaret? {
        val from = section(index).footnotes.firstOrNull { offset >= it.start && offset <= it.end } ?: return null
        val label = NoteReferences.normalizedLabel(from.label)
        for (i in sections.indices) {
            val unread = sections[i].source
            if (sections[i].state == null && unread != null && !References.mayHoldOne(unread)) continue
            val other = stateOf(sections[i]).footnotes.firstOrNull {
                it.isDefinition != from.isDefinition && NoteReferences.normalizedLabel(it.label) == label
            } ?: continue
            return SectionCaret(i, other.start)
        }
        return null
    }

    /** Front matter is read only in the first section: only there does the note start. */
    private fun isFirst(section: Section): Boolean = sections.firstOrNull() === section

    private fun adopt(section: Section, state: HyphenTextState) {
        state.noteReferences = noteReferences
        state.historyEnabled = false
        state.onCheckpoint = { snapshot, force -> checkpoint(section, snapshot, force) }
        state.onUndo = { undo() }
        state.onRedo = { redo() }
        section.state = state
        section.source = null
    }

    // ---- the whole note -----------------------------------------------------------------

    /**
     * The note as Markdown. A section that was never opened, or opened and not edited, is
     * the part of the file it came from, character for character.
     */
    fun toMarkdown(): String = buildString {
        if (format.byteOrderMark) append(FileFormat.BYTE_ORDER_MARK)
        for (section in sections) append(section.state?.toMarkdown() ?: section.source)
    }

    /** The Markdown of section [index] alone. */
    fun sectionMarkdown(index: Int): String = sections[index].let { it.state?.toMarkdown() ?: it.source ?: "" }

    /** The text of the whole note as the editor shows it. Reads every section. */
    fun plainText(): String = buildString { for (section in sections) append(stateOf(section).text) }

    /**
     * Checks that every section that was opened would reopen as it is shown, the way
     * [HyphenTextState.checkSave] does for one state. Returns the first answer that is not
     * [SaveCheck.Matches].
     */
    fun checkSave(): SaveCheck {
        for (section in sections) {
            val check = section.state?.checkSave() ?: continue
            if (check != SaveCheck.Matches) return check
        }
        return SaveCheck.Matches
    }

    /**
     * Every place [query] stands in the text the editor shows, section by section. A match
     * does not reach across two sections. Sections are read as the sequence gets to them.
     */
    fun find(query: String, ignoreCase: Boolean = false): Sequence<DocumentMatch> = sequence {
        if (query.isEmpty()) return@sequence
        var index = 0
        while (index < sections.size) {
            val text = stateOf(sections[index]).text
            var at = text.indexOf(query, 0, ignoreCase)
            while (at != -1) {
                yield(DocumentMatch(index, at, at + query.length))
                at = text.indexOf(query, at + query.length, ignoreCase)
            }
            index++
        }
    }

    /** The section and offset of the place [offset] characters into [plainText]. */
    fun locate(offset: Int): SectionCaret {
        var remaining = offset.coerceAtLeast(0)
        for (index in sections.indices) {
            val length = stateOf(sections[index]).text.length
            // A place between two sections is the start of the second.
            if (remaining < length || index == sections.lastIndex) return SectionCaret(index, remaining.coerceAtMost(length))
            remaining -= length
        }
        return SectionCaret(0, 0)
    }

    /** How many characters of [plainText] come before section [index]. */
    fun startOf(index: Int): Int {
        var start = 0
        for (i in 0 until index) start += stateOf(sections[i]).text.length
        return start
    }

    /** Where the caret goes when it leaves section [index] downwards, or `null` at the end of the note. */
    fun caretBelow(index: Int): SectionCaret? = if (index < sections.lastIndex) SectionCaret(index + 1, 0) else null

    /** Where the caret goes when it leaves section [index] upwards, or `null` at the start of the note. */
    fun caretAbove(index: Int): SectionCaret? =
        if (index > 0) SectionCaret(index - 1, stateOf(sections[index - 1]).text.length) else null

    // ---- editing ------------------------------------------------------------------------

    /**
     * Makes an edit in section [index] and keeps the sections valid.
     *
     * [edit] is given the section's state and changes it: types into it, toggles a style,
     * handles a key. Its second argument is how far the section's text has moved in that
     * state, to be added to every offset the edit uses: nothing as a rule.
     *
     * An edit can take the ground from under a cut. The empty line before the next section
     * is deleted; a list grows across it; three backticks open a code block that runs to
     * the end of the note. What comes after the cut then reads differently, as it would in
     * one long text. So such an edit is taken back, the sections it brought together are
     * joined, and it is made again in the joined section: [edit] runs a second time, on
     * another state, and after a join with the section before with another offset.
     *
     * @param joinPrevious Join the section to the one before it first: what Backspace at
     * the start of a section does.
     * @return Where the caret is afterwards.
     */
    fun apply(index: Int, joinPrevious: Boolean = false, edit: (state: HyphenTextState, shift: Int) -> Unit): SectionCaret {
        val steps = ArrayList<Step>()
        pending = steps
        var at = index.coerceIn(0, sections.lastIndex)
        var shift = 0
        caretMovedTo(at)
        try {
            if (joinPrevious && at > 0) {
                shift = stateOf(sections[at - 1]).text.length
                join(at - 1, at, at, steps)
                at--
            }
            // Every round but the last joins at least two sections into one, so there are
            // never more rounds than there were sections to begin with.
            val mostRounds = sections.size
            var rounds = 0
            while (true) {
                val state = stateOf(sections[at])
                val before = state.snapshot()
                val styles = state.pendingOverrides
                val stepsBefore = steps.size
                edit(state, shift)

                val open = at < sections.lastIndex && state.endsInAnOpenBlock()
                val commentFrom = commentOpenedBefore(at)
                val commentTo = if (open) at else commentClosedAfter(at)
                val brokenBefore = at > 0 && !isSeam(sections[at - 1], sections[at])
                val brokenAfter = !open && at < sections.lastIndex && !isSeam(sections[at], sections[at + 1])
                if (!open && !brokenBefore && !brokenAfter && commentFrom == at && commentTo == at) break
                if (rounds++ > mostRounds) break

                state.restore(before)
                state.pendingOverrides = styles
                while (steps.size > stepsBefore) steps.removeAt(steps.lastIndex)
                val from = minOf(if (brokenBefore) at - 1 else at, commentFrom)
                val to = maxOf(if (open) sections.lastIndex else if (brokenAfter) at + 1 else at, commentTo)
                for (index in from until at) shift += stateOf(sections[index]).text.length
                join(from, to, at, steps)
                at = from
            }
            at = cutIfLong(at, steps)
        } finally {
            pending = null
        }
        commit(steps)
        active = sections[at]
        return SectionCaret(at, stateOf(sections[at]).selection.start)
    }

    private var active: Section? = null

    /**
     * Tells the note that the caret is in section [index] now. The section it left forgets
     * what it had ready for the next character typed there: a style switched on with
     * nothing selected, or one just closed by typing its marker. One text field does the
     * same when its caret moves. [apply] calls this itself.
     */
    fun caretMovedTo(index: Int) {
        val target = sections.getOrNull(index) ?: return
        val previous = active
        if (previous != null && previous !== target) previous.state?.clearPendingOverrides()
        active = target
    }

    /**
     * Keeps the sections valid after section [index] was edited through its own text
     * field, where the edit cannot be made again. A section whose cut no longer holds is
     * joined to its neighbour and the joined text is read again; a section that has grown
     * too long is cut. Returns the section that now holds that text.
     *
     * [apply] is exact where this is not: reading the joined text again gives what a file
     * holding it would open as, which can differ from what typing the same edit into one
     * long text leaves on screen.
     */
    fun settle(index: Int): Int {
        val steps = ArrayList<Step>()
        var at = index.coerceIn(0, sections.lastIndex)
        val mostRounds = sections.size + 1
        var rounds = 0
        while (rounds++ <= mostRounds) {
            val state = sections[at].state ?: break
            val open = at < sections.lastIndex && state.endsInAnOpenBlock()
            val commentFrom = commentOpenedBefore(at)
            val commentTo = if (open) at else commentClosedAfter(at)
            val brokenBefore = at > 0 && !isSeam(sections[at - 1], sections[at])
            val brokenAfter = !open && at < sections.lastIndex && !isSeam(sections[at], sections[at + 1])
            if (!open && !brokenBefore && !brokenAfter && commentFrom == at && commentTo == at) break
            val from = minOf(if (brokenBefore) at - 1 else at, commentFrom)
            val to = maxOf(if (open) sections.lastIndex else if (brokenAfter) at + 1 else at, commentTo)
            join(from, to, at, steps)
            at = from
            stateOf(sections[at]).rereadBlocks()
        }
        at = cutIfLong(at, steps)
        commit(steps)
        return at
    }

    /**
     * The section that a comment reaching into section [at] starts in; [at] itself when
     * there is none.
     *
     * A comment runs from one `%%` to the next, wherever that is. While no `%%` follows
     * it, a `%%` is two characters of text, and a section can end with one. Once section
     * [at] has a `%%`, the nearest one before it with such a `%%` left over starts a
     * comment that ends here, and the sections from there to here are one.
     */
    private fun commentOpenedBefore(at: Int): Int {
        if (at == 0 || !holdsACommentMark(sections[at])) return at
        for (index in at - 1 downTo 0) {
            if (!holdsACommentMark(sections[index])) continue
            return if (hasAnOpenComment(sections[index])) index else at
        }
        return at
    }

    /** The section that a comment left open in section [at] ends in; [at] itself when there is none. */
    private fun commentClosedAfter(at: Int): Int {
        if (at >= sections.lastIndex || !hasAnOpenComment(sections[at])) return at
        for (index in at + 1..sections.lastIndex) if (holdsACommentMark(sections[index])) return index
        return at
    }

    private fun holdsACommentMark(section: Section): Boolean =
        section.state?.holdsACommentMark() ?: ((section.source ?: "").indexOf("%%") != -1)

    private fun hasAnOpenComment(section: Section): Boolean {
        section.state?.let { return it.hasAnOpenComment() }
        val source = section.source ?: return false
        if (source.indexOf("%%") == -1) return false
        return MarkdownProcessor.hasOpenComment(
            source,
            if (isFirst(section)) MarkdownProcessor.Escapes.FromFile.atNoteStart() else MarkdownProcessor.Escapes.FromFile,
        )
    }

    /** True when the cut between [before] and [after] still holds. */
    private fun isSeam(before: Section, after: Section): Boolean {
        val first = shown(before)
        val second = shown(after)
        if (first.isEmpty() || second.isEmpty()) return false
        // Empty lines with no block among them belong to the block that follows.
        if (first.all { it == '\n' || it == ' ' || it == '\t' }) return false
        // A style that closes on one of the empty lines at the end leaves that line not empty.
        before.state?.let { state ->
            var lastLine = first.length
            while (lastLine > 0 && first[lastLine - 1] == '\n') lastLine--
            if (state.spans.any { it.end > lastLine && Seams.closesOnTheNextLine(it, first) }) return false
        }
        return Seams.isSeamInText(Joined(first, second), first.length) { lineStart ->
            // A section that was read knows which of its lines are list items. One that
            // was not is still the file's text, where what looks like a marker is one.
            if (lineStart >= first.length) {
                after.state?.let { Seams.isMarkerBy(it.spans, lineStart - first.length) } ?: true
            } else {
                before.state?.let { Seams.isMarkerBy(it.spans, lineStart) } ?: true
            }
        }
    }

    /** The text of a section as far as the seam rules look at it: its line ends are `\n`. */
    private fun shown(section: Section): CharSequence {
        section.state?.let { return it.text }
        val source = section.source ?: ""
        return if (source.indexOf('\r') == -1) source else source.replace("\r\n", "\n").replace('\r', '\n')
    }

    private class Joined(private val first: CharSequence, private val second: CharSequence) : CharSequence {
        override val length: Int get() = first.length + second.length
        override fun get(index: Int): Char = if (index < first.length) first[index] else second[index - first.length]
        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = toString().subSequence(startIndex, endIndex)
        override fun toString(): String = first.toString() + second.toString()
    }

    /** Joins sections [from] to [to] into one. The caret is the one of section [caretOwner]. */
    private fun join(from: Int, to: Int, caretOwner: Int, steps: MutableList<Step>) {
        if (from >= to) return
        val members = ArrayList(sections.subList(from, to + 1))
        val text = StringBuilder()
        val spans = ArrayList<MarkupStyleRange>()
        var ledger: BlockLedger? = null
        var selection = TextRange(0)
        var pendingStyles = stateOf(members[0]).pendingOverrides
        for ((offsetIndex, member) in members.withIndex()) {
            val state = stateOf(member)
            val parts = state.parts()
            val offset = text.length
            if (from + offsetIndex == caretOwner) {
                selection = TextRange(parts.selection.start + offset, parts.selection.end + offset)
                pendingStyles = state.pendingOverrides
            }
            text.append(parts.text)
            for (span in parts.spans) {
                spans.add(if (offset == 0) span else span.copy(start = span.start + offset, end = span.end + offset))
            }
            ledger = ledger?.followedBy(parts.ledger) ?: parts.ledger
        }
        val merged = Section(null)
        val state = HyphenTextState(
            "", triggerConfigs, sectionFormat,
            StateParts(text.toString(), SpanManager.consolidateSpans(spans), ledger ?: BlockLedger.edited("", sectionFormat), selection),
            startsNote = isFirst(members[0]),
        )
        state.pendingOverrides = pendingStyles
        adopt(merged, state)
        replace(from, members.size, listOf(merged))
        steps.add(Restructured(members, listOf(merged), members.getOrElse(caretOwner - from) { members[0] }, merged))
    }

    /** Cuts section [index] when it has grown past twice the size. Returns the part with the caret. */
    private fun cutIfLong(index: Int, steps: MutableList<Step>): Int {
        val section = sections[index]
        val state = section.state ?: return index
        if (state.text.length < 2L * sectionSize) return index
        val parts = state.parts()
        val sorted = parts.spans.sortedBy { it.start }
        val seams = Seams.between(parts.text, sorted, 0, parts.text.length)
        if (seams.isEmpty()) return index

        val pieces = ArrayList<Section>()
        var pieceStart = 0
        var rest = parts.ledger
        var next = 0
        var caretPiece = 0
        fun close(end: Int, ledger: BlockLedger) {
            val inside = ArrayList<MarkupStyleRange>()
            while (next < sorted.size && sorted[next].start < end) {
                val span = sorted[next++]
                inside.add(span.copy(start = span.start - pieceStart, end = span.end - pieceStart))
            }
            val caret = parts.selection.start
            val holdsCaret = caret >= pieceStart && (caret < end || end == parts.text.length)
            val selection = if (holdsCaret) {
                // The other end is kept on its own side: a selection made backwards stays one.
                TextRange(caret - pieceStart, (parts.selection.end - pieceStart).coerceIn(0, end - pieceStart))
            } else {
                TextRange(0)
            }
            val piece = Section(null)
            val pieceState = HyphenTextState(
                "", triggerConfigs, sectionFormat,
                StateParts(parts.text.substring(pieceStart, end), SpanManager.consolidateSpans(inside), ledger, selection),
                startsNote = pieceStart == 0 && state.startsNote,
            )
            if (holdsCaret) {
                caretPiece = pieces.size
                pieceState.pendingOverrides = state.pendingOverrides
            }
            adopt(piece, pieceState)
            pieces.add(piece)
            pieceStart = end
        }
        for (seam in seams) {
            if (seam - pieceStart < sectionSize) continue
            // Empty lines at the start of the note stay with the first block.
            if ((pieceStart until seam).all { parts.text[it] == '\n' || parts.text[it] == ' ' || parts.text[it] == '\t' }) continue
            // A cut inside a block of the file would cost that block its own characters.
            val halves = rest.splitAt(seam - pieceStart) ?: continue
            close(seam, halves.first)
            rest = halves.second
        }
        if (pieces.isEmpty()) return index
        close(parts.text.length, rest)
        replace(index, 1, pieces)
        steps.add(Restructured(listOf(section), pieces, section, pieces[caretPiece]))
        return index + caretPiece
    }

    private fun replace(at: Int, count: Int, with: List<Section>) {
        repeat(count) { sections.removeAt(at) }
        sections.addAll(at, with)
        structureVersion++
        // Whichever section is first now starts the note, and no other does.
        for ((index, section) in sections.withIndex()) section.state?.setStartsNote(index == 0)
    }

    // ---- undo ---------------------------------------------------------------------------

    private sealed class Step
    private class Edited(val section: Section, val before: HyphenSnapshot) : Step()

    /**
     * Sections [removed] gave way to [added]. The caret was in [removedOwner] before and in
     * [addedOwner] after, so that taking the step back puts it where it was.
     */
    private class Restructured(
        val removed: List<Section>,
        val added: List<Section>,
        val removedOwner: Section,
        val addedOwner: Section,
    ) : Step()

    private val undoSteps = ArrayList<List<Step>>()
    private val redoSteps = ArrayList<List<Step>>()
    private var pending: MutableList<Step>? = null
    private var lastCheckpointSection: Section? = null
    private var lastCheckpointTime: TimeMark? = null

    /** True when there is an edit to take back. */
    val canUndo: Boolean get() = undoSteps.isNotEmpty()

    /** True when an edit that was taken back can be made again. */
    val canRedo: Boolean get() = redoSteps.isNotEmpty()

    /** Called by a section's state before it changes. */
    private fun checkpoint(section: Section, snapshot: HyphenSnapshot, force: Boolean) {
        if (restoring) return
        val typingOn = !force && lastCheckpointSection === section &&
            (lastCheckpointTime?.elapsedNow()?.inWholeMilliseconds ?: Long.MAX_VALUE) < undoDebounceMillis
        lastCheckpointSection = section
        lastCheckpointTime = TimeSource.Monotonic.markNow()
        if (typingOn) return
        val step = Edited(section, snapshot)
        val group = pending
        if (group != null) group.add(step) else commit(listOf(step))
    }

    private fun commit(steps: List<Step>) {
        if (steps.isEmpty()) return
        redoSteps.clear()
        if (steps.none { it is Edited }) {
            // Sections were joined or cut and the edit that caused it was recorded before
            // (typing that goes on shares a step). The change of sections belongs to that
            // step: alone, it would be an undo that shows nothing.
            if (undoSteps.isNotEmpty()) undoSteps[undoSteps.lastIndex] = undoSteps.last() + steps
            return
        }
        undoSteps.add(ArrayList(steps))
        if (undoSteps.size > MAX_UNDO_STEPS) undoSteps.removeAt(0)
    }

    /** Forgets every undo step. */
    fun clearHistory() {
        undoSteps.clear()
        redoSteps.clear()
        lastCheckpointSection = null
    }

    /**
     * What is wrong with the sections as they are, or `null`: for tests. The note as it
     * would be saved must be a text that can be cut where the sections are cut: each cut
     * lies between two of its top-level blocks (a list with empty lines between its items
     * is one block) and after an empty line. And no section but the last may end in a
     * block that is still open.
     */
    internal fun brokenInvariant(): String? {
        val saved = StringBuilder()
        val cuts = ArrayList<Int>()
        for (index in sections.indices) {
            if (index > 0) cuts.add(saved.length)
            val markdown = sectionMarkdown(index)
            saved.append(if (markdown.indexOf('\r') == -1) markdown else markdown.replace("\r\n", "\n").replace('\r', '\n'))
            if (index < sections.lastIndex && sections[index].state?.endsInAnOpenBlock() == true) {
                return "section $index ends in an open block"
            }
        }
        if (cuts.isEmpty()) return null
        val text = saved.toString()
        val allowed = MarkdownProcessor.cutPlaces(text).toHashSet()
        for ((index, cut) in cuts.withIndex()) {
            if (cut !in allowed) return "the cut before section ${index + 1} is not between two blocks of the saved note"
            if (cut < 2 || text[cut - 1] != '\n' || text[cut - 2] != '\n') return "the cut before section ${index + 1} is not after an empty line"
        }
        return null
    }

    private var restoring = false

    /**
     * Takes back the latest edit, in whichever section it was made, with the joins and
     * cuts that came with it. Returns where the caret is afterwards, or `null` when there
     * was nothing to take back.
     */
    fun undo(): SectionCaret? = step(undoSteps, redoSteps)

    /** Makes the edit again that [undo] last took back. */
    fun redo(): SectionCaret? = step(redoSteps, undoSteps)

    private fun step(from: MutableList<List<Step>>, to: MutableList<List<Step>>): SectionCaret? {
        if (from.isEmpty()) return null
        val group = from.removeAt(from.lastIndex)
        val inverse = ArrayList<Step>(group.size)
        var touched: Section? = null
        restoring = true
        try {
            for (step in group.asReversed()) {
                when (step) {
                    is Edited -> {
                        val state = stateOf(step.section)
                        inverse.add(Edited(step.section, state.snapshot()))
                        state.restore(step.before)
                        touched = step.section
                    }
                    is Restructured -> {
                        val at = sections.indexOfFirst { it === step.added.first() }
                        if (at != -1) {
                            replace(at, step.added.size, step.removed)
                            inverse.add(Restructured(step.added, step.removed, step.addedOwner, step.removedOwner))
                            if (touched == null || step.added.any { it === touched }) touched = step.removedOwner
                        }
                    }
                }
            }
        } finally {
            restoring = false
        }
        to.add(inverse)
        lastCheckpointSection = null
        val index = sections.indexOfFirst { it === touched }.coerceAtLeast(0)
        active = sections[index]
        return SectionCaret(index, stateOf(sections[index]).selection.start)
    }

    companion object {
        /** About four thousand characters: a screen or two of text. */
        const val DEFAULT_SECTION_SIZE = 4096

        private const val MAX_UNDO_STEPS = 200
    }
}
