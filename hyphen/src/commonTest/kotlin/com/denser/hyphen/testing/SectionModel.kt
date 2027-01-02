package com.denser.hyphen.testing

import com.denser.hyphen.document.HyphenDocument
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.state.SaveCheck

/**
 * Runs one script on a note held whole and on the same note held in sections, and says
 * where the two part.
 *
 * The whole note is the model: one [com.denser.hyphen.state.HyphenTextState], as every
 * other test drives it. The sectioned note is a [HyphenDocument] with sections small
 * enough that a short note has several. After every edit the two must show the same text
 * with the same styles, put the caret in the same place and save the same file.
 *
 * Two things are left out, both on purpose:
 * - A selection does not reach across sections, so a range is cut short at the end of the
 *   section it starts in, for both notes.
 * - Undo and redo inside a script are skipped: the whole note groups typing by the clock.
 *   The sectioned note's undo is checked on its own at the end, where every step is taken
 *   back and the note must be the file again.
 *
 * A case is followed only while the whole note would reopen as it is shown (rule 4). Past
 * that point the whole note is no model.
 */
object SectionModel {

    data class Difference(val step: Int, val what: String, val detail: String) {
        override fun toString(): String = "step $step: $what\n$detail"
    }

    /** How a run ended: what differed, if anything, and how much of the script was compared. */
    data class Outcome(
        val difference: Difference?,
        val comparedSteps: Int,
        val sections: Int,
        val restructured: Boolean,
        /** True when the comparison stopped early because the whole note broke rule 4. */
        val modelLost: Boolean = false,
    )

    fun firstDifference(source: String, script: List<Edit>, sectionSize: Int): Difference? =
        run(source, script, sectionSize).difference

    fun run(source: String, script: List<Edit>, sectionSize: Int): Outcome {
        val whole = EditorDriver(source)
        val document = HyphenDocument(source, sectionSize, undoDebounceMillis = 0)
        val sectionsAtStart = document.sectionCount
        var compared = 0
        var modelLost = false
        val placedScript = ArrayList<Edit>()
        fun outcome(difference: Difference?) =
            Outcome(difference, compared, sectionsAtStart, document.structureVersion > 0, modelLost)

        if (!isExact(whole)) return Outcome(null, 0, sectionsAtStart, false, modelLost = true)
        compare(-1, whole, document, null)?.let { return outcome(it) }
        val initialText = document.plainText()

        for ((step, edit) in script.withIndex()) {
            if (edit == Edit.Undo || edit == Edit.Redo) continue

            val placed = place(edit, whole, document)
            placedScript.add(placed.global)
            whole.apply(placed.global)
            val caret = document.apply(placed.section, joinPrevious = placed.joinPrevious) { state, shift ->
                EditorDriver(state).apply(moved(placed.local, shift))
            }
            // An edit can leave the whole note holding what its file would not open as:
            // a style put across two paragraphs is held as one and read back as two. The
            // next edit that reads the note again then changes a block it did not touch.
            // From there on the whole note is no model for the other.
            if (!isExact(whole)) {
                modelLost = true
                break
            }
            compared++
            val caretOffset = document.startOf(caret.section) + caret.offset
            val difference = compare(step, whole, document, caretOffset)
                ?: document.brokenInvariant()?.let { Difference(step, "sections", it) }
            if (difference != null) {
                // The whole note is the model only while it keeps the rules itself. Where
                // an edit in it changed a block it was not made in (rule 6), the note in
                // sections, which cannot do that, is right to differ.
                if (EditorRules.checkScript(source, placedScript, SaveMode.Normal) != null) {
                    modelLost = true
                    break
                }
                return outcome(difference)
            }
        }

        // Every step taken back gives the file again, and every step made again gives what
        // was there before.
        val edited = document.toMarkdown()
        val editedText = document.plainText()
        var guard = 0
        while (document.canUndo && guard++ < 10_000) document.undo()
        if (document.toMarkdown() != source) {
            return outcome(Difference(script.size, "undo", "after taking back every step the note saves as\n${EditScript.quote(document.toMarkdown())}\nand the file was\n${EditScript.quote(source)}"))
        }
        if (document.plainText() != initialText) {
            return outcome(Difference(script.size, "undo", "after taking back every step the text is\n${EditScript.quote(document.plainText())}\nand it was\n${EditScript.quote(initialText)}"))
        }
        guard = 0
        while (document.canRedo && guard++ < 10_000) document.redo()
        if (document.toMarkdown() != edited || document.plainText() != editedText) {
            return outcome(Difference(script.size, "redo", "after making every step again the note saves as\n${EditScript.quote(document.toMarkdown())}\nand it was\n${EditScript.quote(edited)}"))
        }
        return outcome(null)
    }

    /** True when [whole] holds exactly the text and styles that its own file opens with. */
    private fun isExact(whole: EditorDriver): Boolean {
        if (whole.state.checkSave() != SaveCheck.Matches) return false
        val fresh = HyphenTextState(whole.state.toMarkdown())
        if (fresh.text != whole.state.text) return false
        return fresh.spans.map { it.toString() }.sorted() == whole.state.spans.map { it.toString() }.sorted()
    }

    /** One edit, as the whole note gets it and as a section of the other note gets it. */
    class Placed(val global: Edit, val section: Int, val local: Edit, val joinPrevious: Boolean)

    fun place(edit: Edit, whole: EditorDriver, document: HyphenDocument): Placed {
        val range = whole.targetRange(edit)
            // A selection changes nothing, so it has no target; here it needs its places.
            ?: (edit as? Edit.Select)?.let {
                val first = whole.position(it.start)
                val second = whole.position(it.end)
                minOf(first, second)..maxOf(first, second)
            }
            ?: 0..0
        // The place the edit is made at: for Backspace the caret, not the character before.
        val anchor = if (edit is Edit.Backspace) whole.position(edit.at) else range.first
        val caret = document.locate(anchor)
        val sectionStart = anchor - caret.offset
        val sectionLength = document.section(caret.section).text.length
        // The last place of a section that has one after it is the start of that one.
        val limit = if (caret.section < document.sectionCount - 1) sectionStart + sectionLength - 1 else sectionStart + sectionLength
        val end = range.last.coerceIn(anchor, maxOf(anchor, limit))

        val global = withPlaces(edit, anchor, end)
        // Backspace at the start of a section: the two sections are joined first.
        val joinPrevious = edit is Edit.Backspace && caret.offset == 0 && caret.section > 0
        return Placed(global, caret.section, withPlaces(edit, anchor - sectionStart, end - sectionStart), joinPrevious)
    }

    /** [edit] with every place moved on by [shift]. */
    fun moved(edit: Edit, shift: Int): Edit {
        if (shift == 0) return edit
        return when (edit) {
            is Edit.Insert -> edit.copy(at = edit.at + shift)
            is Edit.Delete -> edit.copy(start = edit.start + shift, end = edit.end + shift)
            is Edit.Replace -> edit.copy(start = edit.start + shift, end = edit.end + shift)
            is Edit.ImeReplace -> edit.copy(start = edit.start + shift, end = edit.end + shift)
            is Edit.Backspace -> edit.copy(at = edit.at + shift)
            is Edit.Enter -> edit.copy(at = edit.at + shift)
            is Edit.Tab -> edit.copy(at = edit.at + shift)
            is Edit.ToggleStyle -> edit.copy(start = edit.start + shift, end = edit.end + shift)
            is Edit.ToggleCheckbox -> edit.copy(at = edit.at + shift)
            is Edit.ClearStyles -> edit.copy(start = edit.start + shift, end = edit.end + shift)
            is Edit.ToggleCodeBlock -> edit.copy(start = edit.start + shift, end = edit.end + shift)
            is Edit.Select -> edit.copy(start = edit.start + shift, end = edit.end + shift)
            Edit.Undo, Edit.Redo -> edit
        }
    }

    private fun withPlaces(edit: Edit, start: Int, end: Int): Edit = when (edit) {
        is Edit.Insert -> edit.copy(at = start)
        is Edit.Delete -> edit.copy(start = start, end = end)
        is Edit.Replace -> edit.copy(start = start, end = end)
        is Edit.ImeReplace -> edit.copy(start = start, end = end)
        is Edit.Backspace -> edit.copy(at = start)
        is Edit.Enter -> edit.copy(at = start)
        is Edit.Tab -> edit.copy(at = start)
        is Edit.ToggleStyle -> edit.copy(start = start, end = end)
        is Edit.ToggleCheckbox -> edit.copy(at = start)
        is Edit.ClearStyles -> edit.copy(start = start, end = end)
        is Edit.ToggleCodeBlock -> edit.copy(start = start, end = end)
        is Edit.Select -> edit.copy(start = start, end = end)
        Edit.Undo, Edit.Redo -> edit
    }

    private fun compare(step: Int, whole: EditorDriver, document: HyphenDocument, caret: Int?): Difference? {
        val wholeText = whole.state.text
        val text = document.plainText()
        if (text != wholeText) {
            return Difference(step, "text", "sections: ${EditScript.quote(text)}\nwhole:    ${EditScript.quote(wholeText)}")
        }
        val spans = ArrayList<MarkupStyleRange>()
        var start = 0
        for (index in 0 until document.sectionCount) {
            val state = document.section(index)
            for (span in state.spans) spans.add(span.copy(start = span.start + start, end = span.end + start))
            start += state.text.length
        }
        val ours = spans.map { it.toString() }.sorted()
        val theirs = whole.state.spans.map { it.toString() }.sorted()
        if (ours != theirs) {
            return Difference(
                step, "styles",
                "only in sections: ${ours - theirs.toSet()}\nonly in whole:    ${theirs - ours.toSet()}\ntext: ${EditScript.quote(text)}",
            )
        }
        val saved = document.toMarkdown()
        val wholeSaved = whole.state.toMarkdown()
        if (saved != wholeSaved) {
            return Difference(step, "saved", "sections: ${EditScript.quote(saved)}\nwhole:    ${EditScript.quote(wholeSaved)}")
        }
        if (caret != null && caret != whole.state.selection.start) {
            return Difference(step, "caret", "sections: $caret\nwhole:    ${whole.state.selection.start}\ntext: ${EditScript.quote(text)}")
        }
        return null
    }
}
