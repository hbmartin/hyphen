package com.denser.hyphen.state

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.insert
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.text.TextRange
import com.denser.hyphen.markdown.Addresses
import com.denser.hyphen.markdown.CodeFenceInfo
import com.denser.hyphen.markdown.CodeFenceUtils
import com.denser.hyphen.markdown.MarkdownProcessor
import com.denser.hyphen.markdown.MarkdownSerializer
import com.denser.hyphen.markdown.Alerts
import com.denser.hyphen.markdown.RawRegions
import com.denser.hyphen.markdown.References
import com.denser.hyphen.model.AlertRange
import com.denser.hyphen.model.FootnoteRange
import com.denser.hyphen.model.MarkdownTable
import com.denser.hyphen.model.NoteReferences
import com.denser.hyphen.model.ReferenceLinkRange
import com.denser.hyphen.model.TableRange
import com.denser.hyphen.ui.interaction.PassthroughKind
import com.denser.hyphen.ui.interaction.classifyPassthrough
import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.model.SpanInputDevice
import com.denser.hyphen.model.SpanInteractionRequest
import com.denser.hyphen.model.SpanTrigger
import com.denser.hyphen.model.StyleSets
import com.denser.hyphen.model.TriggerConfig
import com.denser.hyphen.model.TriggerState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Hoisted state for a Hyphen markdown text editor.
 *
 * [HyphenTextState] is the single source of truth for all editor content. It holds the raw
 * plain text (stripped of Markdown syntax), the list of active [MarkupStyleRange] spans that
 * describe formatting, pending typing overrides, and the full undo/redo history.
 *
 * Markdown syntax entered by the user is processed by [MarkdownProcessor] and immediately
 * converted into spans — the [text] property therefore always contains clean, undecorated
 * content. Call [toMarkdown] or collect [markdownFlow] to serialize the current state back
 * to a Markdown string.
 *
 * **Typical usage**
 * ```kotlin
 * val state = rememberHyphenTextState()
 *
 * HyphenBasicTextEditor(state = state)
 *
 * // Bold the selected range from a toolbar button
 * Button(onClick = { state.toggleStyle(MarkupStyle.Bold) }) {
 * Text("B")
 * }
 *
 * // Read the result
 * val markdown = state.toMarkdown()
 * ```
 *
 * **Initializing with Markdown**
 *
 * Pass a Markdown string to the constructor and it will be parsed on creation. You can also
 * update the content programmatically later using [setMarkdown]:
 * ```kotlin
 * val state = rememberHyphenTextState("**Hello**, _world_!")
 * // state.text == "Hello, world!"
 * // state.spans contains Bold(0..5) and Italic(7..12)
 * ```
 *
 * @param initialText Plain text or Markdown string used to seed the editor on creation.
 *   Markdown syntax is parsed immediately — [text] will contain the clean result.
 * @param initialTriggerConfigs Optional list of [TriggerConfig] triggers (like `@` or `#`) to configure
 *   and parse mentions in the [initialText] on creation. Defaults to an empty list.
 */
class HyphenTextState internal constructor(
    initialText: String,
    initialTriggerConfigs: List<TriggerConfig>,
    /** Set when this state holds one section of a longer note: the format of the whole file. */
    private val sectionFormat: FileFormat?,
    parts: StateParts?,
    startsNote: Boolean = true,
) {
    constructor(
        initialText: String = "",
        initialTriggerConfigs: List<TriggerConfig> = emptyList(),
    ) : this(initialText, initialTriggerConfigs, null, null)

    /**
     * Whether this text is the start of a note. Front matter is read only there: a section
     * further down a long note that starts with `---` starts with a rule.
     */
    internal var startsNote: Boolean = startsNote
        private set

    /**
     * The underlying [TextFieldState] driving the Compose text field.
     *
     * Exposed for integration with [androidx.compose.foundation.text.BasicTextField] and Material3 decorators. Prefer the
     * higher-level API ([text], [selection], [toggleStyle], etc.) for all formatting
     * operations — mutating [textFieldState] directly bypasses span tracking and undo history.
     */
    val textFieldState = TextFieldState()

    /** The current plain text content of the editor, with all Markdown syntax stripped. */
    val text: String
        get() = textFieldState.text.toString()

    /** The current cursor position or selected range within [text]. */
    val selection: TextRange get() = textFieldState.selection

    internal val _spans = mutableStateListOf<MarkupStyleRange>()
    internal var spansVersion by mutableIntStateOf(0)
        private set

    /**
     * The active list of [MarkupStyleRange] entries describing all inline and block
     * formatting applied to [text]. Observed as Compose snapshot state — any composable
     * reading this list will recompose when spans change.
     */
    val spans: List<MarkupStyleRange> get() = _spans

    /**
     * The GitHub alerts in [text]: quotes whose first line is `[!NOTE]`, `[!TIP]`,
     * `[!IMPORTANT]`, `[!WARNING]` or `[!CAUTION]` and nothing else.
     *
     * An alert is a quote, so its lines are in [spans] as [MarkupStyle.Blockquote] and the
     * marker line is in [text] as it is written. This list is worked out from the two each
     * time it is read, and reading it in a composable recomposes when either changes.
     */
    val alerts: List<AlertRange> get() = Alerts.find(textFieldState.text, _spans)

    /**
     * The tables in [text], in order. A table stays in [text] as its source and in [spans]
     * as a [MarkupStyle.Passthrough]; this reads each one as a [MarkdownTable] when asked.
     */
    val tables: List<TableRange>
        get() {
            var found: ArrayList<TableRange>? = null
            for (span in _spans) {
                val raw = (span.style as? MarkupStyle.Passthrough)?.rawMarkdown ?: continue
                if (classifyPassthrough(raw) != PassthroughKind.Table) continue
                val table = MarkdownTable.parse(raw) ?: continue
                (found ?: ArrayList<TableRange>().also { found = it }).add(TableRange(span.start, span.end, table))
            }
            return found?.apply { sortBy { it.start } } ?: emptyList()
        }

    /**
     * The link definitions and footnotes of the rest of the note, when this editor holds
     * one section of a long note. [com.denser.hyphen.document.HyphenDocument.shareReferences]
     * sets it. With [NoteReferences.None], the default, only what is in [text] counts.
     */
    var noteReferences: NoteReferences by mutableStateOf(NoteReferences.None)

    /**
     * The reference links in [text] whose definition is found: `[text][label]`, `[text][]`
     * and `[label]` with a `[label]: address` in the note.
     *
     * A reference link stays in [text] as it is written, and in [spans] as a
     * [MarkupStyle.Passthrough]. This list is worked out from the two each time it is read.
     */
    val referenceLinks: List<ReferenceLinkRange>
        get() = References.find(textFieldState.text, _spans, noteReferences).links

    /**
     * The footnotes in [text]: every `[^label]` that has a definition, and the `[^label]`
     * that starts each definition. Worked out from [text] and [spans] each time it is read.
     */
    val footnotes: List<FootnoteRange>
        get() = References.find(textFieldState.text, _spans, noteReferences).footnotes

    /** What [text] adds to the references of a note: its own definitions and footnote uses. */
    internal fun ownReferences(): References.Own =
        References.find(textFieldState.text, _spans, NoteReferences.None).own

    /**
     * Where the footnote at [offset] leads: from a reference to the start of its definition,
     * and from a definition to the first reference to it. Null when there is no footnote at
     * [offset], or its other end is not in [text].
     */
    fun footnoteCounterpart(offset: Int): Int? {
        val all = footnotes
        val from = all.firstOrNull { offset >= it.start && offset <= it.end } ?: return null
        val label = NoteReferences.normalizedLabel(from.label)
        return all.firstOrNull {
            it.isDefinition != from.isDefinition && NoteReferences.normalizedLabel(it.label) == label
        }?.start
    }

    /** Puts the caret at [offset] of [text]. The field brings it into view as for any move of the caret. */
    fun moveCaretTo(offset: Int) {
        val at = offset.coerceIn(0, textFieldState.text.length)
        textFieldState.edit { selection = TextRange(at) }
    }

    /**
     * The error from the most recent read of the text as Markdown that failed, or `null`
     * if none has failed since the content was loaded.
     *
     * The parser can fail on input it cannot handle. The editor then carries on instead of
     * throwing: the text it could not read is shown as plain text and saved exactly as it
     * is, so a file always opens and typing is never lost. The error is kept here so the
     * host can tell the user or report it. [setMarkdown] and [setMarkdownAsync] clear it.
     *
     * Observed as Compose snapshot state.
     */
    var parseFailure: Throwable? by mutableStateOf(null)
        private set

    /**
     * Runs one read of the text as Markdown. A read that throws counts as a read that
     * found no Markdown, and its error is kept in [parseFailure].
     */
    private inline fun <T> readMarkdown(read: () -> T?): T? =
        try {
            read()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            parseFailure = failure
            null
        }

    /**
     * Transient formatting intent for the next typed character(s).
     *
     * When the cursor is collapsed (no selection) and the user toggles a style, that intent
     * is stored here rather than creating a zero-length span. The override is applied to the
     * next inserted characters and then cleared. A `true` value means the style will be
     * applied; `false` means it will be suppressed even if the cursor sits inside an existing
     * span of that style.
     */
    var pendingOverrides by mutableStateOf(mapOf<MarkupStyle, Boolean>())
        internal set

    /** `true` if there is at least one state in the undo stack. */
    val canUndo: Boolean get() = historyManager.canUndo

    /** `true` if there is at least one state in the redo stack. */
    val canRedo: Boolean get() = historyManager.canRedo

    /**
     * Enables Hyphen's built-in undo/redo stack.
     *
     * When set to `false`, the internal stack is cleared and [canUndo] and [canRedo] stay
     * `false`. Use with [onCheckpoint], [onUndo], [onRedo], [snapshot], and [restore] to
     * manage history externally.
     */
    var historyEnabled: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            if (!value) {
                historyManager.clear()
            }
        }

    /**
     * Called at edit boundaries with the pre-edit [HyphenSnapshot] and a `force` flag that
     * is `true` for discrete operations (first change, word boundary, paste, formatting
     * toggles, checkbox/code-block/rule edits) and `false` for continuous typing.
     *
     * Always store the passed `snapshot` parameter rather than calling [snapshot] or
     * [toMarkdown] inside this callback, because some operations emit `snapshot` after
     * mutating the buffer. Hosts should also deduplicate consecutive equal snapshots
     * (for example, plain Enter can emit twice).
     */
    var onCheckpoint: ((snapshot: HyphenSnapshot, force: Boolean) -> Unit)? = null

    /**
     * When non-null, intercepts [undo] (including hardware `Ctrl+Z` / `Cmd+Z`) instead of
     * using the internal history stack.
     */
    var onUndo: (() -> Unit)? = null

    /**
     * When non-null, intercepts [redo] (including hardware `Ctrl+Y` / `Cmd+Shift+Z` /
     * `Ctrl+Shift+Z`) instead of using the internal history stack.
     */
    var onRedo: (() -> Unit)? = null

    private val historyManager = HistoryManager()
    private val selectionManager = SelectionManager()
    private var hasEmittedCheckpoint = false
    private var isUndoingOrRedoing = false
    private var lastCursorPosition = 0
    private var _cachedMarkdown: String? = null

    /**
     * The link span currently being edited in a dialog.
     */
    var activeLinkForEditing by mutableStateOf<MarkupStyleRange?>(null)
        private set

    var activeSpanInteraction by mutableStateOf<SpanInteractionRequest?>(null)
        private set

    /**
     * Configuration for triggers like @, #, etc.
     */
    var triggerConfigs by mutableStateOf<List<TriggerConfig>>(initialTriggerConfigs)

    /**
     * Current active trigger state (e.g., if user is currently typing after an '@').
     */
    var activeTrigger by mutableStateOf<TriggerState?>(null)
        private set

    /**
     * The index of the currently selected suggestion in the autocomplete menu.
     * Custom suggestion menus should read this to highlight the active item.
     */
    var suggestionSelectedIndex by mutableStateOf(0)

    /**
     * The total number of suggestions currently available in the autocomplete menu.
     * Custom suggestion menus MUST set this value so the editor can clamp keyboard
     * navigation (Up/Down arrows) to the available range.
     */
    var suggestionCount by mutableStateOf(0)

    /**
     * Set to `true` by the editor when the user presses Enter while a trigger popup is active.
     * Custom suggestion menus should watch this property and call [completeMention] or
     * perform their own completion logic when it becomes `true`.
     */
    var suggestionSelectionRequested by mutableStateOf(false)

    internal fun updateActiveTrigger(trigger: TriggerState?) {
        activeTrigger = trigger
        suggestionSelectedIndex = 0
    }

    /**
     * Completes an active trigger by replacing the trigger text with a formatted mention span.
     *
     * @param id The unique identifier for the mentioned entity.
     * @param display The text to show in the editor.
     * @param triggerEnd Optional closing marker to append if it's not already present in [display].
     * @param trigger The specific [TriggerState] to complete. If null, falls back to [activeTrigger].
     */
    fun completeMention(id: String, display: String, triggerEnd: String? = null, trigger: TriggerState? = null) {
        val active = trigger ?: activeTrigger ?: return
        val scheme = active.config.scheme
        val start = active.startIndex
        val end = (active.startIndex + active.config.trigger.length + active.query.length).coerceAtMost(text.length)
        
        val prefix = active.config.trigger
        val endMarker = triggerEnd ?: active.config.endTrigger ?: ""

        var finalDisplay = if (!display.startsWith(prefix)) "$prefix$display" else display

        if (endMarker.isNotEmpty() && !finalDisplay.endsWith(endMarker)) {
            finalDisplay = "$finalDisplay$endMarker"
        }

        val trailingSpace = if (active.config.addSpaceOnCompletion) " " else ""
        val actualDisplay = "$finalDisplay$trailingSpace"
        
        saveSnapshot(force = true)
        
        textFieldState.edit {
            replace(start, end, actualDisplay)
            selection = TextRange(start + actualDisplay.length)
        }
        
        val lengthDiff = actualDisplay.length - (end - start)
        val shiftedSpans = SpanManager.shiftSpans(_spans, start, lengthDiff)
        
        val newMentionStyle = MarkupStyle.Mention(id, finalDisplay, scheme)
        val newSpan = MarkupStyleRange(newMentionStyle, start, start + finalDisplay.length)
        
        val updated = shiftedSpans.toMutableList()
        updated.removeAll { 
            it.style is MarkupStyle.Mention && it.style.id.isEmpty() &&
            (it.start == start || it.start == start + lengthDiff)
        }
        updated.add(newSpan)
        
        replaceSpans(SpanManager.consolidateSpans(updated))
        
        updateActiveTrigger(null)

        textFieldState.edit {
            selection = TextRange(start + actualDisplay.length)
        }
    }

    /**
     * Clears the currently active trigger state, dismissing any suggestions or popups.
     */
    fun dismissActiveTrigger() {
        updateActiveTrigger(null)
    }

    /**
     * Programmatically activates a trigger at the current cursor position.
     * 
     * @param config The [TriggerConfig] to activate.
     * @param query The initial query string.
     */
    fun activateTrigger(config: TriggerConfig, query: String = "") {
        val cursor = selection.start
        updateActiveTrigger(TriggerState(config, cursor, query))
    }

    /**
     * Programmatically inserts text at the current cursor position, shifting spans and
     * triggering markdown processing / active triggers as if the text was typed by the user.
     *
     * @param value The text to insert.
     */
    fun insertText(value: String) {
        saveSnapshot(force = true)
        val (selStart, selEnd) = resolvedSelection()
        
        textFieldState.edit {
            replace(selStart, selEnd, value)
            this.selection = TextRange(selStart + value.length)

            processInput(this)
        }
    }

    /**
     * Programmatically inserts a formatted mention at the current cursor position.
     *
     * @param display The text to display in the editor (e.g. "@John Doe").
     * @param scheme The mention scheme (e.g. "user").
     * @param id The unique identifier for the mention (e.g. "123").
     */
    fun insertMention(display: String, scheme: String, id: String) {
        saveSnapshot(force = true)
        val (selStart, selEnd) = resolvedSelection()

        textFieldState.edit {
            replace(selStart, selEnd, display)
            this.selection = TextRange(selStart + display.length)
        }

        val withoutDeleted = SpanManager.spliceRange(_spans, selStart, selEnd, display.length)
        val mentionSpan = MarkupStyleRange(
            style = MarkupStyle.Mention(id = id, display = display, scheme = scheme),
            start = selStart,
            end = selStart + display.length
        )
        replaceSpans(SpanManager.consolidateSpans(withoutDeleted + mentionSpan))
        updateActiveTrigger(null)
        clearPendingOverrides()
        selectionManager.clear()
    }

    /**
     * Whether the text field currently has input focus.
     *
     * Kept in sync by [com.denser.hyphen.ui.HyphenBasicTextEditor] via `onFocusChanged`. Used by [SelectionManager]
     * to decide whether to fall back to the last valid selection when a toolbar button is
     * tapped — tapping a button causes the field to lose focus before the click is processed,
     * which would otherwise collapse the selection to zero.
     */
    var isFocused: Boolean
        get() = selectionManager.isFocused
        set(value) {
            selectionManager.isFocused = value
            hasFocus = value
        }

    /** [isFocused] as state that what is drawn can follow. */
    internal var hasFocus: Boolean by mutableStateOf(false)
        private set

    /**
     * Whether the editor showing this state draws tables as grids. Set by the editor. While
     * it is true the caret steps over a table: see [com.denser.hyphen.ui.style.TableStyle].
     */
    internal var tablesAreGrids: Boolean = false

    /**
     * Which top-level blocks of the loaded file are untouched, so that saving writes them
     * back from the file's own characters. Replaced, never changed: see [BlockLedger].
     */
    private var ledger: BlockLedger = BlockLedger.edited("")

    /** What [toMarkdown] last wrote for each edited block, so that an unchanged one is not checked again. */
    private var writtenRuns: Map<WrittenRunKey, String> = emptyMap()

    init {
        if (parts != null) {
            // Text that was read before, handed over as it is.
            textFieldState.edit {
                replace(0, length, parts.text)
                selection = TextRange(parts.selection.start.coerceIn(0, length), parts.selection.end.coerceIn(0, length))
            }
            _spans.addAll(parts.spans)
            ledger = parts.ledger
        } else {
            val normalizedInitial = normalizeSource(initialText)
            val markdownResult = readMarkdown { readWholeFile(normalizedInitial) }
            if (markdownResult != null) {
                textFieldState.edit {
                    replace(0, length, markdownResult.cleanText)
                }
                _spans.addAll(SpanManager.consolidateSpans(markdownResult.newSpans))
            } else {
                textFieldState.setTextAndPlaceCursorAtEnd(normalizedInitial)
            }
            ledger = loadedLedger(initialText, normalizedInitial, markdownResult)
        }
    }

    /**
     * True when a block at the end of the text is still open, so that text added after an
     * empty line would be read as part of it: a code fence that has not been closed, or a
     * comment. A section of a longer note that ends like this cannot stand alone.
     *
     * A block that is closed ends with its last character. One that is open takes in
     * everything up to the end of the text, the empty lines there too, and that is how it
     * is told.
     */
    internal fun endsInAnOpenBlock(): Boolean {
        val current = textFieldState.text
        val length = current.length
        if (length < 2 || current[length - 1] != '\n' || current[length - 2] != '\n') return false
        for (span in _spans) {
            if (span.style is MarkupStyle.Passthrough && span.end >= length) return true
        }
        return false
    }

    /** The text, the styles and the ledger as they are now, to build another state from. */
    internal fun parts(): StateParts {
        syncLedger()
        return StateParts(text, _spans.toList(), ledger, selection)
    }

    private fun loadedLedger(
        source: String,
        normalized: String,
        result: MarkdownProcessor.ProcessResult?,
    ): BlockLedger = BlockLedger.load(
        source = source,
        normalized = normalized,
        blockStarts = result?.blockStarts?.takeIf { it.isNotEmpty() },
        deletions = result?.rawDeletions ?: emptyList(),
        cleanText = result?.cleanText ?: normalized,
        spans = _spans.toList(),
        knownFormat = sectionFormat,
    )

    /**
     * Says that this text now is, or no longer is, the start of its note, and reads it
     * again when that can change what its first lines are.
     */
    internal fun setStartsNote(starts: Boolean) {
        if (startsNote == starts) return
        startsNote = starts
        if (text.startsWith("---")) rereadBlocks()
    }

    /** Where the front matter among [spans] of the start of this text ends, or 0 when there is none. */
    private fun frontMatterIn(spans: List<MarkupStyleRange>): Int {
        if (!startsNote) return 0
        for (span in spans) {
            val raw = (span.style as? MarkupStyle.Passthrough)?.rawMarkdown ?: continue
            if (span.start == 0 && raw.startsWith("---") && RawRegions.frontMatterEnd(raw) == raw.length) return span.end
        }
        return 0
    }

    /**
     * The start of the second line, when the text shows a setting there that the file does
     * not have; otherwise `null`.
     *
     * Front matter needs a setting on the line after its first `---`. `name: value` under a
     * heading is `# name: value` in the file, and with its name in bold it is
     * `**name**: value`. Neither is a setting, so a note that goes on to a line of `---`
     * has no front matter. The text shows `name: value` for both.
     */
    private fun settingUnderAStyle(spans: List<MarkupStyleRange>, text: CharSequence): Int? {
        if (!startsNote || text.length < 5 || text[0] != '-' || text[1] != '-' || text[2] != '-') return null
        val lineStart = BlockStyleManager.lineEndAt(text, 0) + 1
        if (lineStart >= text.length) return null
        val colon = RawRegions.settingNameEnd(text, lineStart, BlockStyleManager.lineEndAt(text, lineStart))
        if (colon == -1) return null
        // A marker right after the colon is in the way as well: `name:** value**`.
        return if (spans.any { hasMarkers(it.style) && it.start <= colon + 1 && it.end > lineStart }) lineStart else null
    }

    /**
     * Reads the text again when a change of styles alone made front matter of its first
     * lines, or unmade it: bold taken off the name of the first setting, or a heading put
     * on its line. Typing reads the text again by itself.
     */
    private fun settleFrontMatter() {
        if (!startsNote) return
        val current = textFieldState.text
        if (current.length < 7 || current[0] != '-' || current[1] != '-' || current[2] != '-') return
        val has = frontMatterIn(_spans)
        val shown = if (settingUnderAStyle(_spans, current) != null) 0 else RawRegions.frontMatterEnd(current).coerceAtLeast(0)
        if (has == shown) return
        rereadWholeText(_spans.toList(), selection.start, triggerConfigs, swallowedAsSource = true)
    }

    /**
     * True when the text has a `%%` in it that starts a comment as soon as another `%%`
     * follows it. A section of a longer note that has one cannot stand alone once a
     * section after it has a `%%` too.
     */
    internal fun hasAnOpenComment(): Boolean {
        val current = text
        if (current.indexOf("%%") == -1) return false
        return MarkdownProcessor.hasOpenComment(current, shieldFor(_spans, current).ofThisText())
    }

    /** True when the text has a `%%` in it, which can close a comment that a section before it opens. */
    internal fun holdsACommentMark(): Boolean = textFieldState.text.indexOf("%%") != -1

    /** [this] for a reading of the whole text of this state. */
    private fun MarkdownProcessor.Escapes.ofThisText(): MarkdownProcessor.Escapes = if (startsNote) atNoteStart() else this

    /**
     * Reads part of a file, in which a backslash before a punctuation character is an
     * escape: a block or a paragraph that was written to see how it reads.
     */
    private fun readFile(normalized: String): MarkdownProcessor.ProcessResult? =
        MarkdownProcessor.process(normalized, 0, triggerConfigs, escapes = MarkdownProcessor.Escapes.FromFile)

    /** Reads the whole text of a file. */
    private fun readWholeFile(normalized: String): MarkdownProcessor.ProcessResult? =
        MarkdownProcessor.process(normalized, 0, triggerConfigs, escapes = MarkdownProcessor.Escapes.FromFile.ofThisText())

    /**
     * How the editor's own [text] is read when [spans] are its styles. Three kinds of
     * characters are never markers, however the text around them changes:
     *
     * - those a file wrote with a backslash;
     * - the punctuation inside a code span: the code `a*b*c` would turn into code around
     *   an italic b;
     * - what looks like the start of a list, a quote or another block but stands at the
     *   start of styled text. The heading `## 1. Introduction` shows `1. Introduction`,
     *   and the bold line `**- not an item**` shows `- not an item`. In the file a marker
     *   comes before that text, so it starts no list, and typing in the line must not turn
     *   the heading into a list item.
     *
     * The same holds for brackets that read like the checkbox of a list item but stand at
     * the start of styled text: `- _[x] one_` shows `- [x] one` and is no task item.
     */
    private fun shieldFor(spans: List<MarkupStyleRange>, text: CharSequence): MarkdownProcessor.Escapes {
        var places: IntArray? = null
        var count = 0
        fun add(place: Int) {
            var array = places ?: IntArray(16).also { places = it }
            if (count == array.size) array = array.copyOf(count * 2).also { places = it }
            array[count++] = place
        }
        for (span in spans) {
            when (span.style) {
                is MarkupStyle.Escaped ->
                    for (place in span.start until span.end.coerceAtMost(text.length)) add(place)
                is MarkupStyle.InlineCode -> {
                    for (place in span.start.coerceAtLeast(0) until span.end.coerceAtMost(text.length)) {
                        if (MarkdownProcessor.isEscapable(text[place])) add(place)
                    }
                    blockStartUnder(span, spans, text)?.let(::add)
                    checkboxUnder(span, text)?.let(::add)
                    besideDollarsOf(span, text, ::add)
                }
                else -> {
                    blockStartUnder(span, spans, text)?.let(::add)
                    checkboxUnder(span, text)?.let(::add)
                    besideDollarsOf(span, text, ::add)
                }
            }
        }
        settingUnderAStyle(spans, text)?.let(::add)
        // A `$` right after a hidden character starts no math: in the file that character
        // is punctuation, or a marker stands between the two.
        val hidden = count
        for (index in 0 until hidden) {
            var place = (places ?: break)[index] + 1
            while (place in text.indices && text[place] == '$') add(place++)
        }
        val found = places ?: return MarkdownProcessor.Escapes.None
        val sorted = found.copyOf(count)
        sorted.sort()
        var kept = 0
        for (index in sorted.indices) {
            if (index == 0 || sorted[index] != sorted[index - 1]) sorted[kept++] = sorted[index]
        }
        return MarkdownProcessor.Escapes.shielding(if (kept == sorted.size) sorted else sorted.copyOf(kept))
    }

    /**
     * Reports the characters next to a dollar sign that a file reads differently from the
     * text on screen, because in the file a marker of [span] stands between them.
     *
     * Math starts at a `$` that follows a space or the start of a line, never at one
     * that follows punctuation, and ends at a `$` that no letter or digit follows.
     *
     * - In the file `*$a$* x` a star stands before the first `$`, so there is no math in
     *   it, though on screen that `$` starts the line. The same for a `$` right after the
     *   end of styled text. Math is not read inside the text of a link either. Those
     *   dollar signs are hidden.
     * - In the file `$a$*b*` a star follows the second `$`, which ends the math. On screen
     *   a `b` follows it. That letter is hidden, so the math is still found.
     */
    private inline fun besideDollarsOf(span: MarkupStyleRange, text: CharSequence, add: (Int) -> Unit) {
        val style = span.style
        val start = span.start.coerceIn(0, text.length)
        val end = span.end.coerceIn(start, text.length)
        if (style is MarkupStyle.Escaped || !hasMarkers(style) || style in StyleSets.allHeadings) return
        val isLink = style is MarkupStyle.Link
        if (isLink && span.origin == null && isBareAddressIn(text, span)) return
        if (isLink) {
            for (place in start until end) if (text[place] == '$') add(place)
        } else {
            var place = start
            while (place < end && text[place] == '$') add(place++)
        }
        var place = end
        while (place < text.length && text[place] == '$') add(place++)

        val afterOpening = start in 1 until text.length && text[start - 1] == '$' && isWordCharacter(text[start])
        val afterClosing = end in 1 until text.length && text[end - 1] == '$' && isWordCharacter(text[end])
        if (!afterOpening && !afterClosing) return
        val markers = span.origin ?: MarkdownSerializer.defaultMarkers(style, text, start, end) ?: return
        if (afterOpening && markers.open.firstOrNull()?.let(::isWordCharacter) == false) add(start)
        if (afterClosing && markers.close.firstOrNull()?.let(::isWordCharacter) == false) add(end)
    }

    /** A letter, a digit or an underscore: what may not follow the `$` that ends math. */
    private fun isWordCharacter(c: Char): Boolean = c.isLetterOrDigit() || c == '_'

    /**
     * The place of the first character of [span]'s line, when that character looks like
     * the start of a block and [span] has a marker before it in the file; otherwise `null`.
     * A line that is a list item or a quote has its marker for real, and its first
     * character is the one after that marker.
     */
    private fun blockStartUnder(span: MarkupStyleRange, spans: List<MarkupStyleRange>, text: CharSequence): Int? {
        if (!opensBeforeItsText(span, text) || span.start < 0 || span.start >= text.length) return null
        val lineStart = BlockStyleManager.lineStartAt(text, span.start)
        fun afterSpaces(from: Int): Int {
            var i = from
            while (i < text.length && (text[i] == ' ' || text[i] == '\t')) i++
            return i
        }
        // A quote holds lines of its own: what comes after its markers is read as a line
        // would be, so that is where a marker can stand.
        val plain = afterSpaces(afterQuoteMarkers(text, lineStart, spans))
        val listed = isListItemAt(plain, lineStart, spans)
        val afterMarker = afterSpaces(MarkdownSerializer.contentStartOfLine(text, lineStart))
        val first = when {
            // The style starts after what looks like a marker: its text starts there. It
            // starts no later than the style does: `> [* a](u)` shows `> * a`, and the
            // star is the link's first character, whatever it looks like after a `>`.
            plain < span.start -> minOf(afterMarker, span.start)
            // On a list item the text starts after the item's own marker.
            afterMarker != plain && listed -> afterMarker
            else -> plain
        }
        if (first < span.start || first >= span.end || first >= text.length) return null
        return if (startsLikeABlock(text, first)) first else null
    }

    /** True for a style that is written with a marker in front of its text. */
    private fun opensBeforeItsText(span: MarkupStyleRange, text: CharSequence): Boolean {
        val style = span.style
        return style in StyleSets.allHeadings || style is MarkupStyle.InlineCode ||
            style is MarkupStyle.Bold || style is MarkupStyle.Italic || style is MarkupStyle.Underline ||
            style is MarkupStyle.Strikethrough || style is MarkupStyle.Highlight ||
            (style is MarkupStyle.Link && !isBareAddressIn(text, span))
    }

    /**
     * The place that keeps the brackets after a list marker from being read as a checkbox,
     * when [span] starts inside them; otherwise `null`. The file has the marker of [span]
     * among those brackets, so the item is no task item.
     *
     * For `[ ]` that place is the opening bracket. For `[x]` it is the x: the brackets
     * are then still read as the link text they are in the file.
     */
    private fun checkboxUnder(span: MarkupStyleRange, text: CharSequence): Int? {
        if (!opensBeforeItsText(span, text) || span.start < 0 || span.start >= text.length) return null
        val lineStart = BlockStyleManager.lineStartAt(text, span.start)
        val lineEnd = BlockStyleManager.lineEndAt(text, lineStart)
        // A task item in a quote starts after the quote's markers.
        val afterQuote = lineStart + BlockStyleManager.quoteLeadLength(text, lineStart, lineEnd)
        val from = afterQuote + BlockStyleManager.leadingIndentLength(text, afterQuote, lineEnd)
        val item = BlockStyleManager.listPrefix(text, from, lineEnd) ?: return null
        if (!item.hasCheckbox) return null
        val box = from + item.boxStart
        if (span.start !in box..box + 2) return null
        return if (item.checked) box + 1 else box
    }

    /** True when the text at [at], the first of its line, would be read as the start of a block. */
    private fun startsLikeABlock(text: CharSequence, at: Int): Boolean {
        fun endsWord(index: Int) = index >= text.length || text[index] == ' ' || text[index] == '\t' || text[index] == '\n'
        fun onlyThisToLineEnd(c: Char): Boolean {
            var i = at
            while (i < text.length && text[i] != '\n') {
                if (text[i] != c && text[i] != ' ' && text[i] != '\t') return false
                i++
            }
            return true
        }
        return when (val c = text[at]) {
            '>', '|' -> true
            '#' -> {
                var i = at
                while (i < text.length && text[i] == '#') i++
                i - at <= 6 && endsWord(i)
            }
            '-', '+', '*', '_', '=' -> endsWord(at + 1) || onlyThisToLineEnd(c)
            '`', '~' -> at + 2 < text.length && text[at + 1] == c && text[at + 2] == c
            in '0'..'9' -> {
                var i = at
                while (i < text.length && text[i] in '0'..'9') i++
                i - at <= 9 && i < text.length && (text[i] == '.' || text[i] == ')') && endsWord(i + 1)
            }
            '<' -> at + 1 < text.length && (text[at + 1].isLetter() || text[at + 1] == '/' || text[at + 1] == '!' || text[at + 1] == '?')
            else -> false
        }
    }

    private fun isBareAddressIn(text: CharSequence, span: MarkupStyleRange): Boolean =
        MarkdownSerializer.isAddressByItsText(span, text)

    /**
     * False for a link the file wrote with brackets, `[text](address)`. Such a link keeps
     * its address when its text changes, also when the two happen to be equal. An address
     * with nothing around it, or in angle brackets, is a link because of its text.
     */
    private fun isWrittenBare(span: MarkupStyleRange): Boolean = span.origin.let { it == null || it.open == "<" }

    /**
     * The raw blocks of [spans] as start and end pairs in the text after a change of
     * [lengthDifference] characters at [changeStart].
     */
    private fun rawStretchesAfterChange(
        spans: List<MarkupStyleRange>,
        changeStart: Int,
        lengthDifference: Int,
        newLength: Int,
    ): IntArray {
        var stretches: MutableList<Int>? = null
        for (span in spans) {
            if (span.style !is MarkupStyle.Passthrough) continue
            fun moved(place: Int) =
                (if (place <= changeStart) place else maxOf(changeStart, place + lengthDifference)).coerceIn(0, newLength)
            val start = moved(span.start)
            val end = moved(span.end)
            if (start >= end) continue
            val list = stretches ?: mutableListOf<Int>().also { stretches = it }
            list.add(start)
            list.add(end)
        }
        val found = stretches ?: return NO_STRETCHES
        // Pairs in rising order, joined where they touch or overlap.
        val order = (0 until found.size / 2).sortedBy { found[it * 2] }
        val joined = ArrayList<Int>(found.size)
        for (index in order) {
            val start = found[index * 2]
            val end = found[index * 2 + 1]
            if (joined.isNotEmpty() && start <= joined[joined.size - 1]) {
                if (end > joined[joined.size - 1]) joined[joined.size - 1] = end
            } else {
                joined.add(start)
                joined.add(end)
            }
        }
        return joined.toIntArray()
    }

    /** Brings the ledger up to date with the text, marking what changed since it last was. */
    private fun syncLedger() {
        ledger = ledger.synced(textFieldState.text)
    }

    /** The ledger, up to date, for tests. */
    internal fun ledgerForTest(): BlockLedger {
        syncLedger()
        return ledger
    }

    // -------------------------------------------------------------------------
    // Selection
    // -------------------------------------------------------------------------

    /**
     * Notifies the state that the text field's selection has changed.
     *
     * [com.denser.hyphen.ui.HyphenBasicTextEditor] calls this automatically via a `LaunchedEffect`. Non-collapsed
     * selections are remembered so that toolbar operations (which cause the field to lose
     * focus) still act on the correct range. Collapsed cursor movements clear the remembered
     * selection so stale ranges do not persist across unrelated actions.
     *
     * @param newSelection The latest selection reported by the text field.
     */
    fun updateSelection(newSelection: TextRange) {
        selectionManager.onSelectionChanged(newSelection)
        
        val trigger = activeTrigger
        if (trigger != null && isFocused) {
            val cursor = newSelection.start
            val maxQueryLength = trigger.config.trigger.length + trigger.query.length + 1
            if (cursor < trigger.startIndex || cursor > trigger.startIndex + maxQueryLength) {
                updateActiveTrigger(null)
            }
        }

        if (newSelection.collapsed) {
            val cursor = newSelection.start
            val mention = _spans.find { it.style is MarkupStyle.Mention && it.style.id.isNotEmpty() && cursor > it.start && cursor < it.end }
            if (mention != null) {
                val snapTarget = if (lastCursorPosition >= mention.end) {
                    mention.start
                } else if (lastCursorPosition <= mention.start) {
                    mention.end
                } else {
                    if (cursor - mention.start < mention.end - cursor) mention.start else mention.end
                }

                textFieldState.edit {
                    selection = TextRange(snapTarget)
                }
                lastCursorPosition = snapTarget
                return
            }
        } else {
            val selMin = minOf(newSelection.start, newSelection.end)
            val selMax = maxOf(newSelection.start, newSelection.end)

            var expandedMin = selMin
            var expandedMax = selMax

            _spans.filter { it.style is MarkupStyle.Mention && it.style.id.isNotEmpty() }.forEach { mention ->
                if (expandedMin > mention.start && expandedMin < mention.end) {
                    expandedMin = mention.start
                }
                if (expandedMax > mention.start && expandedMax < mention.end) {
                    expandedMax = mention.end
                }
            }

            if (expandedMin != selMin || expandedMax != selMax) {
                val finalSel = if (newSelection.start <= newSelection.end) {
                    TextRange(expandedMin, expandedMax)
                } else {
                    TextRange(expandedMax, expandedMin)
                }
                textFieldState.edit {
                    selection = TextRange(finalSel.start.coerceIn(0, length), finalSel.end.coerceIn(0, length))
                }
                return
            }
        }

        lastCursorPosition = newSelection.start
    }

    private fun resolvedSelection(): Pair<Int, Int> =
        selectionManager.resolve(selection, textFieldState.text.length)

    // -------------------------------------------------------------------------
    // Input processing
    // -------------------------------------------------------------------------

    /**
     * Processes a raw text change from the input pipeline and keeps spans, cursor position,
     * and undo history consistent.
     *
     * Called from the `inputTransformation` of [com.denser.hyphen.ui.HyphenBasicTextEditor] on every keystroke,
     * paste, or programmatic edit. Responsibilities:
     * - Detects completed Markdown syntax and converts it to spans via [MarkdownProcessor].
     * - Shifts existing spans to account for insertions and deletions.
     * - Applies or suppresses styles for newly inserted characters based on [pendingOverrides].
     * - Saves undo snapshots at word boundaries, after pastes, and after Markdown conversions.
     *
     * Direct callers outside of the editor input pipeline do not normally need to invoke this.
     *
     * @param buffer The mutable buffer provided by the input transformation, representing
     *   the text state after the user's latest edit.
     */
    @OptIn(ExperimentalFoundationApi::class)
    fun processInput(buffer: TextFieldBuffer) {
        if (isUndoingOrRedoing) return

        // The text as the last change left it: whatever that change touched is marked now,
        // before this one adds to it, so that each change marks only its own blocks.
        syncLedger()

        val previousText: CharSequence = textFieldState.text
        var newText: CharSequence = buffer.asCharSequence()

        var rawLengthDifference = newText.length - previousText.length
        var cursorPosition = buffer.selection.start
        var changeOrigin = SpanManager.resolveChangeOrigin(
            cursorPosition,
            rawLengthDifference,
            previousText.length
        )

        val isNewlineInsertion = if (rawLengthDifference > 0) {
            val start = (cursorPosition - rawLengthDifference).coerceAtLeast(0)
            containsChar(newText, '\n', start, cursorPosition.coerceAtMost(newText.length))
        } else false

        val insertedChar = if (rawLengthDifference == 1 && cursorPosition > 0) newText[cursorPosition - 1] else null
        val isLikelyComposing = insertedChar != null && insertedChar.code > 0x7F

        // A space at the end of a line is shown as a non-breaking space so that it takes up
        // room when the line wraps. That is done where the text is drawn (VisualTransform):
        // the text itself keeps the space, and a non-breaking space in it is the file's own.
        var modified = false
        val savedSelection = buffer.selection

        if (buffer.asCharSequence().indexOf('\r') != -1) {
            val withReturns = buffer.asCharSequence().toString()
            val cleanedText = normalizeLineEndings(withReturns)
            buffer.replace(0, buffer.length, cleanedText)
            // The caret stays after the same character: every pair of a carriage return
            // and a line feed before it is one character now.
            buffer.selection = TextRange(
                offsetWithoutReturns(withReturns, savedSelection.start).coerceIn(0, buffer.length),
                offsetWithoutReturns(withReturns, savedSelection.end).coerceIn(0, buffer.length),
            )
            modified = true
        }

        if (modified) {
            newText = buffer.asCharSequence()
            rawLengthDifference = newText.length - previousText.length
            cursorPosition = buffer.selection.start
            changeOrigin = SpanManager.resolveChangeOrigin(
                cursorPosition,
                rawLengthDifference,
                previousText.length
            )
        }

        if (rawLengthDifference < 0 && !charsEqual(previousText, newText)) {
            val deleteStart = changeOrigin
            val deleteEnd = changeOrigin - rawLengthDifference

            var modifiedMention: MarkupStyleRange? = null
            for (i in _spans.indices) {
                val span = _spans[i]
                val style = span.style
                if (style is MarkupStyle.Mention && style.id.isNotEmpty()) {
                    if (deleteStart <= span.start && deleteEnd >= span.end) continue
                    if (deleteStart < span.end && deleteEnd > span.start) {
                        modifiedMention = span
                        break
                    }
                }
            }
            if (modifiedMention != null && !isLikelyComposing) {
                val effectiveStart = minOf(deleteStart, modifiedMention.start)
                val effectiveEnd = maxOf(deleteEnd, modifiedMention.end)
                buffer.revertAllChanges()
                buffer.replace(effectiveStart, effectiveEnd, "")
                buffer.selection = TextRange(effectiveStart)

                newText = buffer.asCharSequence()
                rawLengthDifference = newText.length - previousText.length
                cursorPosition = buffer.selection.start
                changeOrigin = SpanManager.resolveChangeOrigin(
                    cursorPosition,
                    rawLengthDifference,
                    previousText.length
                )
            }
        }

        if (charsEqual(previousText, newText)) {
            if (selection != buffer.selection && isFocused) {
                clearPendingOverrides()
            }
            return
        }

        _cachedMarkdown = null

        val isPasting = rawLengthDifference > 1 || rawLengthDifference < -1 ||
            isNotAtTheCaret(previousText, newText, cursorPosition, rawLengthDifference)
        val isWordBoundary = isNewlineInsertion || when {
            rawLengthDifference > 0 -> {
                val editStart = (cursorPosition - rawLengthDifference).coerceAtLeast(0)
                val editEnd = cursorPosition.coerceIn(editStart, newText.length)
                (editStart until editEnd).any { newText[it].isWhitespace() || newText[it] == '\u00A0' }
            }
            rawLengthDifference < 0 -> {
                val deleteEnd = (changeOrigin - rawLengthDifference).coerceAtMost(previousText.length)
                (changeOrigin until deleteEnd).any {
                    val ch = previousText[it]
                    ch.isWhitespace() || ch == '\u00A0' || ch == '\n'
                }
            }
            else -> newText.getOrNull(cursorPosition - 1)?.let {
                it.isWhitespace() || it == '\u00A0' || it == '\n'
            } == true
        }

        val isFirstChange = if (historyEnabled) !canUndo else !hasEmittedCheckpoint
        saveSnapshot(force = isFirstChange || isPasting || isWordBoundary)

        val deletedNewlines = when {
            !selection.collapsed -> {
                val selStart = minOf(selection.start, selection.end).coerceIn(0, previousText.length)
                val selEnd = maxOf(selection.start, selection.end).coerceIn(selStart, previousText.length)
                containsChar(previousText, '\n', selStart, selEnd)
            }
            rawLengthDifference < 0 -> {
                val deleteEnd = (changeOrigin - rawLengthDifference).coerceAtMost(previousText.length)
                containsChar(previousText, '\n', changeOrigin, deleteEnd)
            }
            else -> false
        }

        updateActiveTrigger(buffer, changeOrigin, rawLengthDifference)

        var safeSpans = _spans.toList()
        if (rawLengthDifference < 0) {
            val deleteEnd = changeOrigin - rawLengthDifference
            safeSpans = safeSpans.filterNot { span ->
                span.start >= changeOrigin && span.end <= deleteEnd
            }
        }

        safeSpans = dropEditedBareLinks(safeSpans, previousText, newText)

        if (!isPasting) {
            val editEndPrev = if (rawLengthDifference < 0) changeOrigin - rawLengthDifference else changeOrigin
            val fenceIdx = safeSpans.indexOfFirst { span ->
                span.style is MarkupStyle.Passthrough &&
                    span.start <= editEndPrev &&
                    span.end >= changeOrigin &&
                    SmartParseRange.isEditStrictlyInsideCodeFenceBody(
                        span = span,
                        previousText = previousText,
                        newText = newText,
                        changeOrigin = changeOrigin,
                        rawLengthDifference = rawLengthDifference,
                    )
            }
            if (fenceIdx != -1) {
                val fence = safeSpans[fenceIdx]
                val shifted = SpanManager.shiftSpans(safeSpans, changeOrigin, rawLengthDifference)
                val updatedFenceEnd = fence.end + rawLengthDifference
                val updatedRaw = newText.substring(fence.start, updatedFenceEnd.coerceIn(fence.start, newText.length))
                val updatedSpans = shifted.map { span ->
                    if (span.style is MarkupStyle.Passthrough && span.start == fence.start) {
                        span.copy(style = MarkupStyle.Passthrough(updatedRaw), end = updatedFenceEnd)
                    } else span
                }
                replaceSpans(updatedSpans)
                return
            }
        }


        if (isNewlineInsertion) {
            pendingOverrides = pendingOverrides.filterKeys { it !in StyleSets.allHeadings }
        }

        val activeInlineStyles = collectActiveInlineStyles(isNewlineInsertion)

        val parseRange: IntRange? = SmartParseRange.compute(
            previousText = previousText,
            newText = newText,
            changeOrigin = changeOrigin,
            cursorPosition = cursorPosition,
            rawLengthDifference = rawLengthDifference,
            isPasting = isPasting,
            isNewlineInsertion = isNewlineInsertion,
            deletedNewlines = deletedNewlines,
            safeSpans = safeSpans,
        )

        val otherLineBlockSpans = parseRange?.let { range ->
            val rangeEnd = if (range.isEmpty()) range.first else range.last + 1
            safeSpans.filter { span ->
                BlockStyleManager.isBlockStyle(span.style) && (span.end <= range.first || span.start >= rangeEnd)
            }
        }.orEmpty()

        // Only the styles near the text that is read again can shield any of it.
        val nearRange = if (parseRange == null) {
            safeSpans
        } else {
            val slack = kotlin.math.abs(rawLengthDifference) + 1
            val from = parseRange.first - slack
            val to = (if (parseRange.isEmpty()) parseRange.first else parseRange.last + 1) + slack
            safeSpans.filter { it.end >= from && it.start <= to }
        }
        val shield = if (nearRange.isEmpty()) {
            MarkdownProcessor.Escapes.None
        } else {
            shieldFor(shiftedForShield(nearRange, changeOrigin, rawLengthDifference, activeInlineStyles, newText), newText)
        }
        // Text that was in a raw block is source: if this edit lets it out, a backslash
        // in it is an escape, as it would be in the file.
        val wasRaw = rawStretchesAfterChange(safeSpans, changeOrigin, rawLengthDifference, newText.length)
        val markdownResult = readMarkdown {
            MarkdownProcessor.processIncremental(
                newText, cursorPosition, triggerConfigs, parseRange, shield.readingSource(wasRaw).ofThisText(),
            )
        }
        var updatedSpans: List<MarkupStyleRange>
        var newRawBlocks: List<MarkupStyleRange> = emptyList()
        // Where typed markers were taken out of the text, in the text without them.
        var markersTakenAt: IntArray? = null

        if (markdownResult != null) {
            val rangeEnd = if (parseRange != null) {
                if (parseRange.isEmpty()) parseRange.first else parseRange.last + 1
            } else 0
            val cleanLen = markdownResult.cleanLength

            val baseSpansForMerge: List<MarkupStyleRange> = safeSpans.filterNot { span ->
                BlockStyleManager.isBlockStyle(span.style) ||
                    (span.style is MarkupStyle.Passthrough &&
                        (parseRange == null || (span.end > parseRange.first && span.start < rangeEnd)))
            }

            var shiftedToNewText = SpanManager.shiftSpans(baseSpansForMerge, changeOrigin, rawLengthDifference)
            if (rawLengthDifference > 0) {
                val insertEnd = changeOrigin + rawLengthDifference
                shiftedToNewText = SpanManager.applyTypingOverrides(
                    shiftedToNewText,
                    activeInlineStyles,
                    changeOrigin,
                    insertEnd,
                )
            }

            var baseSpans = if (markdownResult.rawDeletions.isNotEmpty()) {
                val deletionMapper = MarkdownProcessor.DeletionMapper(markdownResult.rawDeletions)
                markersTakenAt = IntArray(markdownResult.rawDeletions.size) {
                    deletionMapper.map(markdownResult.rawDeletions[it].first, cleanLen)
                }
                shiftedToNewText.mapNotNull { span ->
                    val mappedStart = deletionMapper.map(span.start, cleanLen)
                    val mappedEnd = deletionMapper.map(span.end, cleanLen)
                    if (mappedStart < mappedEnd) span.copy(start = mappedStart, end = mappedEnd) else null
                }
            } else {
                val parseDelta = cleanLen - newText.length
                val shiftPoint = if (parseRange != null) rangeEnd else changeOrigin
                SpanManager.shiftSpans(shiftedToNewText, shiftPoint, parseDelta)
            }

            val suppressingRanges = markdownResult.newSpans.filter { it.style is MarkupStyle.InlineCode }
            if (suppressingRanges.isNotEmpty()) {
                baseSpans = SmartParseRange.suppressInlineStylesInRanges(baseSpans, suppressingRanges)
            }
            // A style the typed text got from a pending toggle does not go into raw text.
            // Styles that were there before and are now under a raw block are dealt with
            // at the end: their markers are written into the text.
            val rawRanges = markdownResult.newSpans.filter { it.style is MarkupStyle.Passthrough }
            if (rawLengthDifference > 0 && rawRanges.isNotEmpty()) {
                val mapper = if (markdownResult.rawDeletions.isNotEmpty()) {
                    MarkdownProcessor.DeletionMapper(markdownResult.rawDeletions)
                } else null
                val typedStart = mapper?.map(changeOrigin, cleanLen) ?: changeOrigin
                val typedEnd = mapper?.map(changeOrigin + rawLengthDifference, cleanLen) ?: (changeOrigin + rawLengthDifference)
                baseSpans = baseSpans.filterNot { span ->
                    hasMarkers(span.style) && span.start >= typedStart && span.end <= typedEnd &&
                        rawRanges.any { raw -> span.start >= raw.start && span.end <= raw.end }
                }
            }
            newRawBlocks = rawRanges

            val inlineBaseSpans = baseSpans.filterNot { BlockStyleManager.isBlockStyle(it.style) }

            val completedMentions = inlineBaseSpans.filter { it.style is MarkupStyle.Mention && it.style.id.isNotEmpty() }

            val filteredNewSpans = markdownResult.newSpans.filterNot { parsedSpan ->
                parsedSpan.style is MarkupStyle.Mention && completedMentions.any { completed ->
                    parsedSpan.start < completed.end && completed.start < parsedSpan.end
                }
            }

            if (markdownResult.rawDeletions.isNotEmpty() ||
                !sliceEquals(buffer.asCharSequence(), markdownResult.replaceStart, markdownResult.replaceEnd, markdownResult.replacementText)
            ) {
                buffer.replace(markdownResult.replaceStart, markdownResult.replaceEnd, markdownResult.replacementText)
            }
            val clampedCursor = markdownResult.newCursorPosition.coerceIn(0, buffer.length)
            if (!buffer.selection.collapsed || buffer.selection.start != clampedCursor) {
                buffer.selection = TextRange(clampedCursor)
            }
            val patchedText = buffer.asCharSequence()

            var finalSpans: List<MarkupStyleRange>
            var updatedTriggerState: TriggerState? = null
            activeTrigger?.let { trigger ->
                val cleanLengthDifference = cleanLen - newText.length
                val shiftedStart = if (trigger.startIndex >= changeOrigin) {
                    trigger.startIndex + cleanLengthDifference
                } else trigger.startIndex

                val safeStart = shiftedStart.coerceIn(0, patchedText.length)
                val safeEnd = markdownResult.newCursorPosition.coerceIn(safeStart, patchedText.length)

                val cleanedBaseSpans = inlineBaseSpans.filterNot { it.style is MarkupStyle.Mention && it.style.id.isEmpty() }

                val parsedMentionAtTrigger = markdownResult.newSpans.any {
                    it.style is MarkupStyle.Mention && it.start == safeStart
                }

                if (parsedMentionAtTrigger) {
                    finalSpans = SpanManager.mergeSpans(cleanedBaseSpans, filteredNewSpans, patchedText)
                } else {
                    val triggerText = patchedText.substring(safeStart, safeEnd)
                    val triggerSpan = MarkupStyleRange(
                        style = MarkupStyle.Mention(
                            display = triggerText,
                            scheme = trigger.config.scheme,
                            id = ""
                        ),
                        start = safeStart,
                        end = safeEnd
                    )
                    updatedTriggerState = trigger.copy(
                        startIndex = safeStart,
                        query = triggerText.removePrefix(trigger.config.trigger)
                    )
                    finalSpans = SpanManager.mergeSpans(cleanedBaseSpans, filteredNewSpans + triggerSpan, patchedText).distinct()
                }
            } ?: run {
                val cleanedBaseSpans = inlineBaseSpans.filterNot { it.style is MarkupStyle.Mention && it.style.id.isEmpty() }
                finalSpans = SpanManager.mergeSpans(cleanedBaseSpans, filteredNewSpans, patchedText)
            }

            if (activeTrigger != null) {
                if (updatedTriggerState != null) {
                    activeTrigger = updatedTriggerState
                } else {
                    updateActiveTrigger(null)
                }
            }

            updatedSpans = finalSpans

            val stylesJustClosed = markdownResult.explicitlyClosedStyles

            if (stylesJustClosed.isNotEmpty()) {
                pendingOverrides = pendingOverrides.toMutableMap().apply {
                    stylesJustClosed.forEach { put(it, false) }
                }
            }
        } else {
            // The re-read found no Markdown in its range, so nothing in that range is a raw
            // block any more. A raw block kept here would go on saving the text it held
            // before this edit, in place of the text now on screen.
            val rereadStart = parseRange?.first ?: 0
            val rereadEnd = when {
                parseRange == null -> newText.length
                parseRange.isEmpty() -> parseRange.first
                else -> parseRange.last + 1
            }
            var shifted = SpanManager.shiftSpans(safeSpans, changeOrigin, rawLengthDifference)
            shifted = shifted.filterNot { span ->
                BlockStyleManager.isBlockStyle(span.style) ||
                    (span.style is MarkupStyle.Passthrough &&
                        (parseRange == null || (span.end > rereadStart && span.start < rereadEnd)))
            }

            if (rawLengthDifference > 0) {
                val insertEnd = changeOrigin + rawLengthDifference
                updatedSpans = SpanManager.applyTypingOverrides(
                    shifted,
                    activeInlineStyles,
                    changeOrigin,
                    insertEnd
                )
            } else {
                updatedSpans = shifted
            }

            val inlineShifted = updatedSpans.filterNot { BlockStyleManager.isBlockStyle(it.style) }

            activeTrigger?.let { trigger ->
                val safeStart = trigger.startIndex.coerceIn(0, newText.length)
                val safeEnd = cursorPosition.coerceIn(safeStart, newText.length)
                val triggerSpan = MarkupStyleRange(
                    style = MarkupStyle.Mention(
                        display = newText.substring(safeStart, safeEnd),
                        scheme = trigger.config.scheme,
                        id = ""
                    ),
                    start = safeStart,
                    end = safeEnd
                )

                val cleanedShifted = inlineShifted.filterNot { 
                    it.style is MarkupStyle.Mention && (it.start == trigger.startIndex || it.style.id.isEmpty())
                }
                updatedSpans = (cleanedShifted + triggerSpan).distinct()
            } ?: run {
                updatedSpans = inlineShifted.filterNot { 
                    it.style is MarkupStyle.Mention && it.style.id.isEmpty()
                }
            }
        }

        val lengthChange = buffer.length - previousText.length
        updatedSpans += otherLineBlockSpans.map { span ->
            if (span.start < changeOrigin) span else span.copy(start = span.start + lengthChange, end = span.end + lengthChange)
        }

        val bufferStr = buffer.asCharSequence()
        val finalSpans = updatedSpans.mapNotNull { span ->
            val isHeading = span.style in StyleSets.allHeadings

            if (isHeading) {
                if (span.start >= span.end) return@mapNotNull null

                val safeStart = span.start.coerceIn(0, bufferStr.length)

                val lineStart = BlockStyleManager.lineStartAt(bufferStr, safeStart)
                val headingStart = headingStartOfLine(bufferStr, lineStart, updatedSpans)

                // A heading whose line was joined onto the end of another is no heading
                // any more. One in a list item starts after the item's marker and stays.
                if (deletedNewlines && safeStart > headingStart) {
                    return@mapNotNull null
                }

                val nextNewline = bufferStr.indexOf('\n', lineStart)
                val lineEnd = if (nextNewline == -1) buffer.length else nextNewline

                if (headingStart >= lineEnd) return@mapNotNull null

                span.copy(start = headingStart, end = lineEnd)
            } else {
                span
            }
        }

        // What was read again: the lines of the change, or everything.
        val rereadFrom = if (parseRange == null) 0 else minOf(parseRange.first, changeOrigin, buffer.selection.start)
        val rereadTo = if (parseRange == null) bufferStr.length else maxOf(parseRange.last + 1, changeOrigin, buffer.selection.start)
        val settled = withAddressesAsAFileHasThem(
            withoutRawAcrossHeadingEdges(SpanManager.consolidateSpans(finalSpans), bufferStr),
            bufferStr,
            rereadFrom.coerceIn(0, bufferStr.length),
            rereadTo.coerceIn(0, bufferStr.length),
            alsoAt = markersTakenAt,
        )
        replaceSpans(if (newRawBlocks.isEmpty()) settled else writeSwallowedStylesAsSource(buffer, settled, newRawBlocks))
    }

    /**
     * [spans] with the addresses next to the edge of a style as a file has them, in the
     * paragraphs from [from] to [to].
     *
     * The editor finds addresses by reading its own text, and that text has no markers.
     * In the file `x**a@b.co**` the address is `a@b.co`; in the text `xa@b.co` it is all
     * seven characters. In `x**https://a.co**` the address is a link, and in the text
     * `xhttps://a.co` there is none. So a paragraph in which a word with an address in it
     * is cut by the edge of a style is written as it would be saved and read the way a
     * file is, and the links that are links by their text are taken from that reading.
     *
     * @param everyParagraph Read every paragraph that may hold an address, not only those
     * where a style cuts one. Taking a style off leaves no edge behind to find.
     * @param alsoAt Places to look at besides the edges of styles: where typed markers were
     * taken out of the text. `www.a*i*.co` typed inside italic text is read as the address
     * `www.a` while its stars are there, and leaves no edge once they are gone.
     */
    private fun withAddressesAsAFileHasThem(
        spans: List<MarkupStyleRange>,
        text: CharSequence,
        from: Int,
        to: Int,
        everyParagraph: Boolean = false,
        alsoAt: IntArray? = null,
    ): List<MarkupStyleRange> {
        if (everyParagraph) {
            val current = text.toString()
            var result = spans
            var at = from
            while (true) {
                val (start, end) = paragraphAround(current, at, at)
                result = withAddressesAsAFileHasThemIn(result, current, start, end)
                if (end >= to) break
                at = maxOf(at, end) + 1
            }
            return result
        }

        // Most keys are typed where no style cuts an address, so each edge is looked at
        // before anything is copied or written.
        var current: String? = null
        var result = spans
        var doneFrom = -1
        var doneTo = -1
        fun look(span: MarkupStyleRange?, edge: Int) {
            if (edge < from || edge > to || (edge in doneFrom..doneTo)) return
            if (span != null && !hasMarkers(span.style)) return
            if (!cutsAWordWithAnAddress(text, edge) || (span != null && isBareAddressIn(text, span))) return
            val whole = current ?: text.toString().also { current = it }
            val (start, end) = paragraphAround(whole, edge, edge)
            result = withAddressesAsAFileHasThemIn(result, whole, start, end)
            // Edges come in no order, but those of one paragraph mostly come together.
            doneFrom = start
            doneTo = end
        }
        for (span in spans) {
            look(span, span.start)
            look(span, span.end)
        }
        if (alsoAt != null) for (place in alsoAt) look(null, place)
        return result
    }

    private fun withAddressesAsAFileHasThemIn(
        spans: List<MarkupStyleRange>,
        current: String,
        start: Int,
        end: Int,
    ): List<MarkupStyleRange> {
        // Front matter is raw, and read as such only at the start of the note.
        val start = maxOf(start, frontMatterIn(spans))
        if (start >= end || !mayHoldAnAddress(current, start, end)) return spans
        val inside = spansInside(spans, start, end) ?: return spans
        val run = current.substring(start, end)

        val (byText, others) = inside.partition { it.origin == null && isBareAddressIn(run, it) }
        val links = others.filter { it.style is MarkupStyle.Link }
        // Which markers the paragraph is saved with depends on what reads back, and what
        // reads back depends on the markers. The first way of writing it that reads back
        // as its text and styles, with whatever addresses are links in that reading, says
        // which addresses are links.
        for (written in writings(run, others)) {
            val read = try {
                readFile(written)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                continue
            }
            if ((read?.cleanText ?: written) != run) continue
            val readSpans = if (read == null) emptyList() else SpanManager.consolidateSpans(read.newSpans)
            val found = readSpans.filter { link ->
                link.origin == null && isBareAddressIn(run, link) && links.none { it.start < link.end && it.end > link.start }
            }
            if (comparableSpans(readSpans, run) != comparableSpans(others + found, run)) continue
            if (found.size == byText.size && found.containsAll(byText)) return spans
            val kept = spans.filterNot { span ->
                span.start >= start && span.end <= end && span.origin == null && isBareAddressIn(current, span)
            }
            return kept + found.map { it.copy(start = start + it.start, end = start + it.end) }
        }
        // No way of writing it reads back: left as it is, for the save check to report.
        return spans
    }

    /** The ways an edited block may be written, in the order [writeRun] tries them. */
    private fun writings(text: String, spans: List<MarkupStyleRange>): Sequence<String> = sequence {
        val serializer = MarkdownSerializer
        if (spans.any { it.origin != null }) {
            yield(serializer.serialize(text, spans, MarkdownSerializer.Markers.AsWritten, MarkdownSerializer.Placement.AsStyled))
        }
        yield(serializer.serialize(text, spans, MarkdownSerializer.Markers.Checked, MarkdownSerializer.Placement.AsStyled))
        yield(serializer.serialize(text, spans, MarkdownSerializer.Markers.Checked))
        yield(serializer.serialize(text, spans, MarkdownSerializer.Markers.Own))
        yield(serializer.serialize(text, spans, MarkdownSerializer.Markers.Checked, MarkdownSerializer.Placement.EveryLine))
    }

    /** Every address has one of these in it: a scheme, `www.` or an `@`. */
    private fun mayHoldAnAddress(text: CharSequence, start: Int, end: Int): Boolean {
        for (i in start until end) {
            when (text[i]) {
                '@' -> return true
                ':' -> if (i + 2 < end && text[i + 1] == '/' && text[i + 2] == '/') return true
                'w', 'W' -> if (i + 3 < end && text[i + 3] == '.' && (text[i + 1] == 'w' || text[i + 1] == 'W') &&
                    (text[i + 2] == 'w' || text[i + 2] == 'W')
                ) {
                    return true
                }
            }
        }
        return false
    }

    /**
     * True when [edge], where a style starts or ends, stands inside a word of [text] that
     * may hold an address: the marker written there changes what a file reads around it.
     */
    private fun cutsAWordWithAnAddress(text: CharSequence, edge: Int): Boolean {
        if (edge <= 0 || edge >= text.length || text[edge - 1].isWhitespace() || text[edge].isWhitespace()) return false
        var wordStart = edge
        while (wordStart > 0 && !text[wordStart - 1].isWhitespace()) wordStart--
        var wordEnd = edge
        while (wordEnd < text.length && !text[wordEnd].isWhitespace()) wordEnd++
        return mayHoldAnAddress(text, wordStart, wordEnd)
    }

    /**
     * [spans] moved for a change of [lengthDifference] characters at [changeStart] that
     * led to [newText], as they are needed to work out which characters are shielded.
     *
     * Moving alone stretches a style that began at [changeStart] back over the text put in
     * there. That text only gets the styles that are [active] at the caret, and the styles
     * are set that way further down; the shield has to go by the same styles. Otherwise
     * three backticks pasted above bold text count as the start of the bold text, where a
     * marker is only text, and the fence is not read.
     *
     * A heading is its whole line, so text put in at its start is part of it. Only whole
     * lines put in before it are not: the heading begins after the last line end put in.
     */
    private fun shiftedForShield(
        spans: List<MarkupStyleRange>,
        changeStart: Int,
        lengthDifference: Int,
        active: List<MarkupStyle>,
        newText: CharSequence,
    ): List<MarkupStyleRange> {
        val shifted = SpanManager.shiftSpans(spans, changeStart, lengthDifference)
        if (lengthDifference <= 0) return shifted
        val insertEnd = changeStart + lengthDifference
        val (headings, others) = shifted.partition { it.style in StyleSets.allHeadings }
        var lastBreak = insertEnd - 1
        while (lastBreak >= changeStart && newText[lastBreak] != '\n') lastBreak--
        val placedHeadings = if (lastBreak < changeStart) {
            headings
        } else {
            headings.mapNotNull { heading ->
                when {
                    heading.start != changeStart || heading.end <= insertEnd -> heading
                    lastBreak + 1 < heading.end -> heading.copy(start = lastBreak + 1)
                    else -> null
                }
            }
        }
        val activeInline = active.filter { it !in StyleSets.allHeadings }
        return SpanManager.applyTypingOverrides(others, activeInline, changeStart, insertEnd) + placedHeadings
    }

    /**
     * [spans] without the raw stretches that cross a line end and take in only a part of a
     * heading.
     *
     * A heading is one line and nothing reaches out of it. Its `#` is not in the text, so
     * when the text is read again a heading looks like a line of the paragraph around it,
     * and source that Enter cut in two, `[^` at the end of one line and `1]` on the next,
     * can be read as one raw stretch across both. In the file the two lines are blocks of
     * their own. A code fence typed above a heading takes in the whole of it and stays,
     * and so does a comment: `%%` and the next `%%` are one, whatever lies between them.
     */
    private fun withoutRawAcrossHeadingEdges(spans: List<MarkupStyleRange>, text: CharSequence): List<MarkupStyleRange> {
        val headings = spans.filter { it.style in StyleSets.allHeadings }
        if (headings.isEmpty()) return spans
        return spans.filterNot { raw ->
            raw.style is MarkupStyle.Passthrough && raw.end <= text.length &&
                // A comment is found before the blocks are, and goes across them.
                !RawRegions.isComment(raw.style.rawMarkdown) &&
                // A line end as the last character is the end of the block, not a crossing.
                containsChar(text, '\n', raw.start, raw.end - 1) &&
                headings.any { it.start < raw.end && it.end > raw.start && (it.start < raw.start || it.end > raw.end) }
        }
    }

    /**
     * Where a heading starts on the line at [lineStart]. A list item can hold a heading,
     * `- ## item`, and there the heading starts after the item's marker: written before
     * it, `## - item`, the line is a heading and no list item at all. A quote can hold one
     * too, `> ## title`, after the quote's markers, and so can a list item in a quote.
     */
    private fun headingStartOfLine(text: CharSequence, lineStart: Int, spans: List<MarkupStyleRange>): Int {
        val contentStart = MarkdownSerializer.contentStartOfLine(text, lineStart)
        if (contentStart == lineStart) return lineStart
        val afterQuote = afterQuoteMarkers(text, lineStart, spans)
        var item = afterQuote
        while (item < text.length && (text[item] == ' ' || text[item] == '\t')) item++
        return if (isListItemAt(item, lineStart, spans)) contentStart else afterQuote
    }

    /**
     * Where the line at [lineStart] goes on after its quote markers, when it is drawn as
     * a quote; [lineStart] itself when it is not.
     */
    private fun afterQuoteMarkers(text: CharSequence, lineStart: Int, spans: List<MarkupStyleRange>): Int {
        val quoted = spans.any { it.style is MarkupStyle.Blockquote && it.start <= lineStart && it.end > lineStart }
        if (!quoted) return lineStart
        return lineStart + BlockStyleManager.quoteLeadLength(text, lineStart, BlockStyleManager.lineEndAt(text, lineStart))
    }

    /**
     * True when the list marker at [item], the first character after the indent of the
     * line at [lineStart], is a marker for real: a list style of that line covers it. A
     * list style left further along the line by an edit that joined two lines is none.
     */
    private fun isListItemAt(item: Int, lineStart: Int, spans: List<MarkupStyleRange>): Boolean =
        spans.any { isListStyle(it.style) && it.start >= lineStart && it.start <= item && it.end > item }

    private fun isListStyle(style: MarkupStyle): Boolean =
        style is MarkupStyle.BulletList || style is MarkupStyle.OrderedList ||
            style is MarkupStyle.CheckboxChecked || style is MarkupStyle.CheckboxUnchecked

    /** True for a link whose text is its own address, which needs no markers to be a link. */
    private fun isBareAddress(span: MarkupStyleRange): Boolean = isBareAddressIn(textFieldState.text, span)

    /** True for a style that is written with markers of its own around or before its text. */
    private fun hasMarkers(style: MarkupStyle): Boolean =
        style !is MarkupStyle.Passthrough && !BlockStyleManager.isBlockStyle(style) &&
            !(style is MarkupStyle.Mention && style.id.isEmpty())

    /**
     * Turns the styled text that an edit put under a raw block into its source.
     *
     * A raw block shows source. When typing three backticks opens a code fence, everything
     * below it is inside the fence until the fence is closed, and in the file that text
     * still has its markers: `**bold**`, `[link](address)`, `# Heading`. So the markers of
     * every style now under one of [rawBlocks] are written into the text, and the styles
     * are taken off. The file below the edit is then what it was, and when the fence is
     * closed or removed the text is read again and the styles come back.
     *
     * A style that reaches around a raw stretch inside one line (bold around an image)
     * stays as it is.
     *
     * @return [spans] for the text as it is now in [buffer].
     */
    private fun writeSwallowedStylesAsSource(
        buffer: TextFieldBuffer,
        spans: List<MarkupStyleRange>,
        rawBlocks: List<MarkupStyleRange>,
        passesLeft: Int = 2,
    ): List<MarkupStyleRange> {
        var current = spans
        // Where each block that had source written into it now starts and ends.
        var rewritten = emptyList<IntRange>()
        for (raw in rawBlocks.sortedByDescending { it.start }) {
            val block = current.firstOrNull { it == raw } ?: continue
            val text = buffer.asCharSequence()
            if (block.end > text.length) continue
            val insideALine = !containsChar(text, '\n', block.start, block.end)
            val isComment = RawRegions.isComment((block.style as MarkupStyle.Passthrough).rawMarkdown)
            val inner = current.filter { span ->
                span !== block && hasMarkers(span.style) && span.start < block.end && span.end > block.start &&
                    !(insideALine && span.start <= block.start && span.end >= block.end) &&
                    // The hashes of a heading stand where its line starts. A comment that
                    // starts on the line leaves them, and the heading, alone.
                    !(span.style in StyleSets.allHeadings && (span.start < block.start || (span.start == block.start && isComment)))
            }
            if (inner.isEmpty()) continue

            // Whole lines, from the first styled one to the last, and never past the block.
            val firstStyled = inner.minOf { it.start }.coerceAtLeast(block.start)
            val lastStyled = inner.maxOf { it.end }.coerceAtMost(block.end)
            val from = BlockStyleManager.lineStartAt(text, firstStyled).coerceAtLeast(block.start)
            val to = BlockStyleManager.lineEndAt(text, BlockStyleManager.lineStartAt(text, (lastStyled - 1).coerceAtLeast(from)))
                .coerceIn(lastStyled, block.end)
            val local = text.substring(from, to)
            val localSpans = inner.mapNotNull { span ->
                val start = span.start.coerceAtLeast(from) - from
                val end = span.end.coerceAtMost(to) - from
                if (start < end) span.copy(start = start, end = end) else null
            }
            val written = sourceOf(local, localSpans)
            val delta = written.markdown.length - local.length

            fun moved(place: Int): Int = when {
                place <= from -> place
                place >= to -> place + delta
                else -> from + written.placeOf(place - from)
            }

            val selection = buffer.selection
            buffer.replace(from, to, written.markdown)
            buffer.selection = TextRange(moved(selection.start), moved(selection.end))
            activeTrigger?.let { trigger -> activeTrigger = trigger.copy(startIndex = moved(trigger.startIndex)) }

            current = current.flatMap { span ->
                when {
                    span === block -> listOf(span.copy(end = span.end + delta))
                    // A heading is its whole line or nothing: once its hashes are text
                    // of the block, what is left of the line after the block is none.
                    inner.any { it === span } ->
                        if (span.style in StyleSets.allHeadings) {
                            emptyList()
                        } else {
                            SpanManager.subtractRange(span, block.start, block.end)
                                .map { it.copy(start = moved(it.start), end = moved(it.end)) }
                        }
                    else -> listOf(span.copy(start = moved(span.start), end = moved(span.end)))
                }
            }
            // Blocks are taken from the last to the first, so those already written lie
            // after this one and move by what it grew.
            rewritten = rewritten.map { (it.first + delta)..(it.last + delta) } + listOf(block.start..(block.end + delta))
        }
        if (rewritten.isEmpty()) return spans
        val written = SpanManager.refreshRawBlocks(current, buffer.asCharSequence())
        return readAgainIfABlockMoved(buffer, written, rewritten, passesLeft)
    }

    /**
     * Reads the text again when source written into a raw block changed where that block
     * ends, and takes the new reading over.
     *
     * Not everything a style is written with is on screen: the title of a link is not.
     * Written back under a comment opened above it, a title like `"see -->"` ends the
     * comment on its line, and a file holding that text opens with the lines after it read
     * as Markdown again. The other way round, a heading whose text is three backticks
     * closed a fence as long as its `#` was hidden, and no longer does once it is written.
     *
     * @param rewritten where each block that was written into starts and ends, as first..end.
     * @return [spans], or the styles of the new reading for the text now in [buffer].
     */
    private fun readAgainIfABlockMoved(
        buffer: TextFieldBuffer,
        spans: List<MarkupStyleRange>,
        rewritten: List<IntRange>,
        passesLeft: Int,
    ): List<MarkupStyleRange> {
        val text = buffer.asCharSequence().toString()
        val failureBefore = parseFailure
        val result = readMarkdown {
            MarkdownProcessor.process(text, buffer.selection.start, emptyList(), escapes = shieldFor(spans, text).ofThisText())
        }
        if (result == null) {
            // The reading failed: the styles stay as they were.
            if (parseFailure !== failureBefore) return spans
            // Nothing in the text reads as Markdown now, so no block is where it was. Three
            // backticks typed before the code `` a`b `` make five backticks followed by
            // text with a backtick in it, and that opens no fence.
            return SpanManager.consolidateSpans(withoutBlocks(spans))
        }
        val mapper = if (result.rawDeletions.isEmpty()) null else MarkdownProcessor.DeletionMapper(result.rawDeletions)
        val cleanLength = result.cleanText.length
        val allInPlace = rewritten.all { block ->
            val start = mapper?.map(block.first, cleanLength) ?: block.first
            val end = mapper?.map(block.last, cleanLength) ?: block.last
            result.newSpans.any { it.style is MarkupStyle.Passthrough && it.start == start && it.end == end }
        }
        if (allInPlace) return spans

        if (mapper != null) {
            buffer.replace(0, buffer.length, result.cleanText)
            buffer.selection = TextRange(result.newCursorPosition.coerceIn(0, buffer.length))
            activeTrigger?.let { trigger ->
                activeTrigger = trigger.copy(startIndex = mapper.map(trigger.startIndex, cleanLength))
            }
        }
        val read = spansAfterReread(spans, result, buffer.asCharSequence(), swallowedAsSource = true)
        val rawBlocks = read.filter { it.style is MarkupStyle.Passthrough }
        // A block that now reaches further has new styled text under it. Two more passes
        // are more than any case found needs; after them the reading is taken as it is.
        return if (rawBlocks.isEmpty() || passesLeft <= 0) read else writeSwallowedStylesAsSource(buffer, read, rawBlocks, passesLeft - 1)
    }

    /**
     * [text] with the markers of [spans] written in, and where each marker went.
     *
     * The file's own markers are used when the result reads back as the same text with the
     * same styles, so that text the file wrote as `__bold__` comes out that way again.
     */
    private fun sourceOf(text: String, spans: List<MarkupStyleRange>): MarkdownSerializer.Written {
        fun write(choice: MarkdownSerializer.Markers, placement: MarkdownSerializer.Placement) =
            MarkdownSerializer.write(text, spans, choice, placement, alsoEscape = null, mapped = true)

        val expected = comparableSpans(spans, text)
        fun readsBack(written: MarkdownSerializer.Written): Boolean {
            val result = try {
                readFile(written.markdown)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return false
            }
            if ((result?.cleanText ?: written.markdown) != text) return false
            val read = result?.let { SpanManager.consolidateSpans(it.newSpans) }.orEmpty().filter { hasMarkers(it.style) }
            return comparableSpans(read, text) == expected
        }

        val asWritten = write(MarkdownSerializer.Markers.AsWritten, MarkdownSerializer.Placement.AsStyled)
        if (readsBack(asWritten)) return asWritten
        val asStyled = write(MarkdownSerializer.Markers.Checked, MarkdownSerializer.Placement.AsStyled)
        if (readsBack(asStyled)) return asStyled
        return write(MarkdownSerializer.Markers.Checked, MarkdownSerializer.Placement.WhereTheyWork)
    }

    // -------------------------------------------------------------------------
    // Style operations
    // -------------------------------------------------------------------------

    /**
     * Toggles a [MarkupStyle] on the current selection, or sets a pending typing override
     * when the cursor is collapsed.
     *
     * - **Inline styles** (Bold, Italic, Underline, etc.): if the entire selection is already
     *   covered by the style, it is removed; otherwise it is added. When there is no selection,
     *   a [pendingOverrides] entry is set so the style applies to the next typed characters.
     * - **Block styles** (BulletList, OrderedList, Blockquote): the appropriate line prefix is
     *   inserted or removed via [BlockStyleManager]. Multiple selected lines are each prefixed
     *   individually.
     *
     * An undo snapshot is saved before every change. The remembered selection is cleared
     * after the operation so subsequent actions do not reuse a stale range.
     *
     * Two changes are not made, and `false` is returned:
     *
     * - A style Markdown cannot write where it was asked for. A closing marker cannot come
     *   between punctuation and a letter, so `(note)s` with only `(note)` in bold has no
     *   Markdown. Widening the selection to the whole word is the way round it.
     * - A heading on a quote line, or on a line of nothing but spaces.
     *
     * @param style The [MarkupStyle] to toggle.
     * @return `true` when the style was put on, taken off, or set for the next characters.
     */
    fun toggleStyle(style: MarkupStyle): Boolean {
        val applied = if (BlockStyleManager.isBlockStyle(style)) {
            saveSnapshot(force = true)
            applyBlockStyleInternal(style)
            true
        } else {
            applyInlineStyleInternal(style)
        }

        if (applied) settleFrontMatter()
        selectionManager.clear()
        return applied
    }

    /**
     * Toggles the checked/unchecked state of checkboxes.
     * 
     * @param index If provided, toggles the checkbox on the line containing this index. 
     * If null (default), toggles all checkboxes within the current selection.
     */
    fun toggleCheckbox(index: Int? = null) {
        val snapshotBefore = getCurrentSnapshot()
        val (selStart, selEnd) = if (index != null) index to index else resolvedSelection()
        val lineStarts = BlockStyleManager.selectedLineStarts(text, selStart, selEnd, excludeTrailingNewlineBoundary = false)

        var anyToggled = false
        textFieldState.edit {
            lineStarts.reversed().forEach { start ->
                val spansList = _spans.toList()
                // A line is a task item when the file says so, not when its text reads
                // like one: `- _[x] one_` shows "- [x] one", and so does a line of code.
                val lineEnd = BlockStyleManager.lineEndAt(asCharSequence(), start)
                val isTaskItem = spansList.any {
                    (it.style is MarkupStyle.CheckboxChecked || it.style is MarkupStyle.CheckboxUnchecked) &&
                        it.start >= start && it.start < lineEnd
                }
                if (!isTaskItem) return@forEach
                val (toggled, newSpans) = BlockStyleManager.toggleCheckbox(this, spansList, start, strictPrefixCheck = false)
                if (toggled) {
                    anyToggled = true
                    replaceSpans(newSpans)
                }
            }
        }

        if (anyToggled) {
            recordSnapshot(snapshotBefore, force = true)
            mergeBlockSpansFromMarkdown(_spans.toList(), selStart)
        }
        selectionManager.clear()
    }

    /**
     * Removes all inline formatting from the current selection.
     *
     * - **With a selection**: every [MarkupStyleRange] overlapping the selected range is
     *   trimmed or removed. Spans extending beyond the selection boundaries are preserved
     *   outside the cleared region. An undo snapshot is saved before the operation.
     * - **Without a selection (collapsed cursor)**: all active inline styles at the cursor
     *   are suppressed via [pendingOverrides] set to `false`. No spans are mutated and no
     *   snapshot is saved.
     *
     * Block styles (list prefixes, blockquotes) are not affected.
     */
    fun clearAllStyles() {
        val (selStart, selEnd) = resolvedSelection()

        if (selStart == selEnd) {
            pendingOverrides = pendingOverrides.toMutableMap().apply {
                StyleSets.allInline.filter { hasStyle(it) }.forEach { put(it, false) }
                _spans.filter { it.style is MarkupStyle.Link && selStart > it.start && selStart <= it.end }
                    .forEach { put(it.style, false) }
            }
            return
        }

        saveSnapshot(force = true)

        val updatedSpans = _spans.flatMap { span ->
            val preserve = BlockStyleManager.isBlockStyle(span.style) ||
                span.style is MarkupStyle.Mention ||
                span.style is MarkupStyle.Passthrough ||
                span.style is MarkupStyle.Escaped ||
                // A bare address is a link because of its text, not because of a style
                // someone put on it: a file holding that text opens with the link.
                isBareAddress(span)
            if (preserve) listOf(span) else SpanManager.subtractRange(span, selStart, selEnd)
        }

        val cleared = SpanManager.consolidateSpans(withAddressesLeftBare(updatedSpans, selStart, selEnd))
        replaceSpans(withAddressesAsAFileHasThem(cleared, text, selStart, selEnd, everyParagraph = true))
        settleFrontMatter()
        clearPendingOverrides()
        selectionManager.clear()
    }

    /**
     * [spans] with a link on each address that clearing the styles of [from]..[to] left
     * bare.
     *
     * An address is a link because of its text. Inside a code span it was only text, and
     * as the text of a link written with brackets it had that link's address. With the
     * style cleared, a file holding the text opens with a link on the address, so the
     * editor shows that link too. Which text is an address is not guessed here: each
     * paragraph is written as it would be saved and read the way a file is.
     */
    private fun withAddressesLeftBare(spans: List<MarkupStyleRange>, from: Int, to: Int): List<MarkupStyleRange> {
        val current = text
        var result = spans
        var at = from
        while (at < to) {
            val (start, end) = paragraphAround(current, at, at)
            result = withAddressesLeftBareIn(result, current, start, end, from, to)
            at = maxOf(at, end) + 1
        }
        return result
    }

    private fun withAddressesLeftBareIn(
        spans: List<MarkupStyleRange>,
        current: String,
        start: Int,
        end: Int,
        from: Int,
        to: Int,
    ): List<MarkupStyleRange> {
        // Front matter is raw, and read as such only at the start of the note.
        val start = maxOf(start, frontMatterIn(spans))
        if (start >= end) return spans
        val run = current.substring(start, end)
        if (!mayHoldAnAddress(run, 0, run.length)) return spans
        val inside = spansInside(spans, start, end) ?: return spans
        val read = try {
            readFile(writeRun(run, inside))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        // A paragraph that does not read back as the text it shows is left to the save check.
        if (read == null || read.cleanText != run) return spans
        val links = inside.filter { it.style is MarkupStyle.Link }
        val found = read.newSpans.filter { link ->
            isBareAddressIn(run, link) && start + link.start < to && start + link.end > from &&
                links.none { it.start < link.end && it.end > link.start }
        }
        return spans + found.map { it.copy(start = start + it.start, end = start + it.end) }
    }

    /**
     * Toggles a link on the current selection.
     * If the cursor is inside an existing link, it opens it for editing.
     * If there is a selection, it wraps it in a link and opens it for editing.
     */
    fun toggleLink() {
        val (selStart, selEnd) = resolvedSelection()
        
        val existingLink = _spans.find { it.style is MarkupStyle.Link && selStart >= it.start && selStart <= it.end }
        if (existingLink != null) {
            editLink(existingLink)
            return
        }
        
        if (selStart != selEnd) {
            saveSnapshot(force = true)
            val newLinkStyle = MarkupStyle.Link("")
            val newSpan = MarkupStyleRange(newLinkStyle, selStart, selEnd)
            
            val updated = _spans.toMutableList()
            updated.add(newSpan)
            
            replaceSpans(SpanManager.consolidateSpans(updated))
            
            dismissSpanInteraction()
            activeLinkForEditing = _spans.find { it.style == newLinkStyle && it.start == selStart } ?: newSpan
        } else {
            saveSnapshot(force = true)
            val placeholder = "link"
            
            textFieldState.edit { insert(selStart, placeholder) }
            
            val shiftedSpans = SpanManager.shiftSpans(_spans, selStart, placeholder.length)
            
            val newLinkStyle = MarkupStyle.Link("")
            val newSpan = MarkupStyleRange(newLinkStyle, selStart, selStart + placeholder.length)
            
            val updated = shiftedSpans.toMutableList()
            updated.add(newSpan)
            
            replaceSpans(SpanManager.consolidateSpans(updated))
            
            dismissSpanInteraction()
            activeLinkForEditing = _spans.find { it.style == newLinkStyle && it.start == selStart } ?: newSpan
        }
    }

    fun textOf(span: MarkupStyleRange): String {
        val safeStart = span.start.coerceIn(0, text.length)
        val safeEnd = span.end.coerceIn(safeStart, text.length)
        return text.substring(safeStart, safeEnd)
    }

    fun markdownOf(span: MarkupStyleRange): String =
        (span.style as? MarkupStyle.Passthrough)?.rawMarkdown ?: toMarkdown(span.start, span.end)

    fun removeSpan(span: MarkupStyleRange) {
        val index = _spans.indexOf(span)
        if (index == -1) return
        saveSnapshot(force = true)
        val remaining = _spans.toMutableList().apply { removeAt(index) }
        replaceSpans(SpanManager.consolidateSpans(remaining))
        settleFrontMatter()
        if (activeLinkForEditing == span) activeLinkForEditing = null
        if (activeSpanInteraction?.span == span) dismissSpanInteraction()
        selectionManager.clear()
    }

    fun editLink(span: MarkupStyleRange) {
        if (span.style is MarkupStyle.Link && span in _spans) {
            dismissSpanInteraction()
            activeLinkForEditing = span
        }
    }

    fun dismissLinkEdit() {
        activeLinkForEditing = null
    }

    fun openSpanInteraction(
        span: MarkupStyleRange,
        trigger: SpanTrigger = SpanTrigger.Programmatic,
        inputDevice: SpanInputDevice = SpanInputDevice.Programmatic,
        overlappingSpans: List<MarkupStyleRange> = listOf(span),
        hitOffset: Int = span.start,
    ) {
        if (span !in _spans) return
        activeSpanInteraction = SpanInteractionRequest(
            span = span,
            trigger = trigger,
            inputDevice = inputDevice,
            overlappingSpans = overlappingSpans,
            hitOffset = hitOffset,
        )
    }

    fun dismissSpanInteraction() {
        activeSpanInteraction = null
    }

    fun replaceSpanText(
        span: MarkupStyleRange,
        replacement: String,
        keepStyle: Boolean = false,
    ) {
        replaceSpanInternal(span, replacement, if (keepStyle) span.style else null)
    }

    fun replaceMention(
        span: MarkupStyleRange,
        newDisplay: String,
        newScheme: String = (span.style as? MarkupStyle.Mention)?.scheme ?: "mention",
        newId: String = (span.style as? MarkupStyle.Mention)?.id ?: "",
    ) {
        replaceSpanInternal(
            span = span,
            replacement = newDisplay,
            replacementStyle = MarkupStyle.Mention(id = newId, display = newDisplay, scheme = newScheme),
        )
        updateActiveTrigger(null)
    }

    /**
     * Updates an existing link's display text and URL.
     *
     * @param span The current link span to update.
     * @param newText The new display text for the link.
     * @param newUrl The new URL to associate with the link.
     */
    fun updateLink(span: MarkupStyleRange, newText: String, newUrl: String) {
        replaceSpanInternal(span, newText, MarkupStyle.Link(newUrl))
    }

    fun updateCodeFenceLanguage(span: MarkupStyleRange, newLanguage: String) {
        val index = _spans.indexOf(span)
        if (index == -1) return
        val style = span.style as? MarkupStyle.Passthrough ?: return
        val info = CodeFenceUtils.parseOpening(style.rawMarkdown) ?: return
        val updatedRaw = CodeFenceUtils.replaceLanguage(style.rawMarkdown, newLanguage) ?: return
        if (updatedRaw == style.rawMarkdown) return

        val oldOpeningEndAbs = span.start + info.openingLineEnd
        val newOpeningLine = updatedRaw.substring(0, updatedRaw.indexOf('\n').let { if (it == -1) updatedRaw.length else it })
        val lengthDiff = updatedRaw.length - style.rawMarkdown.length

        val prevSel = textFieldState.selection
        val safeOldOpenEnd = oldOpeningEndAbs.coerceIn(span.start, textFieldState.text.length)
        val newOpenEndAbs = span.start + newOpeningLine.length
        fun mapOffset(offset: Int): Int = when {
            offset < span.start -> offset
            offset <= safeOldOpenEnd -> offset.coerceAtMost(newOpenEndAbs)
            else -> offset + lengthDiff
        }

        saveSnapshot(force = true)

        textFieldState.edit {
            replace(span.start, oldOpeningEndAbs.coerceIn(span.start, length), newOpeningLine)
            val newStart = mapOffset(prevSel.start).coerceIn(0, length)
            val newEnd = mapOffset(prevSel.end).coerceIn(0, length)
            this.selection = TextRange(newStart, newEnd)
        }

        val remaining = _spans.toMutableList().apply { removeAt(index) }
        val shifted = SpanManager.shiftSpans(remaining, oldOpeningEndAbs, lengthDiff)
        val updatedSpan = MarkupStyleRange(
            style = MarkupStyle.Passthrough(updatedRaw),
            start = span.start,
            end = span.end + lengthDiff,
        )
        replaceSpans(SpanManager.consolidateSpans(shifted + updatedSpan))
        if (activeSpanInteraction?.span == span) dismissSpanInteraction()
        clearPendingOverrides()
        selectionManager.clear()
    }

    /** Returns `true` when the current selection lies within a fenced code block. */
    fun isInCodeBlock(): Boolean {
        val (selStart, selEnd) = resolvedSelection()
        return findCodeFenceSpan(selStart, selEnd) != null
    }

    /**
     * Inserts a horizontal rule (`---`) at the current selection, ensuring a preceding blank line
     * when needed so CommonMark does not parse it as a Setext heading, and places the cursor on
     * the following line.
     */
    fun insertHorizontalRule() {
        saveSnapshot(force = true)
        clearPendingOverrides()
        updateActiveTrigger(null)

        val (selStart, selEnd) = resolvedSelection()
        val rawText = textFieldState.text
        val prefix = when {
            selStart == 0 -> ""
            rawText[selStart - 1] == '\n' -> {
                val prevLineStart = BlockStyleManager.lineStartAt(rawText, selStart - 1)
                val prevLineBlank = (prevLineStart until (selStart - 1)).all {
                    rawText[it] == ' ' || rawText[it] == '\t'
                }
                if (prevLineBlank) "" else "\n"
            }
            else -> "\n\n"
        }
        val inserted = "$prefix---\n"

        textFieldState.edit {
            replace(selStart, selEnd, inserted)
            selection = TextRange(selStart + inserted.length)
            processInput(this)
        }
        selectionManager.clear()
    }

    /**
     * Wraps the selected line(s) in a fenced code block, or unwraps the enclosing
     * code block when the selection is already inside one.
     */
    fun toggleCodeBlock() {
        val (selStart, selEnd) = resolvedSelection()
        val existingFence = findCodeFenceSpan(selStart, selEnd)
        val snapshotBefore = getCurrentSnapshot()

        clearPendingOverrides()
        updateActiveTrigger(null)

        val baseSpans: List<MarkupStyleRange>
        val newCursor: Int

        if (existingFence != null) {
            val (span, info) = existingFence
            val raw = (span.style as MarkupStyle.Passthrough).rawMarkdown
            val bodyRange = CodeFenceUtils.extractBodyRange(raw, info)
            val body = CodeFenceUtils.extractBody(raw, info)
            val newStart = span.start + (selStart - span.start - bodyRange.first).coerceIn(0, body.length)
            val newEnd = span.start + (selEnd - span.start - bodyRange.first).coerceIn(0, body.length)

            textFieldState.edit {
                val safeEnd = span.end.coerceIn(span.start, length)
                replace(span.start, safeEnd, body)
                this.selection = TextRange(newStart.coerceIn(0, length), newEnd.coerceIn(0, length))
            }
            val remaining = _spans.filterNot { it === span }
            baseSpans = SpanManager.spliceRange(remaining, span.start, span.end, body.length)
            newCursor = newStart
            if (activeSpanInteraction?.span == span) dismissSpanInteraction()
        } else {
            val currentText = text
            val lineStarts = BlockStyleManager.selectedLineStarts(
                currentText,
                selStart,
                selEnd,
                excludeTrailingNewlineBoundary = true,
            )
            val blockStart = lineStarts.first()
            val blockEnd = BlockStyleManager.lineEndAt(currentText, lineStarts.last())
            val blockText = currentText.substring(blockStart, blockEnd)
            val fence = "`".repeat(maxOf(3, longestBacktickRun(blockText) + 1))
            val wrapped = "$fence\n$blockText\n$fence"
            val openLen = fence.length + 1
            val newStart = selStart + openLen
            val newEnd = (selEnd + openLen).coerceAtMost(blockStart + openLen + blockText.length)

            textFieldState.edit {
                replace(blockStart, blockEnd, wrapped)
                this.selection = TextRange(newStart.coerceIn(0, length), maxOf(newStart, newEnd).coerceIn(0, length))
            }
            val stripped = if (blockStart < blockEnd) {
                _spans.flatMap { SpanManager.subtractRange(it, blockStart, blockEnd) }
            } else {
                _spans.toList()
            }
            baseSpans = SpanManager.spliceRange(stripped, blockStart, blockEnd, wrapped.length)
            newCursor = newStart
        }

        recordSnapshot(snapshotBefore, force = true)
        reparseAfterCodeFenceToggle(baseSpans, newCursor)
        selectionManager.clear()
    }

    private fun findCodeFenceSpan(selStart: Int, selEnd: Int): Pair<MarkupStyleRange, CodeFenceInfo>? {
        for (span in _spans) {
            val raw = (span.style as? MarkupStyle.Passthrough)?.rawMarkdown ?: continue
            if (selStart < span.start || selEnd > span.end) continue
            val info = CodeFenceUtils.parseOpening(raw) ?: continue
            return span to info
        }
        return null
    }

    private fun longestBacktickRun(value: String): Int {
        var maxRun = 0
        var run = 0
        for (ch in value) {
            if (ch == '`') {
                run++
                if (run > maxRun) maxRun = run
            } else {
                run = 0
            }
        }
        return maxRun
    }

    // The fence lines can land where they are no fence: in front matter, or in a comment.
    // Then the block that does open takes in text below it, which keeps its markers.
    private fun reparseAfterCodeFenceToggle(baseSpans: List<MarkupStyleRange>, cursor: Int) =
        rereadWholeText(baseSpans, cursor, triggerConfigs, swallowedAsSource = true)

    /**
     * Reads the whole text again after a change to its blocks, and takes over what the
     * reading finds: the block styles, the raw blocks, and any marker that is now read as
     * one.
     *
     * A marker can turn up in the text itself. A line `# o` inside a code fence is only
     * text; once the fence is gone it is a heading, and a file holding it would open as
     * one. So the text is replaced by what the reading made of it, and the styles that
     * were there are moved along. Styles inside code and raw blocks are dropped.
     */
    private fun rereadWholeText(
        baseSpans: List<MarkupStyleRange>,
        cursor: Int,
        triggers: List<TriggerConfig>,
        swallowedAsSource: Boolean = false,
    ) {
        val currentText = text
        val result = readMarkdown {
            MarkdownProcessor.process(currentText, cursor, triggers, escapes = shieldFor(baseSpans, currentText).ofThisText())
        }
        if (result == null) {
            replaceSpans(SpanManager.consolidateSpans(withoutBlocks(baseSpans)))
            return
        }
        if (result.rawDeletions.isNotEmpty()) {
            textFieldState.edit {
                replace(0, length, result.cleanText)
                selection = TextRange(result.newCursorPosition.coerceIn(0, length))
            }
        }
        val read = spansAfterReread(baseSpans, result, textFieldState.text, swallowedAsSource)
        val rawBlocks = if (swallowedAsSource) read.filter { it.style is MarkupStyle.Passthrough } else emptyList()
        if (rawBlocks.isEmpty()) {
            replaceSpans(read)
            return
        }
        var written = read
        textFieldState.edit { written = writeSwallowedStylesAsSource(this, read, rawBlocks) }
        replaceSpans(written)
    }

    /** The whole text is re-read, so block styles and raw blocks come from the re-read alone. */
    private fun withoutBlocks(spans: List<MarkupStyleRange>): List<MarkupStyleRange> =
        spans.filterNot { BlockStyleManager.isBlockStyle(it.style) || it.style is MarkupStyle.Passthrough }

    /**
     * The styles once [result], a reading of the whole text, is taken over: the inline
     * styles of [baseSpans] moved to [textAfter], the text as the reading left it, with
     * what the reading found.
     */
    private fun spansAfterReread(
        baseSpans: List<MarkupStyleRange>,
        result: MarkdownProcessor.ProcessResult,
        textAfter: CharSequence,
        swallowedAsSource: Boolean,
    ): List<MarkupStyleRange> {
        val nonBlockBase = withoutBlocks(baseSpans)
        val mappedBase = if (result.rawDeletions.isNotEmpty()) {
            val mapper = MarkdownProcessor.DeletionMapper(result.rawDeletions)
            val cleanLen = result.cleanText.length
            nonBlockBase.mapNotNull { span ->
                val s = mapper.map(span.start, cleanLen)
                val e = mapper.map(span.end, cleanLen)
                if (s < e) span.copy(start = s, end = e) else null
            }
        } else {
            nonBlockBase
        }
        val suppressors = result.newSpans.filter {
            it.style is MarkupStyle.InlineCode || (!swallowedAsSource && it.style is MarkupStyle.Passthrough)
        }
        val filteredBase = if (suppressors.isNotEmpty()) {
            SmartParseRange.suppressInlineStylesInRanges(mappedBase, suppressors)
        } else {
            mappedBase
        }
        // An address is a link because of its text, and raw text has no links.
        val rawBlocks = result.newSpans.filter { it.style is MarkupStyle.Passthrough }
        val keptBase = if (rawBlocks.isEmpty()) {
            filteredBase
        } else {
            filteredBase.filterNot { span ->
                span.style is MarkupStyle.Link && rawBlocks.any { it.start <= span.start && it.end >= span.end } &&
                    isBareAddressIn(textAfter, span)
            }
        }
        val merged = SpanManager.consolidateSpans(SpanManager.mergeSpans(keptBase, result.newSpans, textAfter))
        val withoutCrossings = withoutRawAcrossHeadingEdges(SpanManager.refreshRawBlocks(merged, textAfter), textAfter)
        val settled = if (swallowedAsSource) withoutCrossings else withoutHeadingsInsideComments(withoutCrossings)
        return withAddressesAsAFileHasThem(settled, textAfter, 0, textAfter.length)
    }

    /**
     * [spans] without the headings on lines that start inside a comment. The hashes of
     * such a heading would be text of the comment, and the line no heading.
     */
    private fun withoutHeadingsInsideComments(spans: List<MarkupStyleRange>): List<MarkupStyleRange> {
        val comments = spans.filter { RawRegions.isComment((it.style as? MarkupStyle.Passthrough)?.rawMarkdown ?: return@filter false) }
        if (comments.isEmpty()) return spans
        return spans.filterNot { heading ->
            heading.style in StyleSets.allHeadings && comments.any { heading.start > it.start && heading.start < it.end }
        }
    }

    private fun replaceSpanInternal(
        span: MarkupStyleRange,
        replacement: String,
        replacementStyle: MarkupStyle?,
    ) {
        val index = _spans.indexOf(span)
        if (index == -1) return

        saveSnapshot(force = true)

        textFieldState.edit {
            replace(span.start, span.end, replacement)
            this.selection = TextRange(span.start + replacement.length)
        }

        val remainingSpans = _spans.toMutableList().apply { removeAt(index) }
        val shiftedSpans = SpanManager.spliceRange(remainingSpans, span.start, span.end, replacement.length)
        val updatedSpans = if (replacementStyle != null && replacement.isNotEmpty()) {
            shiftedSpans + MarkupStyleRange(
                style = replacementStyle,
                start = span.start,
                end = span.start + replacement.length,
            )
        } else {
            shiftedSpans
        }

        replaceSpans(SpanManager.consolidateSpans(updatedSpans))
        if (activeLinkForEditing == span) activeLinkForEditing = null
        if (activeSpanInteraction?.span == span) dismissSpanInteraction()
        clearPendingOverrides()
        selectionManager.clear()
    }
 
    /**
     * Returns `true` if the given [style] is active at the current selection or cursor.
     *
     * - **Block styles**: delegates to [BlockStyleManager.hasBlockStyle], which inspects
     *   the line prefix at the cursor position.
     * - **Inline styles with a pending override**: the override value takes precedence over
     *   any underlying span, allowing the user to toggle a style on or off at a collapsed
     *   cursor before typing.
     * - **Inline styles with a selection**: returns `true` only if a span of the given style
     *   fully covers the entire selected range.
     * - **Inline styles with a collapsed cursor**: returns `true` if the cursor sits inside
     *   (or at the end boundary of) a span of the given style.
     *
     * @param style The [MarkupStyle] to query.
     */
    fun hasStyle(style: MarkupStyle): Boolean {
        if (BlockStyleManager.isBlockStyle(style)) {
            return BlockStyleManager.hasBlockStyle(textFieldState.text, selection, style)
        }
        
        if (style is MarkupStyle.Link && style.url.isEmpty()) {
            val (selStart, selEnd) = resolvedSelection()
            return if (selStart == selEnd) {
                _spans.any { it.style is MarkupStyle.Link && selStart >= it.start && selStart <= it.end }
            } else {
                _spans.any { it.style is MarkupStyle.Link && it.start <= selStart && it.end >= selEnd }
            }
        }

        if (pendingOverrides.containsKey(style)) return pendingOverrides[style] == true

        if (style in StyleSets.allHeadings) {
            val (selStart, selEnd) = resolvedSelection()
            val rawText = textFieldState.text
            val startLine = BlockStyleManager.lineStartAt(rawText, selStart)
            val endLine = BlockStyleManager.lineEndAt(rawText, selEnd)
            return _spans.any { span ->
                span.style == style && span.start <= startLine && span.end >= endLine
            }
        }

        val (selStart, selEnd) = resolvedSelection()
        return if (selStart == selEnd) {
            _spans.any { span -> span.style == style && selStart > span.start && selStart <= span.end }
        } else {
            val adjustedEnd = if (selEnd > selStart) selEnd - 1 else selEnd
            _spans.any { span -> span.style == style && span.start <= selStart && span.end > adjustedEnd }
        }
    }

    /**
     * Returns `true` if the given [style] is applied at a specific character [index].
     *
     * Unlike [hasStyle], this does not consider the current selection or pending overrides —
     * it is a direct point-in-time query against the span list. Used by
     * [BlockStyleManager.handleSmartEnter] to determine whether a line start carries a list
     * or blockquote style.
     *
     * @param index The character index to query (span range is start-inclusive, end-exclusive).
     * @param style The [MarkupStyle] to check for.
     */
    fun isStyleAt(index: Int, style: MarkupStyle): Boolean =
        _spans.any { it.style == style && index >= it.start && index < it.end }

    /**
     * Clears all entries in [pendingOverrides].
     *
     * Called automatically when the cursor moves or a character is inserted without an active
     * override. Can also be called explicitly to reset typing intent, e.g. when the editor
     * loses focus.
     */
    fun clearPendingOverrides() {
        if (pendingOverrides.isNotEmpty()) pendingOverrides = emptyMap()
    }

    // -------------------------------------------------------------------------
    // Undo / redo
    // -------------------------------------------------------------------------

    /**
     * Reverts the editor to the previous state in the undo history.
     *
     * The current state is pushed onto the redo stack so it can be restored with [redo].
     * Both [text] and [spans] are restored; [pendingOverrides] and the remembered selection
     * are cleared. Has no effect if [canUndo] is `false`. If [onUndo] is set, invokes
     * [onUndo] instead of using the internal history stack.
     */
    fun undo() {
        onUndo?.let {
            it()
            return
        }
        val previousState = historyManager.undo(getCurrentSnapshot())
        if (previousState != null) {
            restoreSnapshot(previousState)
            selectionManager.clear()
        }
    }

    /**
     * Reapplies the most recently undone state from the redo stack.
     *
     * The current state is pushed back onto the undo stack. Both [text] and [spans] are
     * restored; [pendingOverrides] and the remembered selection are cleared. Has no effect
     * if [canRedo] is `false`. If [onRedo] is set, invokes [onRedo] instead of using the
     * internal history stack.
     */
    fun redo() {
        onRedo?.let {
            it()
            return
        }
        val nextState = historyManager.redo(getCurrentSnapshot())
        if (nextState != null) {
            restoreSnapshot(nextState)
            selectionManager.clear()
        }
    }

    /**
     * Captures the current exact editor text, selection, and formatting spans.
     */
    fun snapshot(): HyphenSnapshot = HyphenSnapshot(getCurrentSnapshot())

    /**
     * Restores exact editor text, selection, and formatting spans from [snapshot] without
     * re-parsing Markdown or firing [onCheckpoint]. Clears pending overrides, active
     * triggers, span interactions, link editing state, and remembered selection.
     */
    fun restore(snapshot: HyphenSnapshot) {
        restoreSnapshot(snapshot.data)
        selectionManager.clear()
    }

    /**
     * Clears the internal undo/redo stack and resets checkpoint tracking so the next edit
     * emits `force = true`.
     */
    fun clearHistory() {
        historyManager.clear()
        hasEmittedCheckpoint = false
    }

    // -------------------------------------------------------------------------
    // Serialization
    // -------------------------------------------------------------------------

    /**
     * Serializes the current editor content to a Markdown string.
     *
     * Inline styles are wrapped with their corresponding delimiters (e.g. `**bold**`,
     * `*italic*`) and block prefixes (e.g. `- `, `> `) are preserved as-is in the output.
     * The result is suitable for storage, transmission, or pasting into any Markdown-aware
     * surface.
     *
     * For the whole content, the result is the file that was loaded wherever it has not
     * been edited: every top-level block (a paragraph, a whole list, a whole quote, a
     * table, a fenced block) that still has the text and styles it was read with is
     * written back character for character, with its own line endings. A block that has
     * been edited is written from its text and styles, with the markers the file used
     * where they still apply and the line ending the file uses most. A byte order mark at
     * the start of the loaded file is put back. So a file that was opened and not edited
     * is returned unchanged, and an edit changes only the block it was made in.
     *
     * An optional character range can be specified to serialize only a substring — used
     * internally by the clipboard integration when the user copies a selection. Out-of-bounds
     * values are clamped silently. A substring is always written from text and styles,
     * with `\n` line endings.
     *
     * @param start Start index of the range to serialize, inclusive. Defaults to `0`.
     * @param end End index of the range to serialize, exclusive. Defaults to [text] length.
     * @return A Markdown-formatted string representing the specified range.
     */
    fun toMarkdown(start: Int = 0, end: Int = textFieldState.text.length): String {
        val docLen = textFieldState.text.length
        val safeStart = start.coerceIn(0, docLen)
        val safeEnd = end.coerceIn(safeStart, docLen)

        if (safeStart == 0 && safeEnd == docLen) {
            _cachedMarkdown?.let { return it }
        }

        if (safeStart != 0 || safeEnd != docLen) {
            return MarkdownSerializer.serialize(textFieldState.text.toString(), exportSpans(), safeStart, safeEnd)
        }
        val result = writeWholeText(rewriteAll = false)
        _cachedMarkdown = result
        return result
    }

    /**
     * The whole text as Markdown with every block written from the editor's text and
     * styles, none from the file's own characters: what [toMarkdown] gives for a block that
     * has been edited, for all of them. Tests use it to measure that part of saving.
     */
    internal fun toMarkdownRewritingEveryBlock(): String = writeWholeText(rewriteAll = true)

    private fun exportSpans(): List<MarkupStyleRange> = spans.filter { span ->
        val style = span.style
        if (style is MarkupStyle.Mention) style.id.isNotEmpty() else true
    }

    /**
     * Where the text between [start] and [end] lies in what [toMarkdown] returns (or
     * [toMarkdownRewritingEveryBlock], with [rewriteAll]). The piece that holds each end is
     * exact; inside a piece the place is as near as saving part of it can tell, and so a
     * range is returned that holds it. Tests use it to see which block an edit was in.
     */
    internal fun savedRangeOf(start: Int, end: Int, rewriteAll: Boolean = false): IntRange {
        val current = textFieldState.text.toString()
        val spans = exportSpans()
        val low = start.coerceIn(0, current.length)
        val high = end.coerceIn(low, current.length)
        var first = Int.MAX_VALUE
        var last = Int.MIN_VALUE
        var total = 0
        writeWholeText(rewriteAll) { pieceStart, pieceEnd, writtenStart, writtenEnd ->
            total = writtenEnd
            for (position in intArrayOf(low, high)) {
                // A place between two pieces belongs to the one that follows it, and the
                // end of a range that is not empty to the piece the range ends in.
                val inside = if (position == high && low < high) {
                    position > pieceStart && position <= pieceEnd
                } else {
                    (position >= pieceStart && position < pieceEnd) || (position == current.length && pieceEnd == position)
                }
                if (!inside) continue
                val before = ledger.withLineEndings(MarkdownSerializer.serialize(current, spans, pieceStart, position)).length
                val after = ledger.withLineEndings(MarkdownSerializer.serialize(current, spans, position, pieceEnd)).length
                for (offset in intArrayOf(writtenStart + before, writtenEnd - after)) {
                    val placed = offset.coerceIn(writtenStart, maxOf(writtenStart, writtenEnd - 1))
                    if (placed < first) first = placed
                    if (placed > last) last = placed
                }
            }
        }
        if (first > last) return total..total
        return first..last
    }

    private fun writeWholeText(
        rewriteAll: Boolean,
        onPiece: ((start: Int, end: Int, writtenStart: Int, writtenEnd: Int) -> Unit)? = null,
    ): String {
        syncLedger()
        val current = textFieldState.text.toString()
        val exportSpans = exportSpans()
        val written = HashMap<WrittenRunKey, String>()
        val result = ledger.write(current, exportSpans, rewriteAll, onPiece) write@{ start, end ->
            val inside = ArrayList<MarkupStyleRange>()
            for (span in exportSpans) {
                val from = maxOf(span.start, start)
                val to = minOf(span.end, end)
                if (from < to) inside.add(span.copy(start = from - start, end = to - start))
            }
            // Front matter is read only at the start of a note, and a block that is
            // written is read on its own. So it is written as it is, which is all there
            // is to do for a raw block, and the rest of the block after it.
            val frontMatter = if (start == 0) frontMatterIn(inside) else 0
            if (frontMatter >= end - start) return@write current.substring(start, end)
            val rest = if (frontMatter == 0) inside else inside.mapNotNull { span ->
                val from = maxOf(span.start, frontMatter)
                if (from < span.end) span.copy(start = from - frontMatter, end = span.end - frontMatter) else null
            }
            val key = WrittenRunKey(current.substring(start + frontMatter, end), rest)
            val run = writtenRuns[key] ?: writeRun(key.text, key.spans)
            written[key] = run
            if (frontMatter == 0) run else current.substring(start, start + frontMatter) + run
        }
        if (!rewriteAll) writtenRuns = written
        return result
    }

    /**
     * Writes one edited block as Markdown, and reads the result back to see that it is the
     * block: the same text with the same styles.
     *
     * The first of these that reads back as the block is what is written:
     *
     * 1. the markers the file used, exactly where each style starts and ends;
     * 2. the same with each file marker checked against the text it is now around;
     * 3. the markers placed where Markdown lets them work: inside the spaces at a style's
     *    ends, and closed and opened again around a paragraph break, a list item or a
     *    heading;
     * 4. the same with the editor's own markers;
     * 5. the same with every style closed at each line end.
     *
     * When none reads back as the block, the third is written, and [checkSave] reports
     * what will differ.
     */
    private fun writeRun(text: String, spans: List<MarkupStyleRange>): String {
        val serializer = MarkdownSerializer
        val placed = serializer.serialize(text, spans, MarkdownSerializer.Markers.Checked)

        val tried = ArrayList<String>(5)
        fun accepts(candidate: String): Boolean {
            if (candidate in tried) return false
            tried.add(candidate)
            return readsBackAs(candidate, text, spans)
        }

        val hasFileMarkers = spans.any { it.origin != null }
        if (hasFileMarkers) {
            val asWritten = serializer.serialize(
                text, spans, MarkdownSerializer.Markers.AsWritten, MarkdownSerializer.Placement.AsStyled,
            )
            if (accepts(asWritten)) return asWritten
        }
        if (spans.isEmpty()) {
            // Text without styles is written as it is, or with backslashes where it would
            // be read as more than text.
            return if (accepts(placed)) placed else writeRunEscaped(text, spans) ?: placed
        }
        val asStyled = serializer.serialize(
            text, spans, MarkdownSerializer.Markers.Checked, MarkdownSerializer.Placement.AsStyled,
        )
        if (accepts(asStyled)) return asStyled
        if (accepts(placed)) return placed
        if (hasFileMarkers) {
            val own = serializer.serialize(text, spans, MarkdownSerializer.Markers.Own)
            if (accepts(own)) return own
        }
        val everyLine = serializer.serialize(
            text, spans, MarkdownSerializer.Markers.Checked, MarkdownSerializer.Placement.EveryLine,
        )
        if (accepts(everyLine)) return everyLine
        return writeRunEscaped(text, spans) ?: placed
    }

    /**
     * Writes an edited block with backslashes before the characters that would otherwise
     * be read as markers, or `null` when that does not make it read back as the block.
     *
     * What needs a backslash is found by reading the block back: a character of the text
     * that reading took away was read as a marker, a marker that reading left in the
     * text ran into the character beside it (a backtick typed next to a code span makes
     * two backticks, which open a different span), and a dollar sign that reading started
     * math at, where the block has none, was read as more than a dollar sign. Each round
     * adds the backslashes the last reading asked for.
     */
    private fun writeRunEscaped(text: String, spans: List<MarkupStyleRange>): String? {
        var escaped = IntArray(0)
        repeat(ESCAPE_ROUNDS) {
            val written = MarkdownSerializer.write(
                text, spans, MarkdownSerializer.Markers.Checked, MarkdownSerializer.Placement.WhereTheyWork,
                alsoEscape = escaped, mapped = true,
            )
            val read = try {
                readFile(written.markdown)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return null
            }
            if (readBackMatches(read, written.markdown, text, spans)) return written.markdown

            val wanted = HashSet<Int>()
            for (place in escaped) wanted.add(place)
            val deletions = read?.rawDeletions.orEmpty()
            for (deletion in deletions) {
                written.forEachTextCharIn(deletion.first, deletion.last + 1) { textIndex ->
                    if (textIndex < text.length && MarkdownProcessor.isEscapable(text[textIndex])) wanted.add(textIndex)
                }
            }
            // Math that reading found and the block does not have: its first dollar sign.
            for (span in read?.newSpans.orEmpty()) {
                val raw = span.style as? MarkupStyle.Passthrough ?: continue
                if (!raw.rawMarkdown.startsWith('$')) continue
                var place = span.start
                for (deletion in deletions) {
                    if (deletion.first > place) break
                    place += deletion.last - deletion.first + 1
                }
                written.forEachTextCharIn(place, place + 1) { textIndex ->
                    if (textIndex < text.length && text[textIndex] == '$') wanted.add(textIndex)
                }
            }
            // A marker that is still in the text: the characters on both sides of it.
            var next = 0
            for (run in written.insertedAt.indices) {
                val start = written.startOfRun(run)
                val end = start + written.insertedLength[run]
                while (next < deletions.size && deletions[next].last < start) next++
                val taken = next < deletions.size && deletions[next].first <= start && deletions[next].last >= end - 1
                if (taken) continue
                val at = written.insertedAt[run]
                if (at > 0 && MarkdownProcessor.isEscapable(text[at - 1])) wanted.add(at - 1)
                if (at < text.length && MarkdownProcessor.isEscapable(text[at])) wanted.add(at)
            }
            if (wanted.size == escaped.size) return null
            escaped = wanted.toIntArray().also { it.sort() }
        }
        return null
    }

    /** True when reading [markdown] gives [text] with [spans]. */
    private fun readsBackAs(markdown: String, text: String, spans: List<MarkupStyleRange>): Boolean {
        val result = try {
            readFile(markdown)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return false
        }
        return readBackMatches(result, markdown, text, spans)
    }

    private fun readBackMatches(
        result: MarkdownProcessor.ProcessResult?,
        markdown: String,
        text: String,
        spans: List<MarkupStyleRange>,
    ): Boolean {
        if ((result?.cleanText ?: markdown) != text) return false
        val read = if (result == null) emptyList() else SpanManager.consolidateSpans(result.newSpans)
        return comparableSpans(read, text) == comparableSpans(spans, text)
    }

    /**
     * Checks that reopening what [toMarkdown] returns would show what the editor shows now.
     *
     * Call it before writing a file. It reads [markdown] the way a fresh editor would and
     * compares the result with this editor's text and styles. Anything but
     * [SaveCheck.Matches] means the file, once reopened, would not be what the user sees:
     * keep the previous copy of the file, and consider telling the user.
     *
     * The check reads the whole document again, so its cost is that of opening the file.
     *
     * @param markdown The text about to be saved. Defaults to [toMarkdown].
     */
    fun checkSave(markdown: String = toMarkdown()): SaveCheck {
        val reopened = try {
            HyphenTextState(markdown, triggerConfigs)
        } catch (failure: Exception) {
            return SaveCheck.Unreadable(failure)
        }
        reopened.parseFailure?.let { return SaveCheck.Unreadable(it) }

        val shown = text
        val read = reopened.text
        if (shown != read) {
            val shortest = minOf(shown.length, read.length)
            var offset = 0
            while (offset < shortest && shown[offset] == read[offset]) offset++
            return SaveCheck.TextDiffers(
                offset = offset,
                inEditor = excerpt(shown, offset),
                whenReopened = excerpt(read, offset),
            )
        }

        val mine = comparableSpans(spans, shown)
        val theirs = comparableSpans(reopened.spans, read)
        if (mine != theirs) {
            return SaveCheck.StylesDiffer(
                onlyInEditor = mine.filterNot { it in theirs },
                onlyWhenReopened = theirs.filterNot { it in mine },
            )
        }
        return SaveCheck.Matches
    }

    private fun excerpt(text: String, offset: Int): String {
        val start = (offset - SAVE_CHECK_CONTEXT).coerceAtLeast(0)
        val end = (offset + SAVE_CHECK_CONTEXT).coerceAtMost(text.length)
        return text.substring(start, end)
    }

    /**
     * Spans as a set, without unfinished mentions, without the markers they were written
     * with and without the marks on escaped characters: those are not on screen. Inline styles are compared as saving places their
     * markers ([MarkdownSerializer.asSaved]), so a style does not differ from itself by
     * also covering a line end, a space at its edge or a list marker.
     */
    private fun comparableSpans(spans: List<MarkupStyleRange>, text: CharSequence): Set<MarkupStyleRange> =
        MarkdownSerializer.asSaved(spans, text).mapNotNullTo(LinkedHashSet()) { span ->
            when (val style = span.style) {
                is MarkupStyle.Mention -> if (style.id.isEmpty()) null else span
                // Which characters are saved with a backslash does not show.
                is MarkupStyle.Escaped -> null
                else -> if (span.origin == null) span else span.copy(origin = null)
            }
        }

    /**
     * Programmatically replaces the entire contents of the editor with new Markdown.
     * This resets the undo/redo history and clears any pending overrides.
     * * @param markdown The Markdown string to parse and display.
     */
    fun setMarkdown(markdown: String) {
        val normalized = normalizeSource(markdown)
        parseFailure = null
        val markdownResult = readMarkdown { readWholeFile(normalized) }
        applyLoadedMarkdown(markdown, normalized, markdownResult)
    }

    /**
     * Same as [setMarkdown] but runs the markdown parsing on [Dispatchers.Default],
     * then applies the result on the calling (main) thread. Call this from a coroutine
     * scope when loading large documents to avoid blocking the UI thread.
     *
     * Example (from a ViewModel):
     * ```kotlin
     * viewModelScope.launch {
     *     state.setMarkdownAsync(loadedMarkdownString)
     * }
     * ```
     *
     * @param markdown The Markdown string to parse and display.
     */
    suspend fun setMarkdownAsync(markdown: String) {
        val normalized = normalizeSource(markdown)
        // The failure is carried back to the calling thread before it is stored.
        var failure: Exception? = null
        val markdownResult = withContext(Dispatchers.Default) {
            try {
                readWholeFile(normalized)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                failure = e
                null
            }
        }
        parseFailure = failure
        applyLoadedMarkdown(markdown, normalized, markdownResult)
    }

    private fun applyLoadedMarkdown(
        source: String,
        normalized: String,
        markdownResult: MarkdownProcessor.ProcessResult?,
    ) {
        textFieldState.edit {
            replace(0, length, markdownResult?.cleanText ?: normalized)
        }

        replaceSpans(
            if (markdownResult != null) SpanManager.consolidateSpans(markdownResult.newSpans)
            else emptyList()
        )
        ledger = loadedLedger(source, normalized, markdownResult)
        writtenRuns = emptyMap()

        clearPendingOverrides()
        dismissSpanInteraction()
        activeLinkForEditing = null
        selectionManager.clear()
        clearHistory()
    }



    private fun updateActiveTrigger(buffer: TextFieldBuffer, changeOrigin: Int, rawLengthDifference: Int) {
        if (triggerConfigs.isEmpty() && activeTrigger == null) return
        val next = TriggerScanner.resolveActiveTrigger(
            currentText = buffer.asCharSequence(),
            cursor = buffer.selection.start,
            activeTrigger = activeTrigger,
            triggerConfigs = triggerConfigs,
            spans = _spans,
        )
        if (next != activeTrigger) {
            updateActiveTrigger(next)
        }
    }

    // -------------------------------------------------------------------------
    // Private helpers
    // -------------------------------------------------------------------------

    private fun applyBlockStyleInternal(style: MarkupStyle) {
        val effectiveSel = selectionManager.effectiveSelection(selection, text.length)
        var shiftedSpans = _spans.toList()
        textFieldState.edit {
            shiftedSpans =
                BlockStyleManager.applyBlockStyle(this, shiftedSpans, effectiveSel, style)
        }
        mergeBlockSpansFromMarkdown(shiftedSpans, selection.start)
    }

    /**
     * Reads the blocks again after a list, quote or task marker was put on a line or taken
     * off it.
     *
     * A marker put on the line that closes a code fence leaves the fence open, and
     * everything below it is then inside the fence. That text keeps its markers in the
     * file, so they are written into it, as they are when a fence is typed above it.
     */
    private fun mergeBlockSpansFromMarkdown(baseSpans: List<MarkupStyleRange>, cursor: Int) =
        rereadWholeText(baseSpans, cursor, emptyList(), swallowedAsSource = true)

    /**
     * Reads the blocks again after lines were indented or outdented. How far a line is
     * indented decides what it is: two more spaces put a list item inside the item above,
     * and a quote marker that is moved in is no longer read the same way. A fence line
     * that is moved in can leave its fence open, as in [mergeBlockSpansFromMarkdown].
     */
    internal fun rereadAfterIndent() =
        rereadWholeText(_spans.toList(), selection.start, emptyList(), swallowedAsSource = true)

    /**
     * Reads the blocks again after this text was put together from two sections of a note
     * whose cut an edit had undone: what stood after the cut can be part of the block
     * before it now.
     *
     * Styled text that a raw block now covers is written as its source, as it is when the
     * block is typed above it in one text: the file below the edit stays what it was.
     */
    internal fun rereadBlocks() = rereadWholeText(_spans.toList(), selection.start, emptyList(), swallowedAsSource = true)

    /**
     * Puts [style] on the selection or takes it off, and says whether it did.
     *
     * Markdown cannot write every style: `~~.~~c` is not a struck-out full stop, because a
     * closing marker after punctuation cannot be followed by a letter. A change that would
     * leave the paragraph with a style no file can hold is not made, so that what is on
     * screen is always what a save can write. A paragraph that already could not be
     * written is left to [checkSave].
     */
    /** True when every line of [start]..[end] that can hold a heading holds [style]. */
    private fun isHeadingOnEveryLine(style: MarkupStyle, start: Int, end: Int): Boolean {
        val shown = text
        var lineStart = BlockStyleManager.lineStartAt(shown, start)
        var lines = 0
        while (true) {
            val lineEnd = BlockStyleManager.lineEndAt(shown, lineStart)
            if (lineStart < lineEnd && !isBlankLine(shown, lineStart, lineEnd)) {
                val from = minOf(headingStartOfLine(shown, lineStart, _spans), lineEnd)
                if (_spans.none { it.style == style && it.start <= from && it.end >= lineEnd }) return false
                lines++
            }
            if (lineEnd >= end || lineEnd >= shown.length) break
            lineStart = lineEnd + 1
        }
        return lines > 0
    }

    private fun applyInlineStyleInternal(style: MarkupStyle): Boolean {
        val isHeading = style in StyleSets.allHeadings

        val (selStart, selEnd) = if (isHeading) {
            val startLine = BlockStyleManager.lineStartAt(text, selection.start)
            val endLine = BlockStyleManager.lineEndAt(text, selection.end)
            // Nor on a line of nothing but spaces: a file keeps no spaces before a
            // heading's text, so the heading would not open as it is shown.
            if (startLine < endLine && isBlankLine(text, startLine, endLine)) return false
            minOf(headingStartOfLine(text, startLine, _spans), endLine) to endLine
        } else {
            resolvedSelection()
        }

        if (selStart >= selEnd) {
            pendingOverrides = pendingOverrides + (style to !hasStyle(style))

            if (isHeading && pendingOverrides[style] == true) {
                StyleSets.allHeadings.filter { it != style }.forEach { conflicting ->
                    pendingOverrides = pendingOverrides + (conflicting to false)
                }
            }
            return true
        }

        // Every line holds a heading of its own, so no one heading covers a selection of
        // several lines. Where each of them has this heading, the toggle takes it off.
        val onEveryLine = isHeading && isHeadingOnEveryLine(style, selStart, selEnd)
        val adding = !onEveryLine && _spans.none { it.style == style && it.start <= selStart && it.end >= selEnd }
        var newSpans = if (onEveryLine) {
            _spans.flatMap { if (it.style == style) SpanManager.subtractRange(it, selStart, selEnd) else listOf(it) }
        } else {
            SpanManager.toggleStyle(_spans, style, selStart, selEnd)
        }
        if (adding) newSpans = keepOutOfRawBlocks(newSpans, style, selStart, selEnd)

        val hasHeadingSpan = onEveryLine ||
            _spans.any { it.style == style && it.start <= selStart && it.end >= selEnd }
        if (isHeading && !hasHeadingSpan) {
            val otherHeadings = StyleSets.allHeadings.filter { it != style }.toHashSet()

            newSpans = newSpans.flatMap { span ->
                when (span.style) {
                    in otherHeadings -> SpanManager.subtractRange(span, selStart, selEnd)
                    style -> {
                        if (span.start >= selStart && span.end <= selEnd) {
                            val splitSpans = mutableListOf<MarkupStyleRange>()
                            var currentS = span.start
                            while (currentS < span.end) {
                                val nextNewline = text.indexOf('\n', currentS)
                                val eIdx = if (nextNewline == -1 || nextNewline >= span.end) span.end else nextNewline
                                // Each line is a heading of its own: after its quote
                                // markers and its list marker if it has them.
                                val lineStart = BlockStyleManager.lineStartAt(text, currentS)
                                val from = maxOf(currentS, headingStartOfLine(text, lineStart, _spans))
                                if (from < eIdx) {
                                    splitSpans.add(span.copy(start = from, end = eIdx))
                                }
                                currentS = eIdx + 1
                            }
                            splitSpans
                        } else {
                            listOf(span)
                        }
                    }
                    else -> {
                        listOf(span)
                    }
                }
            }
        }

        // A style put on part of an address, or taken off it, moves the markers a file
        // has inside the address, and with them what is an address there.
        val settled = SpanManager.consolidateSpans(newSpans).let {
            if (isHeading) it else withAddressesAsAFileHasThem(it, text, selStart, selEnd, everyParagraph = true)
        }
        if (!isHeading && !savesAsShown(settled, selStart, selEnd) && savesAsShown(_spans, selStart, selEnd)) {
            return false
        }
        saveSnapshot(force = true)
        replaceSpans(settled)

        if (isHeading) {
            pendingOverrides = pendingOverrides.filterKeys { it !in StyleSets.allHeadings }
        }
        return true
    }

    /**
     * True when the paragraph around [start]..[end], styled with [spans], can be written
     * as Markdown that reads back as that text with those styles.
     */
    private fun savesAsShown(spans: List<MarkupStyleRange>, start: Int, end: Int): Boolean {
        val current = text
        val (from, to) = paragraphAround(current, start, end)
        if (from >= to) return true
        // A raw block that reaches out of the paragraph cannot be read on its own.
        val inside = spansInside(spans, from, to) ?: return true
        val run = current.substring(from, to)
        return readsBackAs(writeRun(run, inside), run, inside)
    }

    /** Where the paragraph around [start]..[end] of [current] starts and ends: the lines up to a blank one each way. */
    private fun paragraphAround(current: String, start: Int, end: Int): Pair<Int, Int> {
        var from = BlockStyleManager.lineStartAt(current, start.coerceIn(0, current.length))
        while (from > 0) {
            val previous = BlockStyleManager.lineStartAt(current, from - 1)
            if (isBlankLine(current, previous, from - 1)) break
            from = previous
        }
        // A range that ends right after a line end ends on that line, not on the next one.
        var last = end.coerceIn(from, current.length)
        if (last > start && last > from && current[last - 1] == '\n') last--
        var to = BlockStyleManager.lineEndAt(current, last)
        while (to < current.length) {
            val nextEnd = BlockStyleManager.lineEndAt(current, to + 1)
            if (isBlankLine(current, to + 1, nextEnd)) break
            to = nextEnd
        }
        return from to to
    }

    /**
     * The parts of [spans] inside [from]..[to], counted from [from]; null when a raw block
     * reaches out of that stretch, which then cannot be read on its own.
     */
    private fun spansInside(spans: List<MarkupStyleRange>, from: Int, to: Int): List<MarkupStyleRange>? {
        val inside = ArrayList<MarkupStyleRange>()
        for (span in spans) {
            if (span.end <= from || span.start >= to) continue
            if (span.style is MarkupStyle.Passthrough && (span.start < from || span.end > to)) return null
            inside.add(span.copy(start = maxOf(span.start, from) - from, end = minOf(span.end, to) - from))
        }
        return inside
    }

    private fun isBlankLine(text: CharSequence, lineStart: Int, lineEnd: Int): Boolean {
        for (i in lineStart until lineEnd) if (!text[i].isWhitespace()) return false
        return true
    }

    /**
     * Takes [style], just applied between [start] and [end], off the raw blocks there. A
     * raw block is text shown as the file has it: markers written into it would be more of
     * that text, or would end the block, and either way not a style.
     *
     * A heading is left off a line that is a raw block, and off every line of a raw block
     * of several lines; any other style is left off the raw text itself.
     */
    private fun keepOutOfRawBlocks(
        spans: List<MarkupStyleRange>,
        style: MarkupStyle,
        start: Int,
        end: Int,
    ): List<MarkupStyleRange> {
        val raw = spans.filter { it.style is MarkupStyle.Passthrough && it.start < end && it.end > start }
        if (raw.isEmpty()) return spans
        val current = textFieldState.text
        var result = spans
        for (block in raw) {
            val from: Int
            val to: Int
            if (style in StyleSets.allHeadings) {
                val firstLine = BlockStyleManager.lineStartAt(current, block.start)
                val lastLineEnd = BlockStyleManager.lineEndAt(current, block.end)
                var severalLines = false
                for (i in block.start.coerceAtLeast(0) until block.end.coerceAtMost(current.length)) {
                    if (current[i] == '\n') {
                        severalLines = true
                        break
                    }
                }
                if (severalLines) {
                    // Every line of the block. A heading ends its paragraph at the end of
                    // its line, so on a line that the block only starts or ends on it
                    // would cut the block in two: `![[a` and `b]]`, with a heading on the
                    // first, are no embed in a file.
                    from = firstLine
                    to = lastLineEnd
                } else {
                    // The line, when the block is all of it.
                    from = if (firstLine == block.start) firstLine else lastLineEnd
                    to = if (lastLineEnd == block.end) lastLineEnd else firstLine
                }
            } else {
                from = maxOf(block.start, start)
                to = minOf(block.end, end)
            }
            if (from >= to) continue
            result = result.flatMap { span ->
                if (span.style == style) SpanManager.subtractRange(span, from, to) else listOf(span)
            }
        }
        return result
    }

    private fun getCurrentSnapshot(): EditorSnapshot {
        syncLedger()
        return EditorSnapshot(text, selection, _spans.toList(), ledger)
    }

    /**
     * Replaces the full span list atomically and invalidates the serialized Markdown cache.
     * All span mutations must go through this method to keep the cache consistent.
     */
    internal fun replaceSpans(newSpans: List<MarkupStyleRange>) {
        _cachedMarkdown = null
        if (_spans.size == newSpans.size && spansEqual(_spans, newSpans)) {
            return
        }
        _spans.clear()
        _spans.addAll(newSpans)
        spansVersion++
    }

    private fun spansEqual(a: List<MarkupStyleRange>, b: List<MarkupStyleRange>): Boolean {
        for (i in a.indices) {
            if (a[i] != b[i]) return false
        }
        return true
    }

    private fun collectActiveInlineStyles(isNewlineInsertion: Boolean): List<MarkupStyle> {
        val overrides = pendingOverrides
        val (selStart, selEnd) = resolvedSelection()
        val isCollapsed = selStart == selEnd
        val adjustedEnd = if (selEnd > selStart) selEnd - 1 else selEnd

        val activeFromSpans = if (_spans.isEmpty()) {
            emptySet()
        } else {
            var set: HashSet<MarkupStyle>? = null
            for (i in _spans.indices) {
                val span = _spans[i]
                val style = span.style
                if (style !in StyleSets.allInline) continue
                val isHeading = style in StyleSets.allHeadings
                if (isHeading && overrides[style] != true) continue
                if (!isNewlineInsertion && !isHeading && overrides.containsKey(style)) continue
                val covered = when {
                    isNewlineInsertion -> selStart > span.start && selStart < span.end
                    isCollapsed -> selStart > span.start && selStart <= span.end
                    else -> span.start <= selStart && span.end > adjustedEnd
                }
                if (covered) {
                    if (set == null) set = HashSet()
                    set.add(style)
                }
            }
            set ?: emptySet()
        }

        var result: MutableList<MarkupStyle>? = null
        for (style in StyleSets.allInline) {
            val isHeading = style in StyleSets.allHeadings
            if (isHeading && overrides[style] != true) continue
            val isActive = if (isNewlineInsertion) {
                style in activeFromSpans
            } else if (overrides.containsKey(style)) {
                overrides[style] == true
            } else {
                style in activeFromSpans
            }
            if (isActive) {
                if (result == null) result = ArrayList()
                result.add(style)
            }
        }
        return result ?: emptyList()
    }

    /**
     * Removes each bare URL link that the change from [previousText] to [newText] touches.
     *
     * A bare URL is a link only because of its text, and its address is that text. Once the
     * text is edited the stored address no longer describes it: kept, it would be saved as
     * `[new text](old address)`. The re-read that follows makes a new link if the text is
     * still a URL. A link written as `[text](address)` keeps its address.
     */
    private fun dropEditedBareLinks(
        spans: List<MarkupStyleRange>,
        previousText: CharSequence,
        newText: CharSequence,
    ): List<MarkupStyleRange> {
        if (spans.none { it.style is MarkupStyle.Link }) return spans

        // The part of the previous text that changed: what is left between the longest
        // shared start and the longest shared end.
        val shortest = minOf(previousText.length, newText.length)
        var shared = 0
        while (shared < shortest && previousText[shared] == newText[shared]) shared++
        var sharedEnd = 0
        while (sharedEnd < shortest - shared &&
            previousText[previousText.length - 1 - sharedEnd] == newText[newText.length - 1 - sharedEnd]
        ) {
            sharedEnd++
        }
        val changedStart = shared
        val changedEnd = previousText.length - sharedEnd

        return spans.mapNotNull { span ->
            val style = span.style
            if (style !is MarkupStyle.Link) return@mapNotNull span
            if (span.origin?.open == "<") {
                // An address written in angle brackets ends at its bracket: only a change
                // inside it counts. Its brackets go with it, and the reading that follows
                // says what the text is now.
                val touched = changedStart < span.end && changedEnd > span.start
                return@mapNotNull if (touched && MarkdownSerializer.isAddressByItsText(span, previousText)) null else span
            }
            // Where a bare address ends depends on what follows it: `www.a.` is a link to
            // `www.a`, and a letter typed after the period makes it `www.a.c`. So any
            // change in the run of characters around the address counts.
            var reachStart = span.start
            while (reachStart > 0 && !previousText[reachStart - 1].isWhitespace()) reachStart--
            var reachEnd = span.end.coerceAtMost(previousText.length)
            while (reachEnd < previousText.length && !previousText[reachEnd].isWhitespace()) reachEnd++
            val touched = reachStart <= changedEnd && reachEnd >= changedStart
            if (touched && MarkdownSerializer.isAddressByItsText(span, previousText)) null else span
        }
    }

    /** An edited block as it was last written: its text and the styles inside it. */
    private data class WrittenRunKey(val text: String, val spans: List<MarkupStyleRange>)

    private companion object {
        /** Characters shown on each side of the first difference in [SaveCheck.TextDiffers]. */
        const val SAVE_CHECK_CONTEXT = 30

        /** How many times a block is read back to find the characters that need a backslash. */
        const val ESCAPE_ROUNDS = 4

        val NO_STRETCHES = IntArray(0)
    }

    private fun charsEqual(a: CharSequence, b: CharSequence): Boolean {
        val len = a.length
        if (len != b.length) return false
        for (i in 0 until len) {
            if (a[i] != b[i]) return false
        }
        return true
    }

    /**
     * True when the change from [old] to [new] is not the one that [caret] and
     * [difference] describe, and is not confined to the caret's line either.
     *
     * What follows in [processInput] goes by the caret and the change in length: text of
     * that length was put in right before the caret, or taken out right at it. Text typed
     * or pasted over a selection is neither. While it stays on the caret's line that does
     * no harm, because the line is read again; when it takes in a line end, or lies on
     * another line, the whole text is read again as for a paste.
     */
    private fun isNotAtTheCaret(old: CharSequence, new: CharSequence, caret: Int, difference: Int): Boolean {
        val shortest = minOf(old.length, new.length)
        var prefix = 0
        while (prefix < shortest && old[prefix] == new[prefix]) prefix++
        var suffix = 0
        while (suffix < shortest && old[old.length - 1 - suffix] == new[new.length - 1 - suffix]) suffix++

        val place = caret.coerceIn(0, new.length)
        val start = if (difference > 0) place - difference else place
        if (difference != 0 && prefix >= start && suffix >= new.length - place) return false

        // The smallest stretch that differs.
        val tail = minOf(suffix, shortest - prefix)
        val oldEnd = old.length - tail
        val newEnd = new.length - tail
        if (containsChar(old, '\n', prefix, oldEnd) || containsChar(new, '\n', prefix, newEnd)) return true
        return BlockStyleManager.lineStartAt(new, prefix) != BlockStyleManager.lineStartAt(new, place)
    }

    /** Where [offset] of [text] lies once every carriage return before a line feed is gone. */
    private fun offsetWithoutReturns(text: String, offset: Int): Int {
        var gone = 0
        val end = offset.coerceIn(0, text.length)
        for (i in 0 until end) {
            if (text[i] == '\r' && i + 1 < text.length && text[i + 1] == '\n') gone++
        }
        return offset - gone
    }

    private fun containsChar(text: CharSequence, target: Char, start: Int, end: Int): Boolean {
        for (i in start until end) {
            if (text[i] == target) return true
        }
        return false
    }

    private fun sliceEquals(text: CharSequence, start: Int, end: Int, other: String): Boolean {
        if (end - start != other.length) return false
        for (i in other.indices) {
            if (text[start + i] != other[i]) return false
        }
        return true
    }

    internal fun saveSnapshot(force: Boolean = false) {
        val callback = onCheckpoint
        if (!historyEnabled && callback == null) return

        val shouldSaveInternal = historyEnabled && (force || !historyManager.isDebouncing(false))
        if (historyEnabled && !shouldSaveInternal) {
            historyManager.refreshDebounce()
        }
        if (!shouldSaveInternal && callback == null) return

        val snapshot = getCurrentSnapshot()
        if (shouldSaveInternal) {
            historyManager.saveSnapshot(snapshot, force)
        }
        if (callback != null) {
            hasEmittedCheckpoint = true
            callback(HyphenSnapshot(snapshot), force)
        }
    }

    private fun recordSnapshot(snapshot: EditorSnapshot, force: Boolean) {
        if (historyEnabled) {
            historyManager.saveSnapshot(snapshot, force)
        }
        onCheckpoint?.let { callback ->
            hasEmittedCheckpoint = true
            callback(HyphenSnapshot(snapshot), force)
        }
    }

    private fun normalizeLineEndings(text: String): String =
        if (text.indexOf('\r') == -1) text else text.replace("\r\n", "\n").replace('\r', '\n')

    /**
     * The text of a file as it is read: without a leading byte order mark, and with every
     * line ending as `\n`. Saving puts both back (see [BlockLedger]).
     */
    private fun normalizeSource(source: String): String =
        // Only a whole file starts with a byte order mark. At the start of a section of a
        // longer note the same character is text.
        normalizeLineEndings(
            if (sectionFormat == null && source.startsWith(FileFormat.BYTE_ORDER_MARK)) source.substring(1) else source,
        )

    private fun restoreSnapshot(snapshot: EditorSnapshot) {
        isUndoingOrRedoing = true
        textFieldState.edit {
            replace(0, length, snapshot.text)
            this.selection = snapshot.selection
        }
        replaceSpans(snapshot.spans)
        // The ledger that belonged to that moment comes back with it, so a block whose edit
        // is undone is saved from the file's own characters again.
        ledger = snapshot.ledger?.takeIf { it.text == snapshot.text } ?: BlockLedger.edited(snapshot.text, ledger.format)
        clearPendingOverrides()
        updateActiveTrigger(null)
        dismissSpanInteraction()
        activeLinkForEditing = null
        isUndoingOrRedoing = false
    }
}

/**
 * Creates and remembers a [HyphenTextState] across recompositions.
 *
 * @param initialText Plain text or Markdown string used to seed the editor on creation.
 *   See [HyphenTextState] for details on how Markdown is parsed at initialization.
 * @param triggerConfigs Optional list of [TriggerConfig] triggers (like `@` or `#`) to configure
 *   autocompletion and parse mentions in [initialText] on creation. Defaults to an empty list.
 */
@Composable
fun rememberHyphenTextState(
    initialText: String = "",
    triggerConfigs: List<TriggerConfig> = emptyList()
): HyphenTextState = remember {
    HyphenTextState(initialText, triggerConfigs)
}

/**
 * Emits the serialized Markdown string whenever the text or formatting changes.
 * * Useful for observing state changes in a reactive pipeline, such as collecting
 * updates in a ViewModel or applying debouncing before saving to a database.
 */
val HyphenTextState.markdownFlow: Flow<String>
    get() = snapshotFlow { this.toMarkdown() }

/**
 * Emits once for each change of the text or of its styles, and nothing when only the caret
 * moves. Nothing is serialized for it, so it costs next to nothing at each key.
 *
 * It is the signal to save by: wait for the writing to pause, then call [HyphenTextState.toMarkdown]
 * once.
 *
 * ```kotlin
 * state.editsFlow.collectLatest {
 *     delay(2_000)     // started again by each further edit
 *     save(state)
 * }
 * ```
 *
 * [markdownFlow], by contrast, writes the whole note out at every key.
 */
val HyphenTextState.editsFlow: Flow<Unit>
    get() = snapshotFlow { EditMark(textFieldState.text, spansVersion) }
        .distinctUntilChanged { old, new -> old.styles == new.styles && old.text.contentEquals(new.text) }
        .drop(1)
        .map { }

/** What [editsFlow] compares: the characters, whatever the selection is, and the styles' version. */
private class EditMark(val text: CharSequence, val styles: Int)