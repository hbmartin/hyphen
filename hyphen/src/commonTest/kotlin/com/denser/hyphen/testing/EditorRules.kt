package com.denser.hyphen.testing

import com.denser.hyphen.markdown.MarkdownSerializer
import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.state.HyphenTextState

/** The seven rules every test in this project checks. */
enum class Rule(val number: Int, val summary: String) {
    NoThrow(1, "nothing throws"),
    OpenSaveIdentical(2, "open and save returns the same text"),
    SaveReopenSaveStable(3, "save, reopen, save returns the same file"),
    MatchesFreshLoad(4, "the editor equals a fresh editor loaded from its own export"),
    RawBlocksCurrent(5, "every raw block exports the text on screen"),
    EditStaysInBlock(6, "an edit changes only its own top-level block"),
    UndoRedoExact(7, "undo and redo restore text, styles and export exactly"),
}

/**
 * How a file is written.
 *
 * [Normal] is what a user gets. [Forced] treats every block as edited, so it is the only
 * mode that measures the code which writes Markdown. Until untouched blocks are written
 * back from their original source, the two are the same.
 */
enum class SaveMode { Normal, Forced }

fun exportFor(state: HyphenTextState, mode: SaveMode): String = when (mode) {
    SaveMode.Normal -> state.toMarkdown()
    SaveMode.Forced -> state.toMarkdownRewritingEveryBlock()
}

/**
 * The first rule a source or script broke.
 *
 * @property step `-1` for the file as opened, otherwise the index of the edit.
 * @property kind A short fixed label for the way the rule broke, used to group findings.
 */
data class Violation(
    val rule: Rule,
    val step: Int,
    val edit: Edit?,
    val kind: String,
    val detail: String,
    val error: Throwable? = null,
) {
    override fun toString(): String = buildString {
        append("rule ").append(rule.number).append(" (").append(rule.summary).append("), ").append(kind)
        append(if (step < 0) ", on open" else ", at step $step: ${edit?.let { EditScript.encode(it) }}")
        append("\n").append(detail)
        error?.let { append("\n").append(it.toString()) }
    }
}

/** What opening and saving one file did, for sorting a corpus. */
class OpenSaveResult(
    val source: String,
    /** Set when opening, saving or reopening threw; [crashStage] says which. */
    val crash: Throwable?,
    val crashStage: String?,
    /** The first save, or null if it was never reached. */
    val saved: String?,
    /** The save after reopening [saved], or null if it was never reached. */
    val resaved: String?,
) {
    val identical: Boolean get() = saved == source
    val stable: Boolean get() = saved != null && resaved == saved

    fun brokenRules(): List<Rule> = buildList {
        if (crash != null) add(Rule.NoThrow)
        if (saved != null && !identical) add(Rule.OpenSaveIdentical)
        if (saved != null && resaved != null && !stable) add(Rule.SaveReopenSaveStable)
    }
}

/** What the editor holds at one moment: the three things the rules compare. */
class EditorView(val text: String, val spans: List<MarkupStyleRange>, val export: String) {
    fun sameAs(other: EditorView): Boolean =
        text == other.text && spans == other.spans && export == other.export
}

object EditorRules {

    /** Rules 1 to 3 on one file, without stopping at the first that breaks. */
    fun checkOpenSave(source: String, mode: SaveMode = SaveMode.Normal): OpenSaveResult {
        // The editor keeps a parser failure instead of throwing it, so that a file always
        // opens. For rule 1 a kept failure is a throw all the same.
        val state = try {
            HyphenTextState(source)
        } catch (t: Throwable) {
            return OpenSaveResult(source, t, "open", null, null)
        }
        state.parseFailure?.let { return OpenSaveResult(source, it, "open", null, null) }
        val saved = try {
            exportFor(state, mode)
        } catch (t: Throwable) {
            return OpenSaveResult(source, t, "save", null, null)
        }
        val resaved = try {
            val reopened = HyphenTextState(saved)
            reopened.parseFailure?.let { return OpenSaveResult(source, it, "reopen", saved, null) }
            exportFor(reopened, mode)
        } catch (t: Throwable) {
            return OpenSaveResult(source, t, "reopen", saved, null)
        }
        return OpenSaveResult(source, null, null, saved, resaved)
    }

    /**
     * Opens [source], applies [script], and returns the first violation among [rules].
     *
     * Rule 2 is checked once, before the first edit, and in normal mode only: in forced
     * mode every block is written again, and the files that does not give back are a
     * list of their own. Within one step the order is fixed, so the same fault is always
     * filed under the same rule: a throw, then a stale raw block, then a second save that
     * differs, then styles or text that differ from a fresh load, then an edit that left
     * its block, then undo.
     */
    fun checkScript(
        source: String,
        script: List<Edit>,
        mode: SaveMode = SaveMode.Normal,
        rules: Set<Rule> = Rule.entries.toSet(),
    ): Violation? {
        fun crash(step: Int, edit: Edit?, stage: String, t: Throwable) =
            if (Rule.NoThrow in rules) Violation(Rule.NoThrow, step, edit, stage, "${t::class.simpleName}: ${t.message}", t) else null

        val driver = try {
            EditorDriver(source)
        } catch (t: Throwable) {
            return crash(-1, null, "open", t)
        }
        driver.state.parseFailure?.let { failure -> crash(-1, null, "open", failure)?.let { return it } }
        var view = try {
            capture(driver.state, mode)
        } catch (t: Throwable) {
            return crash(-1, null, "save", t)
        }
        firstSaveViolation(source, view.export, mode, rules)?.let { return it }
        checkState(driver.state, view, previous = null, mode, rules, step = -1, edit = null)?.let { return it }

        var undoTarget: EditorView? = null
        var redoTarget: EditorView? = null

        for ((step, edit) in script.withIndex()) {
            val before = view
            val anchor = try {
                if (Rule.EditStaysInBlock in rules) exportAnchor(driver, edit, mode) else null
            } catch (t: Throwable) {
                return crash(step, edit, "partial-save", t)
            }

            try {
                driver.apply(edit)
            } catch (t: Throwable) {
                return crash(step, edit, "edit", t)
            }
            driver.state.parseFailure?.let { failure -> crash(step, edit, "edit", failure)?.let { return it } }
            view = try {
                capture(driver.state, mode)
            } catch (t: Throwable) {
                return crash(step, edit, "save", t)
            }

            checkState(driver.state, view, before, mode, rules, step, edit)?.let { return it }

            if (anchor != null && Rule.EditStaysInBlock in rules) {
                checkLocality(before.export, view.export, anchor, step, edit)?.let { return it }
            }
            if (edit is Edit.Select && Rule.EditStaysInBlock in rules && view.export != before.export) {
                // Moving the caret is not an edit at all, so no block may change.
                return Violation(
                    Rule.EditStaysInBlock, step, edit, "caret-move",
                    "moving the caret changed the saved text\n" +
                        "before: ${EditScript.quote(before.export)}\nafter:  ${EditScript.quote(view.export)}",
                )
            }

            when (edit) {
                Edit.Undo -> {
                    val target = undoTarget
                    if (Rule.UndoRedoExact in rules && target != null && !view.sameAs(target)) {
                        return Violation(Rule.UndoRedoExact, step, edit, "undo", describeDifference(target, view))
                    }
                    redoTarget = if (view.sameAs(before)) null else before
                    undoTarget = null
                }
                Edit.Redo -> {
                    val target = redoTarget
                    if (Rule.UndoRedoExact in rules && target != null && !view.sameAs(target)) {
                        return Violation(Rule.UndoRedoExact, step, edit, "redo", describeDifference(target, view))
                    }
                    redoTarget = null
                    undoTarget = null
                }
                else -> {
                    redoTarget = null
                    // Only edits that always save an undo point first have a known target;
                    // typing is grouped by a timer, so its target depends on the clock.
                    undoTarget = if (savesUndoPointFirst(edit) && !view.sameAs(before)) before else null
                }
            }
        }
        return null
    }

    fun capture(state: HyphenTextState, mode: SaveMode): EditorView =
        EditorView(state.text, normalized(state.spans, state.textFieldState.text), exportFor(state, mode))

    /** Rule 2 for a script: what the file saves as before anything is edited. */
    fun firstSaveViolation(source: String, saved: String, mode: SaveMode, rules: Set<Rule>): Violation? {
        if (Rule.OpenSaveIdentical !in rules || mode != SaveMode.Normal || saved == source) return null
        return Violation(
            Rule.OpenSaveIdentical, -1, null, "first-save",
            "file:  ${EditScript.quote(source)}\nsaved: ${EditScript.quote(saved)}",
        )
    }

    private fun checkState(
        state: HyphenTextState,
        view: EditorView,
        previous: EditorView?,
        mode: SaveMode,
        rules: Set<Rule>,
        step: Int,
        edit: Edit?,
    ): Violation? {
        if (Rule.RawBlocksCurrent in rules) {
            staleRawBlock(state)?.let { return Violation(Rule.RawBlocksCurrent, step, edit, "stale-raw-block", it) }
        }

        val needsFresh = Rule.SaveReopenSaveStable in rules || Rule.MatchesFreshLoad in rules
        if (!needsFresh) return null
        val fresh = try {
            val reopened = HyphenTextState(view.export)
            reopened.parseFailure?.let { throw it }
            capture(reopened, mode)
        } catch (t: Throwable) {
            return if (Rule.NoThrow in rules) {
                Violation(Rule.NoThrow, step, edit, "reopen", "${t::class.simpleName}: ${t.message}", t)
            } else null
        }

        // Fault 3: a bare URL was edited and its link still points at the old address. The
        // save reloads consistently, so only this comparison with the step before sees it.
        if (Rule.MatchesFreshLoad in rules && previous != null && bareUrlDrifted(previous, view)) {
            return Violation(Rule.MatchesFreshLoad, step, edit, "bare-url", describeDifference(view, fresh))
        }
        if (Rule.SaveReopenSaveStable in rules && fresh.export != view.export) {
            return Violation(
                Rule.SaveReopenSaveStable, step, edit, "second-save",
                "first save:  ${EditScript.quote(view.export)}\nsecond save: ${EditScript.quote(fresh.export)}",
            )
        }
        if (Rule.MatchesFreshLoad in rules) {
            if (fresh.text == view.text && fresh.spans != view.spans) {
                return Violation(Rule.MatchesFreshLoad, step, edit, "styles", describeDifference(view, fresh))
            }
            if (fresh.text != view.text) {
                return Violation(Rule.MatchesFreshLoad, step, edit, "text", describeDifference(view, fresh))
            }
        }
        return null
    }

    /** A raw block whose stored Markdown no longer matches the text it covers, if any. */
    fun staleRawBlock(state: HyphenTextState): String? {
        val screen = state.textFieldState.text
        for (span in state.spans) {
            val raw = (span.style as? MarkupStyle.Passthrough)?.rawMarkdown ?: continue
            if (span.end > screen.length) {
                return "raw block ${span.start}..${span.end} runs past the text (${screen.length})"
            }
            val covered = screen.substring(span.start, span.end)
            if (covered != raw) {
                return "on screen: ${EditScript.quote(covered)}\nwill save: ${EditScript.quote(raw)}"
            }
        }
        return null
    }

    private fun checkLocality(before: String, after: String, anchor: IntRange, step: Int, edit: Edit): Violation? {
        if (before == after) return null
        val window = BlockSegmenter.allowedWindow(before, anchor.first, anchor.last)
        val prefix = commonPrefixLength(before, after)
        val suffix = commonSuffixLength(before, after)
        val keptBefore = prefix >= window.start
        val keptAfter = suffix >= before.length - window.end
        if (keptBefore && keptAfter) return null
        val where = if (!keptBefore) "before" else "after"
        return Violation(
            Rule.EditStaysInBlock, step, edit, "changed-$where-block",
            "the edit sits at ${anchor.first}..${anchor.last} of the saved text and may change " +
                "${window.start}..${window.end}, but the save changed from offset $prefix " +
                "to ${before.length - suffix}\n" +
                "before: ${EditScript.quote(before)}\nafter:  ${EditScript.quote(after)}",
        )
    }

    /**
     * Where the edit sits in the saved text. The editor tells which piece of the saved
     * text holds each end of the edit; which block of the file that is, and so what may
     * change, is then worked out from the saved text alone by [BlockSegmenter].
     */
    private fun exportAnchor(driver: EditorDriver, edit: Edit, mode: SaveMode): IntRange? {
        val target = driver.targetRange(edit) ?: return null
        return driver.state.savedRangeOf(target.first, target.last, rewriteAll = mode == SaveMode.Forced)
    }

    private fun savesUndoPointFirst(edit: Edit): Boolean = when (edit) {
        is Edit.Enter, is Edit.Tab, is Edit.ToggleStyle, is Edit.ToggleCheckbox,
        is Edit.ClearStyles, is Edit.ToggleCodeBlock -> true
        else -> false
    }

    private fun bareUrlDrifted(previous: EditorView, current: EditorView): Boolean {
        val wasBare = previous.spans.mapNotNull { span ->
            val url = (span.style as? MarkupStyle.Link)?.url ?: return@mapNotNull null
            // A link the file wrote with brackets keeps its address whatever its text says.
            val writtenWithBrackets = span.origin?.open?.startsWith("[") == true
            if (!writtenWithBrackets && span.end <= previous.text.length &&
                previous.text.substring(span.start, span.end) == url
            ) {
                url
            } else null
        }.toSet()
        if (wasBare.isEmpty()) return false
        return current.spans.any { span ->
            val url = (span.style as? MarkupStyle.Link)?.url ?: return@any false
            url in wasBare && span.end <= current.text.length && current.text.substring(span.start, span.end) != url
        }
    }

    /**
     * Spans in one order, each with the markers it would really be saved with: an origin
     * that no longer fits the text, or that says what the editor writes anyway, is left out.
     *
     * Inline styles are compared as saving places their markers: cut at every line end,
     * without the spaces at their ends and without a line's list or quote marker. Markdown
     * cannot say that a style covers those, and none of them shows on screen, so an
     * editor whose bold runs over a line end equals one with bold on both lines.
     */
    private fun normalized(spans: List<MarkupStyleRange>, text: CharSequence): List<MarkupStyleRange> =
        MarkdownSerializer.asSaved(spans, text)
            // Which characters are saved with a backslash is not a style on screen; a
            // character that loses its backslash and changes meaning shows as a difference
            // in text or in the other styles.
            .filterNot { it.style is MarkupStyle.Escaped }
            .map { MarkdownSerializer.withEffectiveOrigin(it, text) }
            .sortedWith(
                compareBy<MarkupStyleRange>(
                    { it.start }, { it.end }, { it.style.toString() }, { it.origin?.open.orEmpty() }, { it.origin?.close.orEmpty() },
                ),
            )


    fun describeDifference(expected: EditorView, actual: EditorView): String = buildString {
        if (expected.text != actual.text) {
            append("text:   ").append(EditScript.quote(expected.text)).append("\n")
            append("        ").append(EditScript.quote(actual.text)).append("\n")
        }
        if (expected.spans != actual.spans) {
            append("styles: ").append(describeSpans(expected.spans - actual.spans.toSet())).append("\n")
            append("        ").append(describeSpans(actual.spans - expected.spans.toSet())).append("\n")
        }
        if (expected.export != actual.export) {
            append("save:   ").append(EditScript.quote(expected.export)).append("\n")
            append("        ").append(EditScript.quote(actual.export)).append("\n")
        }
    }.trimEnd()

    private fun describeSpans(spans: List<MarkupStyleRange>): String =
        if (spans.isEmpty()) "(none)" else spans.joinToString(", ") { span ->
            val name = when (val style = span.style) {
                is MarkupStyle.Passthrough -> "Raw(${EditScript.quote(style.rawMarkdown.take(24))})"
                else -> style.toString()
            }
            "$name@${span.start}..${span.end}"
        }
}
