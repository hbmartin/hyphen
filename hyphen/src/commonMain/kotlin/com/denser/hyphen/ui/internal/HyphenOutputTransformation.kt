package com.denser.hyphen.ui.internal

import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.takeOrElse
import com.denser.hyphen.markdown.CodeFenceInfo
import com.denser.hyphen.markdown.CodeFenceUtils
import com.denser.hyphen.markdown.References
import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.model.NoteReferences
import com.denser.hyphen.state.BlockStyleManager
import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.ui.code.CodeHighlight
import com.denser.hyphen.ui.code.CodeHighlighter
import com.denser.hyphen.ui.interaction.PassthroughKind
import com.denser.hyphen.ui.interaction.classifyPassthrough
import com.denser.hyphen.ui.style.AlertStyle
import com.denser.hyphen.ui.style.HyphenStyleConfig
import com.denser.hyphen.ui.style.PillStyle

/**
 * Applies visual markdown edits, span styles, syntax highlighting, and background painters.
 *
 * Intentionally emits no `ParagraphStyle` slices: in Compose Multiplatform `1.10.1` (Skiko),
 * `lineHeight = 0.sp` triggers `HeightMode.DISABLE_ALL` (Google issue `241426911`), turning
 * boundary newlines into full blank lines and collapsing cursor height.
 *
 * Closed code fence markers and horizontal rules are hidden with `Color.Transparent` rather than
 * removed in `VisualTransform`, keeping `OffsetMapping`, drag selection, and IME state invariant
 * when lines reveal on cursor/selection entry.
 */
@Stable
internal class HyphenOutputTransformation(
    private val state: HyphenTextState,
    private val painterHolder: SpanPainterHolder,
    initialStyleConfig: HyphenStyleConfig,
    initialSingleLine: Boolean,
) : OutputTransformation {

    var styleConfig by mutableStateOf(initialStyleConfig)
    var isSingleLine by mutableStateOf(initialSingleLine)

    private data class HighlightCacheKey(val language: String, val code: String)
    private val highlightCache = LinkedHashMap<HighlightCacheKey, List<CodeHighlight>>()
    private var lastHighlighter: CodeHighlighter? = null
    private val visualEditCache = VisualEditCache()

    // The reference links and footnotes of the text last shown, kept as the visual edits are.
    private var referencesText: CharSequence? = null
    private var referencesVersion = -1
    private var referencesOuter: NoteReferences? = null
    private var references: References.Found = References.Found.NONE

    private fun referencesOf(
        text: CharSequence,
        spans: List<MarkupStyleRange>,
        spansVersion: Int,
        outer: NoteReferences,
    ): References.Found {
        val known = referencesText
        if (known != null && referencesVersion == spansVersion && referencesOuter == outer &&
            (known === text || known.contentEquals(text))
        ) {
            return references
        }
        references = References.find(text, spans, outer)
        referencesText = text
        referencesVersion = spansVersion
        referencesOuter = outer
        return references
    }

    private val revealState: State<RevealState> = derivedStateOf {
        computeRevealState(
            state = state,
            showLanguagePicker = styleConfig.code.showLanguagePicker,
            isSingleLine = isSingleLine,
            includeHorizontalRules = true,
            includeTables = styleConfig.tables.showGrid,
        )
    }

    override fun TextFieldBuffer.transformOutput() {
        val cfg = styleConfig
        val singleLine = isSingleLine
        val spans = state.spans
        val spansVersion = state.spansVersion
        val highlighter = cfg.code.highlighter
        if (highlighter !== lastHighlighter) {
            highlightCache.clear()
            lastHighlighter = highlighter
        }
        val activeHighlightKeys = if (!singleLine && highlighter != null) HashSet<HighlightCacheKey>() else null

        // Worked out again only when the text or the styles changed: a move of the caret
        // alone asks for the same edits.
        val sourceText = state.textFieldState.text
        val alertIcons = !singleLine && cfg.alerts.showIcons
        visualEditCache.update(sourceText, spans, spansVersion, cfg.lists.bullet.marker, alertIcons)
        val alerts = visualEditCache.alerts
        val references = referencesOf(sourceText, spans, spansVersion, state.noteReferences)
        // Raw pieces that are drawn as what they are, not as source: by where they start.
        var drawnPieces: HashSet<Int>? = null
        if (alerts.isNotEmpty() || references.links.isNotEmpty() || references.footnotes.isNotEmpty()) {
            val starts = HashSet<Int>()
            for (alert in alerts) starts.add(alert.markerStart)
            for (link in references.links) starts.add(link.start)
            for (note in references.footnotes) starts.add(note.start)
            drawnPieces = starts
        }
        val visualEdits = visualEditCache.edits
        val visualIndex = visualEditCache.index
        painterHolder.visualIndex = visualIndex
        painterHolder.visualIndexSpansVersion = spansVersion
        painterHolder.visualIndexRawTextLen = sourceText.length
        applyVisualEdits(visualEdits)

        val currentTextSeq = asCharSequence()
        val textLen = currentTextSeq.length

        val reveals = revealState.value

        val codeCardPainters = mutableListOf<HyphenSpanPainter>()
        val quoteIntervals = mutableListOf<Pair<Int, Int>>()
        val pillPainters = mutableListOf<HyphenSpanPainter>()
        val dividerPainters = mutableListOf<HyphenSpanPainter>()

        fun applyWithPill(style: SpanStyle, pill: PillStyle?, start: Int, end: Int) {
            addStyle(if (pill != null) style.withoutBackground() else style, start, end)
            if (pill != null) {
                pillPainters += RoundedCornerSpanPainter(
                    range = TextRange(start, end),
                    backgroundColor = pill.backgroundColor,
                    cornerRadius = pill.cornerRadius,
                    horizontalPadding = pill.horizontalPadding,
                    verticalPadding = pill.verticalPadding,
                    fullParagraph = false,
                    borderColor = pill.borderColor,
                    borderWidth = pill.borderWidth,
                )
            }
        }

        fun styleCodeFence(span: MarkupStyleRange, rawMarkdown: String, visualStart: Int, visualEnd: Int) {
            addStyle(cfg.code.blockStyle, visualStart, visualEnd)
            val info = CodeFenceUtils.parseOpening(rawMarkdown)
            if (info != null) {
                val hide = CodeFenceUtils.shouldHideFence(info, cfg.code.showLanguagePicker, singleLine)
                val fenceRev = if (hide) reveals.fenceReveals[span.start to span.end] else null
                val openColor = if (hide && fenceRev?.first != true) {
                    Color.Transparent
                } else cfg.code.fenceMarkerColor
                val openEnd = (visualStart + info.openingLineEnd).coerceIn(visualStart, visualEnd)
                if (visualStart < openEnd) addStyle(SpanStyle(color = openColor), visualStart, openEnd)

                info.closingLineStart?.let { closeRel ->
                    val closeColor = if (hide && fenceRev?.second != true) {
                        Color.Transparent
                    } else cfg.code.fenceMarkerColor
                    val closeStart = (visualStart + closeRel).coerceIn(visualStart, visualEnd)
                    if (closeStart < visualEnd) addStyle(SpanStyle(color = closeColor), closeStart, visualEnd)
                }

                if (!singleLine && highlighter != null && !CodeFenceUtils.isPlainTextLanguage(info.language)) {
                    applySyntaxHighlights(span.start, rawMarkdown, info, textLen, visualIndex, highlighter, activeHighlightKeys)
                }
            }
            if (!singleLine && cfg.code.hasCard) {
                codeCardPainters += RoundedCornerSpanPainter(
                    range = TextRange(visualStart, visualEnd),
                    backgroundColor = cfg.code.blockBackground,
                    cornerRadius = cfg.code.blockCornerRadius,
                    horizontalPadding = CodeCardHorizontalPadding,
                    verticalPadding = CodeCardVerticalPadding,
                    fullParagraph = true,
                    borderColor = cfg.code.blockBorderColor,
                    borderWidth = cfg.code.blockBorderWidth,
                )
            }
        }

        for (span in spans) {
            val visualStart = visualIndex.toVisual(span.start).coerceIn(0, textLen)
            val visualEnd = visualIndex.toVisual(span.end).coerceIn(0, textLen)
            if (visualStart >= visualEnd) continue

            when (val style = span.style) {
                is MarkupStyle.Bold -> addStyle(cfg.inline.bold, visualStart, visualEnd)
                is MarkupStyle.Italic -> addStyle(cfg.inline.italic, visualStart, visualEnd)
                is MarkupStyle.Underline -> addStyle(cfg.inline.underline, visualStart, visualEnd)
                is MarkupStyle.Strikethrough -> addStyle(cfg.inline.strikethrough, visualStart, visualEnd)
                is MarkupStyle.Highlight -> applyWithPill(cfg.inline.highlight, cfg.inline.highlightPill, visualStart, visualEnd)
                is MarkupStyle.InlineCode -> applyWithPill(cfg.code.inlineStyle, cfg.code.inlinePill, visualStart, visualEnd)
                is MarkupStyle.Link -> addStyle(cfg.link, visualStart, visualEnd)

                // Only tells saving to write a backslash; nothing to draw.
                is MarkupStyle.Escaped -> {}

                is MarkupStyle.Mention -> {
                    val textSpan = cfg.mentions.byScheme[style.scheme] ?: cfg.mentions.default
                    val pill = if (cfg.mentions.pillsByScheme.containsKey(style.scheme)) {
                        cfg.mentions.pillsByScheme[style.scheme]
                    } else {
                        cfg.mentions.defaultPill
                    }
                    applyWithPill(textSpan, pill, visualStart, visualEnd)
                }

                is MarkupStyle.Blockquote -> {
                    addStyle(cfg.blockquote.textStyle, visualStart, visualEnd)
                    if (!singleLine) quoteIntervals += visualStart to visualEnd
                }

                is MarkupStyle.BulletList -> {
                    val prefixLen = (BlockStyleManager.leadingIndentLength(currentTextSeq, visualStart, visualEnd) + 2)
                        .coerceAtMost(visualEnd - visualStart)
                    val prefixEnd = (visualStart + prefixLen).coerceAtMost(visualEnd)
                    cfg.lists.bullet.prefixStyle?.let { addStyle(it, visualStart, prefixEnd) }
                    cfg.lists.bullet.contentStyle?.let { addStyle(it, prefixEnd, visualEnd) }
                }

                is MarkupStyle.OrderedList -> {
                    val leadingSpaces = BlockStyleManager.leadingIndentLength(currentTextSeq, visualStart, visualEnd)
                    val marker = BlockStyleManager.listPrefix(currentTextSeq, visualStart + leadingSpaces, visualEnd)
                    val prefixLen = if (marker != null && marker.ordered) {
                        (leadingSpaces + marker.markerPrefixLength).coerceAtMost(visualEnd - visualStart)
                    } else {
                        (leadingSpaces + 3).coerceAtMost(visualEnd - visualStart)
                    }
                    val prefixEnd = (visualStart + prefixLen).coerceAtMost(visualEnd)
                    cfg.lists.ordered.prefixStyle?.let { addStyle(it, visualStart, prefixEnd) }
                    cfg.lists.ordered.contentStyle?.let { addStyle(it, prefixEnd, visualEnd) }
                }

                is MarkupStyle.CheckboxUnchecked, is MarkupStyle.CheckboxChecked -> {
                    // The checkbox of a numbered item comes after its number.
                    val slotStart = visualIndex
                        .toVisual(BlockStyleManager.checkboxSlotStart(sourceText, span.start, span.end))
                        .coerceIn(visualStart, visualEnd)
                    val slotEnd = (slotStart + 2).coerceAtMost(visualEnd)
                    if (slotStart > visualStart) cfg.lists.ordered.prefixStyle?.let { addStyle(it, visualStart, slotStart) }
                    addStyle(SpanStyle(letterSpacing = 0.8.em), slotStart, slotEnd)
                    val labelStyle = if (style is MarkupStyle.CheckboxChecked) cfg.lists.checkbox.checkedText else cfg.lists.checkbox.uncheckedText
                    labelStyle?.let { addStyle(it, slotEnd, visualEnd) }
                }

                is MarkupStyle.H1 -> addStyle(cfg.headings.h1, visualStart, visualEnd)
                is MarkupStyle.H2 -> addStyle(cfg.headings.h2, visualStart, visualEnd)
                is MarkupStyle.H3 -> addStyle(cfg.headings.h3, visualStart, visualEnd)
                is MarkupStyle.H4 -> addStyle(cfg.headings.h4, visualStart, visualEnd)
                is MarkupStyle.H5 -> addStyle(cfg.headings.h5, visualStart, visualEnd)
                is MarkupStyle.H6 -> addStyle(cfg.headings.h6, visualStart, visualEnd)

                is MarkupStyle.Passthrough -> when (classifyPassthrough(style.rawMarkdown)) {
                    PassthroughKind.CodeFence -> styleCodeFence(span, style.rawMarkdown, visualStart, visualEnd)
                    PassthroughKind.HorizontalRule -> if (singleLine) {
                        addStyle(cfg.code.blockStyle, visualStart, visualEnd)
                    } else {
                        val revealed = (span.start to span.end) in reveals.revealedHorizontalRules
                        addStyle(SpanStyle(color = if (revealed) cfg.divider.revealedTextColor else Color.Transparent), visualStart, visualEnd)
                        if (!revealed) {
                            dividerPainters += ThematicBreakSpanPainter(TextRange(visualStart, visualEnd), cfg.divider)
                        }
                    }
                    // A grid is drawn over the source lines of a table. They keep their place
                    // unseen, in the font of the text, so that a row is as tall as a line of it.
                    PassthroughKind.Table -> if (!singleLine && cfg.tables.showGrid &&
                        (span.start to span.end) !in reveals.revealedTables &&
                        painterHolder.tables.tableOf(style.rawMarkdown) != null
                    ) {
                        addStyle(SpanStyle(color = Color.Transparent), visualStart, visualEnd)
                    } else {
                        addStyle(cfg.code.blockStyle, visualStart, visualEnd)
                    }
                    // Text in brackets is text: `[sic]`, or a reference with no definition,
                    // which Markdown shows as it is written. One that has a definition, and
                    // the marker of an alert, are styled below.
                    PassthroughKind.Reference -> {}
                    // The marker of an alert, a reference link and a footnote are styled below.
                    else -> if (drawnPieces?.contains(span.start) != true) {
                        addStyle(cfg.code.blockStyle, visualStart, visualEnd)
                    }
                }
            }
        }

        for (link in references.links) {
            val from = visualIndex.toVisual(link.textStart).coerceIn(0, textLen)
            val to = visualIndex.toVisual(link.textEnd).coerceIn(0, textLen)
            if (from < to) addStyle(cfg.link, from, to)
        }
        for (note in references.footnotes) {
            val from = visualIndex.toVisual(note.start).coerceIn(0, textLen)
            val to = visualIndex.toVisual(note.end).coerceIn(0, textLen)
            if (from < to) addStyle(if (note.isDefinition) cfg.footnotes.definitionLabel else cfg.footnotes.reference, from, to)
        }

        var alertLooks: HashMap<Int, AlertStyle>? = null
        var alertPainters: ArrayList<HyphenSpanPainter>? = null
        for (alert in alerts) {
            val look = cfg.alerts.of(alert.type)
            val markerStart = visualIndex.toVisual(alert.markerStart).coerceIn(0, textLen)
            val markerEnd = visualIndex.toVisual(alert.markerEnd).coerceIn(0, textLen)
            if (markerStart < markerEnd) addStyle(look.labelStyle, markerStart, markerEnd)
            if (singleLine) continue
            val start = visualIndex.toVisual(alert.start).coerceIn(0, textLen)
            (alertLooks ?: HashMap<Int, AlertStyle>().also { alertLooks = it })[start] = look
            if (alertIcons && start < markerStart) {
                // The one character shown for the `>` is made wide enough for the icon.
                addStyle(AlertIconSlotStyle, start, start + 1)
                (alertPainters ?: ArrayList<HyphenSpanPainter>().also { alertPainters = it }) +=
                    AlertIconSpanPainter(TextRange(start, start + 1), alert.type, look.iconColor)
            }
        }

        if (activeHighlightKeys != null && highlightCache.size > activeHighlightKeys.size) {
            highlightCache.keys.retainAll(activeHighlightKeys)
        }

        val quotePainters = buildMergedQuotePainters(quoteIntervals, cfg, alertLooks)
        painterHolder.painters = ArrayList<HyphenSpanPainter>(
            codeCardPainters.size + quotePainters.size + pillPainters.size + dividerPainters.size +
                (alertPainters?.size ?: 0)
        ).apply {
            addAll(codeCardPainters)
            addAll(quotePainters)
            addAll(pillPainters)
            addAll(dividerPainters)
            alertPainters?.let(::addAll)
        }
    }

    private fun TextFieldBuffer.applyVisualEdits(visualEdits: List<VisualEdit>) {
        val hasHeadingAnchor = visualEdits.any { it.isHeadingAnchor }
        if (hasHeadingAnchor) replace(0, 0, "\u200B")
        val adjustment = if (hasHeadingAnchor) 1 else 0
        for (i in visualEdits.lastIndex downTo 0) {
            val edit = visualEdits[i]
            if (edit.isHeadingAnchor) continue
            val safeStart = (edit.start + adjustment).coerceIn(0, length)
            val safeEnd = (edit.end + adjustment).coerceIn(safeStart, length)
            if (safeStart < length && safeEnd <= length && (safeStart < safeEnd || edit.start == edit.end)) {
                replace(safeStart, safeEnd, edit.replacement)
            }
        }
    }

    private fun TextFieldBuffer.applySyntaxHighlights(
        spanStart: Int,
        rawMarkdown: String,
        info: CodeFenceInfo,
        textLen: Int,
        visualIndex: VisualTransform.VisualOffsetIndex,
        highlighter: CodeHighlighter,
        activeHighlightKeys: MutableSet<HighlightCacheKey>?,
    ) {
        val bodyRange = CodeFenceUtils.extractBodyRange(rawMarkdown, info)
        if (bodyRange.isEmpty()) return
        val body = rawMarkdown.substring(bodyRange.first, bodyRange.last + 1)
        val key = HighlightCacheKey(info.language, body)
        activeHighlightKeys?.add(key)
        val highlights = highlightCache.getOrPut(key) { highlighter.highlight(body, info.language) }
        if (highlights.isEmpty()) return
        val bodyVisualStart = visualIndex.toVisual(spanStart + bodyRange.first).coerceIn(0, textLen)
        val bodyLen = body.length
        for (h in highlights) {
            val s = h.start.coerceIn(0, bodyLen)
            val e = h.end.coerceIn(s, bodyLen)
            if (s < e) {
                val vs = (bodyVisualStart + s).coerceIn(0, textLen)
                val ve = (bodyVisualStart + e).coerceIn(vs, textLen)
                if (vs < ve) addStyle(h.style, vs, ve)
            }
        }
    }

    /**
     * One painter for each quote: the lines that follow each other. [alertLooks] has the
     * style of each quote that is an alert, by where the quote starts on screen.
     */
    private fun buildMergedQuotePainters(
        intervals: List<Pair<Int, Int>>,
        cfg: HyphenStyleConfig,
        alertLooks: Map<Int, AlertStyle>?,
    ): List<HyphenSpanPainter> {
        if (intervals.isEmpty()) return emptyList()
        val sorted = intervals.sortedBy { it.first }
        val result = ArrayList<HyphenSpanPainter>(sorted.size)
        fun flush(s: Int, e: Int) {
            val look = alertLooks?.get(s)
            result += BlockQuoteSpanPainter(
                range = TextRange(s, e),
                barColor = look?.barColor?.takeOrElse { cfg.blockquote.barColor } ?: cfg.blockquote.barColor,
                barWidth = look?.barWidth?.takeOrElse { cfg.blockquote.barWidth } ?: cfg.blockquote.barWidth,
                barCornerRadius = cfg.blockquote.barCornerRadius,
                backgroundColor = look?.backgroundColor?.takeOrElse { cfg.blockquote.backgroundColor }
                    ?: cfg.blockquote.backgroundColor,
                backgroundCornerRadius = cfg.blockquote.cornerRadius,
            )
        }
        var curStart = sorted[0].first
        var curEnd = sorted[0].second
        for (i in 1 until sorted.size) {
            val (s, e) = sorted[i]
            if (s <= curEnd + 1) curEnd = maxOf(curEnd, e) else {
                flush(curStart, curEnd)
                curStart = s
                curEnd = e
            }
        }
        flush(curStart, curEnd)
        return result
    }

    private fun SpanStyle.withoutBackground(): SpanStyle =
        if (background == Color.Unspecified || background == Color.Transparent) this
        else copy(background = Color.Unspecified)
}

/**
 * Makes the one space shown for the `>` of an alert's first line as wide as the icon drawn
 * over it and a gap before the marker.
 */
private val AlertIconSlotStyle = SpanStyle(letterSpacing = 0.9.em)
