package com.denser.hyphen.ui.internal

import com.denser.hyphen.markdown.Alerts
import com.denser.hyphen.model.AlertRange
import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.model.StyleSets
import com.denser.hyphen.state.BlockStyleManager

internal data class VisualEdit(
    val start: Int,
    val end: Int,
    val replacement: String,
) {
    val isHeadingAnchor: Boolean
        get() = start == 0 && end == 0 && replacement == "\u200B"

    val isZeroWidthInsert: Boolean
        get() = start == end && (replacement == "\u200B" || replacement == "\u200E")
}

/**
 * Remembers the visual edits of the text last shown.
 *
 * The field asks how its text is to be shown whenever anything about it changes, the
 * place of the caret included. With the same text and the same styles the answer is the
 * same, so it is worked out once and kept until one of them changes.
 */
internal class VisualEditCache {
    private var text: CharSequence? = null
    private var spansVersion = -1
    private var bulletMarker: Char? = null
    private var alertIcons = false

    var edits: List<VisualEdit> = emptyList()
        private set

    /** The alerts of the text last shown. */
    var alerts: List<AlertRange> = emptyList()
        private set
    var index: VisualTransform.VisualOffsetIndex = VisualTransform.VisualOffsetIndex(emptyList())
        private set

    /** How often the edits were worked out: for tests. */
    var builds: Int = 0
        private set

    /**
     * Makes [edits] and [index] those of [text] with [spans]. [text] must not change
     * afterwards: the text field hands out such a copy. [spansVersion] must change whenever
     * [spans] do. With [alertIcons] the first line of an alert gets room for its icon.
     */
    fun update(
        text: CharSequence,
        spans: List<MarkupStyleRange>,
        spansVersion: Int,
        bulletMarker: Char?,
        alertIcons: Boolean = false,
    ) {
        val known = this.text
        if (known != null && this.spansVersion == spansVersion && this.bulletMarker == bulletMarker &&
            this.alertIcons == alertIcons && (known === text || known.contentEquals(text))
        ) {
            return
        }
        alerts = Alerts.find(text, spans)
        edits = VisualTransform.buildEdits(text, spans, bulletMarker, if (alertIcons) alerts else emptyList())
        index = VisualTransform.VisualOffsetIndex(edits)
        this.text = text
        this.spansVersion = spansVersion
        this.bulletMarker = bulletMarker
        this.alertIcons = alertIcons
        builds++
    }
}

internal object VisualTransform {

    /**
     * What is shown in the place of the `>` of an alert's first line when its icon is drawn:
     * one space, which the icon is drawn over. It is as long as what any other quote line
     * shows there, so a place in the text is the same place on screen with or without icons.
     */
    const val ALERT_ICON_SLOT = " "

    /**
     * The edits that turn [text] into what is shown. [iconAlerts] are the alerts whose first
     * line gets room for an icon.
     */
    fun buildEdits(
        text: CharSequence,
        spans: List<MarkupStyleRange>,
        bulletMarker: Char? = null,
        iconAlerts: List<AlertRange> = emptyList(),
    ): List<VisualEdit> = withLineEndSpaces(text, buildSpanEdits(text, spans, bulletMarker, iconAlerts))

    /**
     * Shows a space at the end of a line as a non-breaking space, so that it takes up room
     * and the line wraps with it. Only what is drawn changes: the text keeps the space, and
     * a space that another edit already replaces is left to that edit.
     */
    private fun withLineEndSpaces(text: CharSequence, edits: List<VisualEdit>): List<VisualEdit> {
        var merged: ArrayList<VisualEdit>? = null
        var next = 0
        var lineEnd = indexOfNewline(text, 0)
        while (true) {
            val end = if (lineEnd == -1) text.length else lineEnd
            val at = end - 1
            if (at >= 0 && text[at] == ' ') {
                while (next < edits.size && edits[next].end <= at) {
                    merged?.add(edits[next])
                    next++
                }
                val covered = next < edits.size && edits[next].start <= at
                if (!covered) {
                    val list = merged ?: ArrayList<VisualEdit>(edits.size + 4).also { list ->
                        for (i in 0 until next) list.add(edits[i])
                        merged = list
                    }
                    list.add(VisualEdit(at, at + 1, "\u00A0"))
                }
            }
            if (lineEnd == -1) break
            lineEnd = indexOfNewline(text, lineEnd + 1)
        }
        val list = merged ?: return edits
        while (next < edits.size) {
            list.add(edits[next])
            next++
        }
        return list
    }

    private fun indexOfNewline(text: CharSequence, from: Int): Int {
        for (i in from until text.length) if (text[i] == '\n') return i
        return -1
    }

    private fun buildSpanEdits(
        text: CharSequence,
        spans: List<MarkupStyleRange>,
        bulletMarker: Char?,
        iconAlerts: List<AlertRange>,
    ): List<VisualEdit> {
        if (spans.isEmpty()) return emptyList()
        var edits: MutableList<VisualEdit>? = null
        fun addEdit(edit: VisualEdit) {
            val list = edits ?: ArrayList<VisualEdit>().also { edits = it }
            list.add(edit)
        }
        var hasHeadingAnchor = false
        for (span in spans) {
            if (!hasHeadingAnchor && span.start == 0 && span.style in StyleSets.allHeadings) {
                hasHeadingAnchor = true
                addEdit(VisualEdit(0, 0, "\u200B"))
            }
            when (span.style) {
                is MarkupStyle.BulletList -> if (bulletMarker != null) {
                    val markerPos = span.start + BlockStyleManager.leadingIndentLength(text, span.start, span.end)
                    val ch = text.getOrNull(markerPos)
                    if (ch == '-' || ch == '*' || ch == '+') {
                        addEdit(VisualEdit(markerPos, markerPos + 1, bulletMarker.toString()))
                    }
                }
                is MarkupStyle.CheckboxUnchecked, is MarkupStyle.CheckboxChecked -> {
                    // Two spaces stand in for the checkbox, which is drawn over them. A
                    // bullet is hidden with it; a number stays in front of it.
                    val slotStart = BlockStyleManager.checkboxSlotStart(text, span.start, span.end)
                    val prefixEnd = BlockStyleManager.checkboxPrefixEnd(text, span.start, span.end)
                    if (prefixEnd > slotStart) addEdit(VisualEdit(slotStart, prefixEnd, "  "))
                }
                is MarkupStyle.Blockquote -> {
                    val next = text.getOrNull(span.start + 1)
                    val prefixLen = if (next == ' ') 2 else 1
                    val shown = if (iconAlerts.any { it.start == span.start }) ALERT_ICON_SLOT else "\u200B"
                    addEdit(VisualEdit(span.start, span.start + prefixLen, shown))
                }
                is MarkupStyle.Mention -> {
                    val first = text.getOrNull(span.start)
                    if (first == '@' || first == '#' || first == '{') {
                        addEdit(VisualEdit(span.start, span.start, "\u200E"))
                    }
                }
                else -> {}
            }
        }
        val result = edits ?: return emptyList()
        if (result.size > 1) {
            result.sortWith(compareBy<VisualEdit> { it.start }.thenByDescending { it.isHeadingAnchor })
        }
        return result
    }

    private val EMPTY_EDITS = emptyArray<VisualEdit>()
    private val EMPTY_INT_ARRAY = IntArray(0)

    internal class VisualOffsetIndex(edits: List<VisualEdit>) {
        private val headingDelta: Int
        private val nonHeading: Array<VisualEdit>
        private val maxEnds: IntArray
        private val prefixDeltas: IntArray

        init {
            if (edits.isEmpty()) {
                headingDelta = 0
                nonHeading = EMPTY_EDITS
                maxEnds = EMPTY_INT_ARRAY
                prefixDeltas = EMPTY_INT_ARRAY
            } else {
                var hDelta = 0
                var list: ArrayList<VisualEdit>? = null
                for (edit in edits) {
                    if (edit.isHeadingAnchor) {
                        hDelta += 1
                    } else {
                        if (list == null) list = ArrayList(edits.size)
                        list.add(edit)
                    }
                }
                headingDelta = hDelta
                if (list == null) {
                    nonHeading = EMPTY_EDITS
                    maxEnds = EMPTY_INT_ARRAY
                    prefixDeltas = EMPTY_INT_ARRAY
                } else {
                    nonHeading = list.toTypedArray()
                    val n = nonHeading.size
                    maxEnds = IntArray(n)
                    prefixDeltas = IntArray(n + 1)
                    var maxEnd = Int.MIN_VALUE
                    var delta = 0
                    for (i in 0 until n) {
                        val e = nonHeading[i]
                        if (e.end > maxEnd) maxEnd = e.end
                        maxEnds[i] = maxEnd
                        delta += editDelta(e, Int.MAX_VALUE)
                        prefixDeltas[i + 1] = delta
                    }
                }
            }
        }

        fun toVisual(originalOffset: Int): Int {
            val n = nonHeading.size
            if (n == 0) return originalOffset + headingDelta

            var lo = 0
            var hi = n - 1
            var completed = -1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                if (maxEnds[mid] < originalOffset || (maxEnds[mid] == originalOffset && nonHeading[mid].start <= originalOffset)) {
                    completed = mid
                    lo = mid + 1
                } else {
                    hi = mid - 1
                }
            }

            var visualOffset = originalOffset + headingDelta + prefixDeltas[completed + 1]
            var i = completed + 1
            while (i < n && nonHeading[i].start <= originalOffset) {
                visualOffset += editDelta(nonHeading[i], originalOffset)
                i++
            }
            return visualOffset
        }
    }

    fun buildIndex(
        text: CharSequence,
        spans: List<MarkupStyleRange>,
        bulletMarker: Char? = null,
    ): VisualOffsetIndex =
        VisualOffsetIndex(buildEdits(text, spans, bulletMarker))

    fun toVisual(originalOffset: Int, edits: List<VisualEdit>): Int {
        var visualOffset = originalOffset
        for (edit in edits) {
            visualOffset += if (edit.isHeadingAnchor) 1 else editDelta(edit, originalOffset)
        }
        return visualOffset
    }

    private fun editDelta(edit: VisualEdit, originalOffset: Int): Int = when {
        edit.start == edit.end -> {
            if (originalOffset >= edit.start) edit.replacement.length else 0
        }
        edit.replacement == "  " && edit.end - edit.start == 6 -> {
            if (edit.start < originalOffset) {
                val chars = (originalOffset - edit.start).coerceAtMost(6)
                -when {
                    chars >= 6 -> 4
                    chars >= 3 -> chars - 1
                    else -> chars
                }
            } else 0
        }
        else -> {
            if (edit.start < originalOffset) {
                val prefixLen = edit.end - edit.start
                val chars = (originalOffset - edit.start).coerceAtMost(prefixLen)
                -(chars - edit.replacement.length).coerceAtLeast(0)
            } else 0
        }
    }

    fun plainCopiedText(
        text: String,
        spans: List<MarkupStyleRange>,
        start: Int,
        end: Int,
        bulletMarker: Char? = null,
    ): String {
        val edits = buildEdits(text, spans, bulletMarker).filterNot { it.isZeroWidthInsert }
        val builder = StringBuilder(end - start)
        var index = start
        for (edit in edits) {
            if (edit.end <= index) continue
            if (edit.start >= end) break
            if (edit.start > index) builder.appendRange(text, index, edit.start)
            builder.append(edit.replacement.filterNot { it == '\u200B' || it == '\u200E' })
            index = edit.end
        }
        if (index < end) builder.appendRange(text, index, end)
        return builder.toString()
    }
}
