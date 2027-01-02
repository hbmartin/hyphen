package com.denser.hyphen.ui.internal

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.SubcomposeMeasureScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.denser.hyphen.markdown.MarkdownProcessor
import com.denser.hyphen.model.MarkdownTable
import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.model.TableAlignment
import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.ui.interaction.PassthroughKind
import com.denser.hyphen.ui.interaction.classifyPassthrough
import com.denser.hyphen.ui.style.HyphenStyleConfig
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * What a table's grid needs that is not drawing: the tables themselves, the text of their
 * cells, and where the caret goes when it meets one.
 */
internal object TableGrids {

    /** Tables taken apart, kept by their source, so that a table is read once while it does not change. */
    class Cache {
        private val tables = HashMap<String, MarkdownTable?>()

        /** The table [source] is, or null when it is none or another kind of raw block. */
        fun tableOf(source: String): MarkdownTable? {
            if (tables.containsKey(source)) return tables[source]
            if (tables.size >= MAX_TABLES) tables.clear()
            val table = if (classifyPassthrough(source) == PassthroughKind.Table) MarkdownTable.parse(source) else null
            tables[source] = table
            return table
        }
    }

    private const val MAX_TABLES = 256

    /**
     * Where the user's move of the caret from [before] to [after] ends, when it would go
     * into a table drawn as a grid; null when the move stands.
     *
     * A grid cannot show a caret, so a move into a table lands on its far side: on the line
     * under it when coming from above, at the end of the line over it when coming from
     * below. That is what the arrow keys need. A tap does not come here: the grid takes it. At the start and the end of the text, where there is no such line, the caret
     * lands on the table's edge, which shows its source. A selection that reaches into a
     * table from outside stands, and so does every move once the selection touches the
     * table: its source is shown then.
     */
    fun stepOver(text: CharSequence, spans: List<MarkupStyleRange>, before: TextRange, after: TextRange): TextRange? {
        val min = after.min
        val max = after.max
        for (i in spans.indices) {
            val span = spans[i]
            if (min < span.start || max > span.end) continue
            val raw = (span.style as? MarkupStyle.Passthrough)?.rawMarkdown ?: continue
            if (classifyPassthrough(raw) != PassthroughKind.Table || MarkdownTable.parse(raw) == null) continue
            if (before.max >= span.start && before.min <= span.end) return null
            val target = if (before.max < span.start) {
                if (span.end < text.length) span.end + 1 else span.end
            } else {
                if (span.start > 0) span.start - 1 else span.start
            }
            return TextRange(target)
        }
        return null
    }

    /** Stands before a cell's source when it is read, so that `# x` or `- x` in a cell is no block. */
    private const val SHIELD = "x "

    /**
     * The text of a cell as it is drawn: its Markdown read and its markers gone, bold as
     * bold. What the editor keeps as source elsewhere, such as an image, is shown as
     * written here too, and so is HTML such as `<br>`.
     */
    fun cellText(source: String, config: HyphenStyleConfig, isHeader: Boolean): AnnotatedString {
        if (source.isEmpty()) return AnnotatedString("")
        val read = try {
            // As the text of a file is read: a backslash before a marker is not shown.
            MarkdownProcessor.process(SHIELD + source, escapes = MarkdownProcessor.Escapes.FromFile)
        } catch (_: Exception) {
            null
        }
        val clean = read?.cleanText
        val text = if (clean != null && clean.startsWith(SHIELD)) clean.substring(SHIELD.length) else source
        val styles = ArrayList<AnnotatedString.Range<SpanStyle>>()
        if (isHeader && text.isNotEmpty()) styles += AnnotatedString.Range(config.tables.headerStyle, 0, text.length)
        if (read != null && text !== source) {
            for (span in read.newSpans) {
                val style = when (span.style) {
                    is MarkupStyle.Bold -> config.inline.bold
                    is MarkupStyle.Italic -> config.inline.italic
                    is MarkupStyle.Underline -> config.inline.underline
                    is MarkupStyle.Strikethrough -> config.inline.strikethrough
                    is MarkupStyle.Highlight -> config.inline.highlight
                    is MarkupStyle.InlineCode -> config.code.inlineStyle
                    is MarkupStyle.Link -> config.link
                    is MarkupStyle.Passthrough -> config.code.inlineStyle
                    else -> null
                } ?: continue
                val start = (span.start - SHIELD.length).coerceIn(0, text.length)
                val end = (span.end - SHIELD.length).coerceIn(0, text.length)
                if (start < end) styles += AnnotatedString.Range(style, start, end)
            }
        }
        return AnnotatedString(text, styles)
    }

    /** The text of every cell of [table]: the header first, then the rows. */
    fun cellTexts(table: MarkdownTable, config: HyphenStyleConfig): List<List<AnnotatedString>> {
        val out = ArrayList<List<AnnotatedString>>(table.rows.size + 1)
        out += table.header.map { cellText(it.source, config, isHeader = true) }
        for (row in table.rows) out += row.map { cellText(it.source, config, isHeader = false) }
        return out
    }
}

/** Which columns of a table are shown, when it is wider than the room it has. */
internal object TableColumns {

    /** The column after the last one shown from [first] on: as many as fit into [available], and at least one. */
    fun endFrom(widths: FloatArray, first: Int, available: Float): Int {
        if (first >= widths.size) return widths.size
        var used = widths[first]
        var end = first + 1
        while (end < widths.size && used + widths[end] <= available) {
            used += widths[end]
            end++
        }
        return end
    }

    /** The first column of the page before the one that starts at [first]. */
    fun previousFirst(widths: FloatArray, first: Int, available: Float): Int {
        var start = first.coerceIn(0, widths.size)
        if (start == 0) return 0
        start--
        var used = widths[start]
        while (start > 0 && used + widths[start - 1] <= available) {
            start--
            used += widths[start]
        }
        return start
    }

    /** True when all columns fit into [available]. */
    fun fit(widths: FloatArray, available: Float): Boolean = endFrom(widths, 0, available) == widths.size
}

/** The top and bottom of each source line of a table, measured from the top of its first line. */
@Immutable
internal class TableRowBounds(private val tops: IntArray, private val bottoms: IntArray) {
    val lines: Int get() = tops.size
    val height: Int get() = if (bottoms.isEmpty()) 0 else bottoms[bottoms.size - 1]
    fun top(line: Int): Int = tops[line]
    fun bottom(line: Int): Int = bottoms[line]

    override fun equals(other: Any?): Boolean =
        other is TableRowBounds && tops.contentEquals(other.tops) && bottoms.contentEquals(other.bottoms)

    override fun hashCode(): Int = tops.contentHashCode() * 31 + bottoms.contentHashCode()
}

/** How many rows of a table have each of their cells measured to find the width of its columns. */
private const val ROWS_MEASURED_FULLY = 100

/** The side of a button as a part of the height of the header, and its greatest size. */
private const val BUTTON_PART_OF_HEADER = 0.8f
private val ButtonMaxSide = 44.dp
private val ButtonGap = 4.dp
private val MinColumnTextWidth = 12.dp

/** The natural width of each column: its widest cell and the room around it, no wider than [cap]. */
private fun columnWidths(
    cells: List<List<AnnotatedString>>,
    columns: Int,
    measurer: TextMeasurer,
    style: TextStyle,
    padding: Int,
    minText: Int,
    cap: Float,
): FloatArray {
    val widths = FloatArray(columns) { (minText + 2 * padding).toFloat() }
    val longest = IntArray(columns)
    for (row in cells.indices) {
        val line = cells[row]
        for (column in 0 until minOf(columns, line.size)) {
            val text = line[column]
            if (text.isEmpty()) continue
            // Far down a long table only a cell longer than any before it is measured.
            if (row > ROWS_MEASURED_FULLY && text.length <= longest[column]) continue
            if (text.length > longest[column]) longest[column] = text.length
            val width = measurer.measure(text, style, softWrap = false, maxLines = 1).size.width + 2 * padding
            if (width > widths[column]) widths[column] = width.toFloat()
        }
    }
    for (column in 0 until columns) if (widths[column] > cap) widths[column] = cap
    return widths
}

/**
 * A table drawn as a grid, as large as its source lines.
 *
 * Each row is as tall as its source line, and the header is as tall as its own line and
 * the row of dashes under it. Text that does not fit into its cell ends in an ellipsis.
 * A table wider than [width] shows as many columns as fit, and two buttons page through
 * the rest. [onShowSource] is a third button.
 */
@Composable
internal fun TableGrid(
    table: MarkdownTable,
    rows: TableRowBounds,
    width: Int,
    textStyle: TextStyle,
    config: HyphenStyleConfig,
    firstColumn: Int,
    onPage: (Int) -> Unit,
    onShowSource: (() -> Unit)?,
) {
    val style = config.tables
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val cellStyle = remember(textStyle) { textStyle.copy(color = textStyle.color.takeOrElse { Color.Black }) }
    val cells = remember(table, config) { TableGrids.cellTexts(table, config) }

    val padding = with(density) { style.cellPadding.roundToPx() }
    val gap = with(density) { ButtonGap.roundToPx() }
    val headerBottom = if (rows.lines >= 2) rows.bottom(1) else rows.height
    val buttonSide = minOf((headerBottom * BUTTON_PART_OF_HEADER).roundToInt(), with(density) { ButtonMaxSide.roundToPx() })
    val buttonRoom = buttonSide + gap
    val sourceRoom = if (onShowSource != null) buttonRoom else 0

    val widths = remember(cells, cellStyle, density, padding, width, style.maxColumnWidthFraction) {
        val cap = (width * style.maxColumnWidthFraction.coerceIn(0.1f, 1f)).coerceAtLeast(1f)
        columnWidths(cells, table.columnCount, measurer, cellStyle, padding, with(density) { MinColumnTextWidth.roundToPx() }, cap)
    }
    val paged = !TableColumns.fit(widths, (width - sourceRoom).toFloat())
    val available = (width - sourceRoom - if (paged) 2 * buttonRoom else 0).coerceAtLeast(1).toFloat()
    val first = if (paged) firstColumn.coerceIn(0, table.columnCount - 1) else 0
    val end = TableColumns.endFrom(widths, first, available)
    val shown = FloatArray(end - first) { minOf(widths[first + it], available) }
    val gridWidth = shown.sum()
    val lineColor = style.lineColor.takeOrElse { cellStyle.color }
    val controlColor = style.controlColor.takeOrElse { lineColor }

    // A tap on the lines of the table is taken here, so that the text field under the
    // grid does not put the caret into source that is not shown.
    Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures(onTap = {}) }) {
        Box(
            Modifier.fillMaxSize().drawWithCache {
                val layouts = HashMap<Int, TextLayoutResult>()
                val stroke = style.lineWidth.toPx()
                val left = if (rtl) size.width - gridWidth else 0f
                onDrawBehind {
                    drawGrid(
                        table = table, rows = rows, cells = cells, first = first, shown = shown, left = left,
                        rtl = rtl, padding = padding, stroke = stroke, lineColor = lineColor,
                        moreBefore = first > 0, moreAfter = end < table.columnCount,
                        measurer = measurer, cellStyle = cellStyle, layouts = layouts,
                    )
                }
            },
        )

        val buttonY = ((headerBottom - buttonSide) / 2).coerceAtLeast(0)
        val buttons = (if (onShowSource != null) 1 else 0) + (if (paged) 2 else 0)
        // Next to the grid; or, for a table that is paged, at the far edge, so that each
        // button stays where it is from one page to the next.
        val firstAlong = if (paged) width - buttons * buttonRoom + gap else gridWidth.roundToInt() + gap
        var slot = 0
        fun place(): IntOffset {
            val along = firstAlong + slot * buttonRoom
            slot++
            return IntOffset(if (rtl) width - along - buttonSide else along, buttonY)
        }
        val side = with(density) { buttonSide.toDp() }
        if (onShowSource != null) {
            val at = place()
            TableButton(TableGlyph.Source, style.labels.showSource, controlColor, rtl, Modifier.offset { at }.size(side), onShowSource)
        }
        if (paged) {
            val back = place()
            val on = place()
            if (first > 0) {
                TableButton(TableGlyph.Back, style.labels.previousColumns, controlColor, rtl, Modifier.offset { back }.size(side)) {
                    onPage(TableColumns.previousFirst(widths, first, available))
                }
            }
            if (end < table.columnCount) {
                TableButton(TableGlyph.On, style.labels.nextColumns, controlColor, rtl, Modifier.offset { on }.size(side)) {
                    onPage(end)
                }
            }
        }
    }
}

private fun DrawScope.drawGrid(
    table: MarkdownTable,
    rows: TableRowBounds,
    cells: List<List<AnnotatedString>>,
    first: Int,
    shown: FloatArray,
    left: Float,
    rtl: Boolean,
    padding: Int,
    stroke: Float,
    lineColor: Color,
    moreBefore: Boolean,
    moreAfter: Boolean,
    measurer: TextMeasurer,
    cellStyle: TextStyle,
    layouts: HashMap<Int, TextLayoutResult>,
) {
    if (rows.lines < 2 || shown.isEmpty()) return
    val gridWidth = shown.sum()
    val right = left + gridWidth
    val height = rows.height.toFloat()
    val half = stroke / 2f
    val dashes = PathEffect.dashPathEffect(floatArrayOf(stroke * 3f, stroke * 3f))

    // The left edge of each column shown, in the order they are written: the first column
    // is on the right when the text runs from right to left.
    val edges = FloatArray(shown.size + 1)
    edges[0] = if (rtl) right else left
    for (i in shown.indices) edges[i + 1] = if (rtl) edges[i] - shown[i] else edges[i] + shown[i]

    // The frame. An edge past which there are more columns is dashed.
    val startX = if (rtl) right - half else left + half
    val endX = if (rtl) left + half else right - half
    drawLine(lineColor, Offset(left, half), Offset(right, half), stroke)
    drawLine(lineColor, Offset(left, height - half), Offset(right, height - half), stroke)
    drawLine(lineColor, Offset(startX, 0f), Offset(startX, height), stroke, pathEffect = if (moreBefore) dashes else null)
    drawLine(lineColor, Offset(endX, 0f), Offset(endX, height), stroke, pathEffect = if (moreAfter) dashes else null)
    for (i in 1 until shown.size) drawLine(lineColor, Offset(edges[i], 0f), Offset(edges[i], height), stroke)

    // The rule under the header, then one line over each row but the first.
    val headerBottom = rows.bottom(1).toFloat()
    drawLine(lineColor, Offset(left, headerBottom - stroke), Offset(right, headerBottom - stroke), stroke * 2f)
    for (line in 3 until rows.lines) {
        val y = rows.top(line).toFloat()
        drawLine(lineColor, Offset(left, y), Offset(right, y), stroke)
    }

    val lineHeight = (rows.bottom(0) - rows.top(0)).coerceAtLeast(1)
    for (row in cells.indices) {
        val line = if (row == 0) 0 else row + 1
        if (line >= rows.lines) break
        val top = rows.top(line).toFloat()
        val bottom = (if (row == 0) rows.bottom(1) else rows.bottom(line)).toFloat()
        val sourceHeight = if (row == 0) rows.bottom(0) - rows.top(0) else rows.bottom(line) - rows.top(line)
        val maxLines = (sourceHeight / lineHeight).coerceAtLeast(1)
        for (i in shown.indices) {
            val column = first + i
            val text = cells[row].getOrNull(column) ?: continue
            if (text.isEmpty()) continue
            val room = (shown[i] - 2 * padding).roundToInt().coerceAtLeast(1)
            val layout = layouts.getOrPut(row * table.columnCount + column) {
                measurer.measure(
                    text = text,
                    style = cellStyle,
                    overflow = TextOverflow.Ellipsis,
                    softWrap = maxLines > 1,
                    maxLines = maxLines,
                    constraints = Constraints(maxWidth = room),
                )
            }
            val cellLeft = minOf(edges[i], edges[i + 1])
            val textWidth = layout.size.width.toFloat()
            val x = when (table.alignments[column]) {
                TableAlignment.Left -> cellLeft + padding
                TableAlignment.Right -> cellLeft + shown[i] - padding - textWidth
                TableAlignment.Center -> cellLeft + (shown[i] - textWidth) / 2f
                TableAlignment.None -> if (rtl) cellLeft + shown[i] - padding - textWidth else cellLeft + padding
            }
            val y = top + ((bottom - top) - layout.size.height) / 2f
            drawText(layout, topLeft = Offset(x, ceil(y)))
        }
    }
}

private enum class TableGlyph { Source, Back, On }

/** A square button drawn as an outline with a sign in it. A tap on it does not take the focus from the text. */
@Composable
private fun TableButton(
    glyph: TableGlyph,
    label: String,
    color: Color,
    rtl: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .pointerHoverIcon(PointerIcon.Hand)
            // A node of its own: the text field would take a plain one into itself.
            .semantics(mergeDescendants = true) {
                contentDescription = label
                role = Role.Button
                onClick(label) {
                    onClick()
                    true
                }
            }
            .pointerInput(onClick) { detectTapGestures(onTap = { onClick() }) }
            .drawBehind {
                val side = size.minDimension
                val stroke = (side / 16f).coerceAtLeast(1f)
                drawRoundRect(
                    color = color,
                    topLeft = Offset(stroke / 2f, stroke / 2f),
                    size = Size(size.width - stroke, size.height - stroke),
                    cornerRadius = CornerRadius(side / 6f),
                    style = Stroke(stroke),
                )
                fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
                    drawLine(color, Offset(x1 * side, y1 * side), Offset(x2 * side, y2 * side), stroke * 1.3f, StrokeCap.Round)
                // A sign that points back points right where the text runs from right to left.
                val pointsLeft = (glyph == TableGlyph.Back) != rtl
                when (glyph) {
                    // Angle brackets with a slash between them: the table as it is written.
                    TableGlyph.Source -> {
                        line(0.34f, 0.36f, 0.20f, 0.50f)
                        line(0.20f, 0.50f, 0.34f, 0.64f)
                        line(0.66f, 0.36f, 0.80f, 0.50f)
                        line(0.80f, 0.50f, 0.66f, 0.64f)
                        line(0.56f, 0.30f, 0.44f, 0.70f)
                    }
                    TableGlyph.Back, TableGlyph.On -> if (pointsLeft) {
                        line(0.58f, 0.28f, 0.38f, 0.50f)
                        line(0.38f, 0.50f, 0.58f, 0.72f)
                    } else {
                        line(0.42f, 0.28f, 0.62f, 0.50f)
                        line(0.62f, 0.50f, 0.42f, 0.72f)
                    }
                }
            },
    )
}

/**
 * Subcomposes a grid for each table that is shown as one, and says where it goes.
 *
 * A table whose source is shown, because the selection touches it, gets none. The
 * coordinates are those of the text before scrolling, as for the code block slots.
 */
internal fun SubcomposeMeasureScope.subcomposeTableGrids(
    state: HyphenTextState,
    layoutResult: TextLayoutResult,
    visualIndex: VisualTransform.VisualOffsetIndex,
    tables: TableGrids.Cache,
    config: HyphenStyleConfig,
    textStyle: TextStyle,
    revealed: Set<Pair<Int, Int>>,
    pages: SnapshotStateMap<Int, Int>,
    scrollY: Int,
    viewportHeight: Int,
    cullVertically: Boolean,
    enabled: Boolean,
    onShowSource: (tableStart: Int) -> Unit,
): List<PlacedCodeSlot> {
    val textLen = layoutResult.layoutInput.text.length
    val layoutWidth = layoutResult.size.width
    if (textLen == 0 || layoutWidth <= 0) return emptyList()
    var placed: ArrayList<PlacedCodeSlot>? = null
    var ordinal = -1
    val spans = state.spans
    for (i in spans.indices) {
        val span = spans[i]
        val raw = (span.style as? MarkupStyle.Passthrough)?.rawMarkdown ?: continue
        if (classifyPassthrough(raw) != PassthroughKind.Table) continue
        val table = tables.tableOf(raw) ?: continue
        ordinal++
        if ((span.start to span.end) in revealed) continue

        // A table that is not on screen needs no grid, and none of its lines looked up.
        val tableTop = layoutResult.getLineTop(
            layoutResult.getLineForOffset(visualIndex.toVisual(span.start).coerceIn(0, textLen - 1)),
        )
        if (cullVertically) {
            val tableBottom = layoutResult.getLineBottom(
                layoutResult.getLineForOffset(visualIndex.toVisual(span.end).coerceIn(0, textLen)),
            )
            if (tableBottom < scrollY || tableTop > scrollY + viewportHeight) continue
        }

        // The box of each source line: the header, the row of dashes, then the rows.
        val lines = 2 + table.rows.size
        val tops = IntArray(lines)
        val bottoms = IntArray(lines)
        var lineStart = 0
        for (line in 0 until lines) {
            val lineEnd = raw.indexOf('\n', lineStart).let { if (it == -1) raw.length else it }
            val from = visualIndex.toVisual(span.start + lineStart).coerceIn(0, textLen - 1)
            val to = visualIndex.toVisual(span.start + lineEnd).coerceIn(0, textLen)
            tops[line] = (layoutResult.getLineTop(layoutResult.getLineForOffset(from)) - tableTop).roundToInt()
            bottoms[line] = (layoutResult.getLineBottom(layoutResult.getLineForOffset(to)) - tableTop).roundToInt()
            lineStart = (lineEnd + 1).coerceAtMost(raw.length)
        }
        val rows = TableRowBounds(tops, bottoms)
        if (rows.height <= 0) continue

        val index = ordinal
        val start = span.start
        val measurables = subcompose("tbl_$index") {
            TableGrid(
                table = table,
                rows = rows,
                width = layoutWidth,
                textStyle = textStyle,
                config = config,
                firstColumn = pages[index] ?: 0,
                onPage = { pages[index] = it },
                onShowSource = if (enabled) {
                    { onShowSource(start) }
                } else null,
            )
        }
        val placeable = measurables.firstOrNull()?.measure(Constraints.fixed(layoutWidth, rows.height)) ?: continue
        (placed ?: ArrayList<PlacedCodeSlot>().also { placed = it }).add(PlacedCodeSlot(placeable, 0, tableTop.roundToInt()))
    }
    return placed ?: emptyList()
}
