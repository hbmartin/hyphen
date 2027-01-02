package com.denser.hyphen.ui.internal

import androidx.compose.ui.graphics.isSpecified
import androidx.compose.foundation.ScrollState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.denser.hyphen.model.AlertType
import com.denser.hyphen.ui.style.DividerLineStyle
import com.denser.hyphen.ui.style.DividerStyle

/** Extra draw padding outside the inner text layout box, used to expand `clipRect` safely. */
internal class DrawSlop(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    companion object {
        val Zero = DrawSlop(0f, 0f, 0f, 0f)
    }
}

/**
 * Draws background/chrome shapes behind text inside [drawSpanPainters].
 * Coordinates are translated to the inner text origin (`contentPaddingPx` from the outer edge).
 */
internal interface HyphenSpanPainter {
    val range: TextRange
    fun DrawScope.draw(layoutResult: TextLayoutResult, sharedPath: Path, contentPaddingPx: Float = 0f)
    fun DrawScope.draw(
        layoutResult: TextLayoutResult,
        sharedPath: Path,
        contentPaddingPx: Float,
        fontSizeSpans: List<AnnotatedString.Range<SpanStyle>>,
    ) = draw(layoutResult, sharedPath, contentPaddingPx)
    fun DrawScope.drawSlop(contentPaddingPx: Float = 0f): DrawSlop = DrawSlop.Zero
}

internal class SpanPainterHolder {
    var painters: List<HyphenSpanPainter> = emptyList()
    val sharedPath: Path = Path()
    var visualIndex: VisualTransform.VisualOffsetIndex? = null
    var visualIndexSpansVersion: Int = -1
    var visualIndexRawTextLen: Int = -1

    /** The tables of the text, taken apart once each: for the styles and for the grids. */
    val tables: TableGrids.Cache = TableGrids.Cache()
    private var cachedFontSizeText: AnnotatedString? = null
    private var cachedFontSizeSpans: List<AnnotatedString.Range<SpanStyle>> = emptyList()

    fun fontSizeSpansFor(text: AnnotatedString): List<AnnotatedString.Range<SpanStyle>> {
        if (cachedFontSizeText !== text) {
            cachedFontSizeText = text
            var filtered: ArrayList<AnnotatedString.Range<SpanStyle>>? = null
            val all = text.spanStyles
            for (i in all.indices) {
                val r = all[i]
                val fs = r.item.fontSize
                if (fs.isSp || fs.isEm) {
                    if (filtered == null) filtered = ArrayList()
                    filtered.add(r)
                }
            }
            cachedFontSizeSpans = filtered ?: emptyList()
        }
        return cachedFontSizeSpans
    }
}

internal class RoundedCornerSpanPainter(
    override val range: TextRange,
    private val backgroundColor: Color,
    private val cornerRadius: TextUnit,
    private val horizontalPadding: TextUnit = 0.sp,
    private val verticalPadding: TextUnit = 0.sp,
    private val fullParagraph: Boolean = false,
    /** The colour of a line drawn around the shape; unspecified draws none. */
    private val borderColor: Color = Color.Unspecified,
    private val borderWidth: Dp = 1.dp,
) : HyphenSpanPainter {

    /** Fills the shape in [path] and draws its border, each only when it has a colour to show. */
    private fun DrawScope.paint(path: Path) {
        if (backgroundColor.isSpecified && backgroundColor != Color.Transparent) {
            drawPath(path, backgroundColor, style = Fill)
        }
        if (borderColor.isSpecified && borderColor != Color.Transparent) {
            drawPath(path, borderColor, style = Stroke(width = borderWidth.toPx().coerceAtLeast(1f)))
        }
    }

    override fun DrawScope.draw(layoutResult: TextLayoutResult, sharedPath: Path, contentPaddingPx: Float) {
        draw(layoutResult, sharedPath, contentPaddingPx, layoutResult.layoutInput.text.spanStyles)
    }

    override fun DrawScope.draw(
        layoutResult: TextLayoutResult,
        sharedPath: Path,
        contentPaddingPx: Float,
        fontSizeSpans: List<AnnotatedString.Range<SpanStyle>>,
    ) {
        val textLen = layoutResult.layoutInput.text.length
        if (textLen == 0) return
        val start = range.start.coerceIn(0, textLen - 1)
        val end = range.end.coerceIn(start, textLen)
        if (start >= end) return

        val radius = CornerRadius(cornerRadius.toPx())
        val hPad = horizontalPadding.toPx()
        val vPad = verticalPadding.toPx()

        if (fullParagraph) {
            val startLine = layoutResult.getLineForOffset(start)
            val endLine = layoutResult.getLineForOffset((end - 1).coerceAtLeast(start))
            val top = layoutResult.getLineTop(startLine) - vPad
            val bottom = layoutResult.getLineBottom(endLine) + vPad
            // A border is kept inside the editor's side padding, where a fill may run to
            // the edge: a border that is cut off at the sides is no border.
            val reach = if (borderColor.isSpecified) {
                minOf(hPad, contentPaddingPx - borderWidth.toPx().coerceAtLeast(1f)).coerceAtLeast(0f)
            } else {
                hPad
            }
            sharedPath.rewind()
            sharedPath.addRoundRect(
                RoundRect(
                    rect = Rect(-reach, top, layoutResult.size.width.toFloat() + reach, bottom),
                    cornerRadius = radius,
                )
            )
            paint(sharedPath)
            return
        }

        val boxes = computeSpanLineBoxes(layoutResult, start, end, fontSizeSpans)
        for (i in boxes.indices) {
            val box = boxes[i]
            sharedPath.rewind()
            sharedPath.addRoundRect(
                RoundRect(
                    rect = Rect(
                        left = box.left - hPad,
                        top = box.top - vPad,
                        right = box.right + hPad,
                        bottom = box.bottom + vPad,
                    ),
                    topLeft = if (i == 0) radius else CornerRadius.Zero,
                    bottomLeft = if (i == 0) radius else CornerRadius.Zero,
                    topRight = if (i == boxes.lastIndex) radius else CornerRadius.Zero,
                    bottomRight = if (i == boxes.lastIndex) radius else CornerRadius.Zero,
                )
            )
            paint(sharedPath)
        }
    }

    override fun DrawScope.drawSlop(contentPaddingPx: Float): DrawSlop {
        // Half of a border lies outside the shape it is drawn around.
        val border = if (borderColor.isSpecified) borderWidth.toPx().coerceAtLeast(1f) / 2f + 1f else 0f
        val h = horizontalPadding.toPx() + border
        val v = verticalPadding.toPx() + border
        return DrawSlop(left = h, top = v, right = h, bottom = v)
    }
}

/**
 * Draws a blockquote indicator bar in the start `horizontalPadding` gutter (mirrored in RTL)
 * and an optional background extending symmetrically into both horizontal gutters.
 */
internal class BlockQuoteSpanPainter(
    override val range: TextRange,
    private val barColor: Color,
    private val barWidth: Dp,
    private val barCornerRadius: Dp,
    private val backgroundColor: Color,
    private val backgroundCornerRadius: Dp,
) : HyphenSpanPainter {

    override fun DrawScope.draw(layoutResult: TextLayoutResult, sharedPath: Path, contentPaddingPx: Float) {
        val textLen = layoutResult.layoutInput.text.length
        if (textLen == 0) return
        val start = range.start.coerceIn(0, textLen - 1)
        val end = range.end.coerceIn(start, textLen)
        val startLine = layoutResult.getLineForOffset(start)
        val endLine = layoutResult.getLineForOffset((end - 1).coerceAtLeast(start))

        val top = layoutResult.getLineTop(startLine)
        val bottom = layoutResult.getLineBottom(endLine)
        val height = (bottom - top).coerceAtLeast(0f)
        val width = layoutResult.size.width.toFloat()
        val isRtl = layoutResult.getParagraphDirection(start) == ResolvedTextDirection.Rtl

        if (backgroundColor != Color.Transparent) {
            val bgRadius = backgroundCornerRadius.toPx()
            drawRoundRect(
                color = backgroundColor,
                topLeft = Offset(-contentPaddingPx, top),
                size = Size(width + contentPaddingPx * 2f, height),
                cornerRadius = CornerRadius(bgRadius, bgRadius),
            )
        }

        val bw = barWidth.toPx()
        val br = barCornerRadius.toPx()
        val barX = if (isRtl) (width + contentPaddingPx - bw).coerceAtLeast(0f) else -contentPaddingPx
        drawRoundRect(
            color = barColor,
            topLeft = Offset(barX, top),
            size = Size(bw, height),
            cornerRadius = CornerRadius(br, br),
        )
    }

    override fun DrawScope.drawSlop(contentPaddingPx: Float): DrawSlop =
        DrawSlop(left = contentPaddingPx, top = 0f, right = contentPaddingPx, bottom = 0f)
}

/**
 * Draws the icon of an alert over the one character that keeps room for it at the start of
 * the alert's first line. The icons are plain outlines, so they need no font and no colour.
 */
internal class AlertIconSpanPainter(
    override val range: TextRange,
    private val type: AlertType,
    private val color: Color,
) : HyphenSpanPainter {

    override fun DrawScope.draw(layoutResult: TextLayoutResult, sharedPath: Path, contentPaddingPx: Float) =
        draw(layoutResult, sharedPath, contentPaddingPx, emptyList())

    override fun DrawScope.draw(
        layoutResult: TextLayoutResult,
        sharedPath: Path,
        contentPaddingPx: Float,
        fontSizeSpans: List<AnnotatedString.Range<SpanStyle>>,
    ) {
        val textLen = layoutResult.layoutInput.text.length
        if (textLen == 0) return
        val at = range.start.coerceIn(0, textLen - 1)
        val line = layoutResult.getLineForOffset(at)
        val lineTop = layoutResult.getLineTop(line)
        val lineBottom = layoutResult.getLineBottom(line)
        val fontPx = resolveSpanFontSizePx(layoutResult, fontSizeSpans, at, at + 1)
        // About as tall as a capital letter, and standing on the line the text stands on.
        val side = if (fontPx != null) fontPx * ICON_SIDE_EM else (lineBottom - lineTop) * 0.6f
        if (side < MIN_ICON_SIDE_PX) return
        val bottom = if (fontPx != null) {
            minOf(lineBottom, layoutResult.getLineBaseline(line) + side * 0.08f)
        } else {
            (lineTop + lineBottom + side) / 2f
        }
        val edge = layoutResult.getHorizontalPosition(at, usePrimaryDirection = true)
        val rtl = layoutResult.getParagraphDirection(at) == ResolvedTextDirection.Rtl
        val left = if (rtl) edge - side else edge
        val ink = color.takeOrElse { layoutResult.layoutInput.style.color.takeOrElse { Color.Black } }
        drawAlertIcon(type, left, bottom - side, side, ink, sharedPath)
    }

    companion object {
        /** The side of the icon's box, in the size of the text. */
        const val ICON_SIDE_EM = 0.82f
        private const val MIN_ICON_SIDE_PX = 4f
    }
}

/**
 * Draws the icon of [type] into the square of [side] pixels at [left], [top].
 *
 * Note: an `i` in a circle. Tip: a light bulb. Important: an exclamation mark in a speech
 * bubble. Warning: one in a triangle. Caution: one in an octagon.
 */
private fun DrawScope.drawAlertIcon(type: AlertType, left: Float, top: Float, side: Float, color: Color, path: Path) {
    val line = (side * 0.09f).coerceAtLeast(1f)
    val outline = Stroke(width = line, cap = StrokeCap.Round, join = StrokeJoin.Round)
    fun at(x: Float, y: Float) = Offset(left + x * side, top + y * side)
    fun stroke(fromX: Float, fromY: Float, toX: Float, toY: Float, width: Float = line) =
        drawLine(color, at(fromX, fromY), at(toX, toY), strokeWidth = width, cap = StrokeCap.Round)
    fun dot(x: Float, y: Float) = drawCircle(color, radius = line * 0.8f, center = at(x, y))
    fun exclamation(top: Float, bottom: Float) {
        stroke(0.5f, top, 0.5f, bottom - 0.22f, line * 1.15f)
        dot(0.5f, bottom)
    }
    fun shape(vararg points: Float) {
        path.rewind()
        path.moveTo(left + points[0] * side, top + points[1] * side)
        var i = 2
        while (i < points.size) {
            path.lineTo(left + points[i] * side, top + points[i + 1] * side)
            i += 2
        }
        path.close()
        drawPath(path, color, style = outline)
    }
    // Shapes are drawn inside the box by half a line, so the outline stays in it.
    val inset = line / 2f / side
    when (type) {
        AlertType.Note -> {
            drawCircle(color, radius = side / 2f - line / 2f, center = at(0.5f, 0.5f), style = outline)
            dot(0.5f, 0.29f)
            stroke(0.5f, 0.47f, 0.5f, 0.73f, line * 1.15f)
        }
        AlertType.Tip -> {
            drawCircle(color, radius = side * 0.37f - line / 2f, center = at(0.5f, 0.37f), style = outline)
            stroke(0.36f, 0.85f, 0.64f, 0.85f)
            stroke(0.42f, 0.98f - inset, 0.58f, 0.98f - inset)
        }
        AlertType.Important -> {
            drawRoundRect(
                color = color,
                topLeft = at(inset, 0.06f),
                size = Size(side * (1f - 2f * inset), side * 0.70f),
                cornerRadius = CornerRadius(side * 0.14f, side * 0.14f),
                style = outline,
            )
            stroke(0.28f, 0.76f, 0.28f, 0.97f - inset)
            stroke(0.28f, 0.97f - inset, 0.50f, 0.76f)
            exclamation(0.21f, 0.60f)
        }
        AlertType.Warning -> {
            shape(0.5f, 0.07f, 1f - inset, 0.93f, inset, 0.93f)
            exclamation(0.38f, 0.78f)
        }
        AlertType.Caution -> {
            val near = 0.30f
            val far = 1f - near
            shape(
                near, inset, far, inset, 1f - inset, near, 1f - inset, far,
                far, 1f - inset, near, 1f - inset, inset, far, inset, near,
            )
            exclamation(0.24f, 0.74f)
        }
    }
}

internal class ThematicBreakSpanPainter(
    override val range: TextRange,
    private val style: DividerStyle,
) : HyphenSpanPainter {

    override fun DrawScope.draw(layoutResult: TextLayoutResult, sharedPath: Path, contentPaddingPx: Float) {
        val textLen = layoutResult.layoutInput.text.length
        if (textLen == 0) return
        val start = range.start.coerceIn(0, textLen - 1)
        val line = layoutResult.getLineForOffset(start)
        val centerY = (layoutResult.getLineTop(line) + layoutResult.getLineBottom(line)) / 2f
        val strokeWidth = style.thickness.toPx()
        if (strokeWidth <= 0f) return
        val inset = style.horizontalInset.toPx().coerceAtLeast(0f)
        val capRadius = strokeWidth / 2f
        val startX = inset + capRadius
        val endX = layoutResult.size.width.toFloat() - inset - capRadius
        if (endX <= startX) return

        val effect = style.pathEffect ?: when (style.lineStyle) {
            DividerLineStyle.Solid -> null
            DividerLineStyle.Dashed -> PathEffect.dashPathEffect(floatArrayOf(strokeWidth * 4f, strokeWidth * 3f))
            DividerLineStyle.Dotted -> PathEffect.dashPathEffect(floatArrayOf(0.01f, strokeWidth * 3f))
        }

        drawLine(
            color = style.color,
            start = Offset(startX, centerY),
            end = Offset(endX, centerY),
            strokeWidth = strokeWidth,
            cap = StrokeCap.Round,
            pathEffect = effect,
        )
    }
}

/** Viewport-culled `drawBehind` pass for all [HyphenSpanPainter]s emitted by the output transformation. */
internal fun Modifier.drawSpanPainters(
    holder: SpanPainterHolder,
    textLayoutResult: () -> TextLayoutResult?,
    scrollState: ScrollState,
    horizontalPadding: Dp = 8.dp,
    isSingleLine: Boolean = false,
): Modifier = this.drawBehind {
    val layout = textLayoutResult() ?: return@drawBehind
    val painters = holder.painters
    if (painters.isEmpty()) return@drawBehind
    val textLen = layout.layoutInput.text.length
    if (textLen == 0) return@drawBehind

    val scrollX = if (isSingleLine) scrollState.value else 0
    val scrollY = if (isSingleLine) 0 else scrollState.value
    val visibleTop = scrollY.toFloat()
    val visibleBottom = visibleTop + size.height
    val contentLeft = horizontalPadding.toPx()
    val contentRight = (size.width - contentLeft).coerceAtLeast(contentLeft)
    val fontSizeSpans = holder.fontSizeSpansFor(layout.layoutInput.text)

    for (i in painters.indices) {
        val painter = painters[i]
        val start = painter.range.start.coerceIn(0, textLen - 1)
        val end = painter.range.end.coerceIn(start, textLen)
        val startLine = layout.getLineForOffset(start)
        val endLine = layout.getLineForOffset((end - 1).coerceAtLeast(start))
        if (layout.getLineBottom(endLine) < visibleTop || layout.getLineTop(startLine) > visibleBottom) {
            continue
        }

        val slop = with(painter) { drawSlop(contentLeft) }
        clipRect(
            left = (contentLeft - slop.left).coerceAtLeast(0f),
            top = -slop.top,
            right = (contentRight + slop.right).coerceAtMost(size.width),
            bottom = size.height + slop.bottom,
        ) {
            translate(left = contentLeft - scrollX, top = -scrollY.toFloat()) {
                with(painter) { draw(layout, holder.sharedPath, contentLeft, fontSizeSpans) }
            }
        }
    }
}

private fun DrawScope.computeSpanLineBoxes(
    layoutResult: TextLayoutResult,
    start: Int,
    end: Int,
    fontSizeSpans: List<AnnotatedString.Range<SpanStyle>>,
): List<Rect> {
    val firstLine = layoutResult.getLineForOffset(start)
    val lastLine = layoutResult.getLineForOffset((end - 1).coerceAtLeast(start))
    val result = ArrayList<Rect>(lastLine - firstLine + 1)
    val layoutText = layoutResult.layoutInput.text.text

    for (line in firstLine..lastLine) {
        val rawLineStart = layoutResult.getLineStart(line)
        val rawLineEndExcl = layoutResult.getLineEnd(line, visibleEnd = true)
        val lineStart = maxOf(start, rawLineStart)
        val lineEndExcl = minOf(end, rawLineEndExcl)
        if (lineStart >= lineEndExcl) continue

        val lineTop = layoutResult.getLineTop(line)
        val lineBottom = layoutResult.getLineBottom(line)
        val baseline = layoutResult.getLineBaseline(line)
        val fontSizePx = resolveSpanFontSizePx(layoutResult, fontSizeSpans, lineStart, lineEndExcl)
        val top = if (fontSizePx != null) maxOf(lineTop, baseline - fontSizePx * 0.88f) else lineTop
        val bottom = if (fontSizePx != null) minOf(lineBottom, baseline + fontSizePx * 0.24f) else lineBottom

        val lastChar = (lineEndExcl - 1).coerceAtLeast(lineStart)
        if (lineStart == rawLineStart && lineEndExcl == rawLineEndExcl) {
            val minX = layoutResult.getLineLeft(line)
            val maxX = layoutResult.getLineRight(line)
            if (maxX > minX) result += Rect(minX, top, maxX, bottom)
            continue
        }

        // The places of the characters of a right-to-left line may be reported further
        // right than the line is drawn. The line's own right edge is exact.
        val shift = if (layoutResult.getParagraphDirection(lineStart) == ResolvedTextDirection.Rtl) {
            (reportedRightEdge(layoutResult, line) - layoutResult.getLineRight(line)).coerceAtLeast(0f)
        } else {
            0f
        }

        if (lastChar - lineStart > 1 &&
            layoutResult.getParagraphDirection(lineStart) == ResolvedTextDirection.Ltr &&
            !containsPotentialBidiChar(layoutText, lineStart, lineEndExcl)
        ) {
            val startBox = layoutResult.getBoundingBox(lineStart)
            val endBox = layoutResult.getBoundingBox(lastChar)
            val minX = minOf(startBox.left, endBox.left)
            val maxX = maxOf(startBox.right, endBox.right)
            if (maxX > minX) result += Rect(minX, top, maxX, bottom)
            continue
        }

        val startBox = layoutResult.getBoundingBox(lineStart)
        val endBox = layoutResult.getBoundingBox(lastChar)
        val left = minOf(startBox.left, endBox.left)
        val right = maxOf(startBox.right, endBox.right)

        if (lastChar - lineStart > 1 && layoutResult.getLineForOffset(lineStart) == layoutResult.getLineForOffset(lastChar)) {
            var minX = left
            var maxX = right
            if (lastChar - lineStart <= 256) {
                for (c in lineStart..lastChar) {
                    val b = layoutResult.getBoundingBox(c)
                    if (b.left < minX) minX = b.left
                    if (b.right > maxX) maxX = b.right
                }
            }
            if (maxX > minX) result += Rect(minX - shift, top, maxX - shift, bottom)
        } else if (right > left) {
            result += Rect(left - shift, top, right - shift, bottom)
        }
    }
    return result
}

private fun containsPotentialBidiChar(text: String, start: Int, end: Int): Boolean {
    for (i in start until end) {
        val code = text[i].code
        if (code < 0x0590) continue
        if (code in 0x0590..0x08FF ||
            code in 0xFB1D..0xFEFC ||
            code in 0x202A..0x202E ||
            code in 0x2066..0x2069 ||
            code == 0x061C ||
            code == 0x200F ||
            code in 0xD800..0xDFFF
        ) {
            return true
        }
    }
    return false
}

private fun DrawScope.resolveSpanFontSizePx(
    layoutResult: TextLayoutResult,
    fontSizeSpans: List<AnnotatedString.Range<SpanStyle>>,
    start: Int,
    end: Int,
): Float? {
    val baseSize = layoutResult.layoutInput.style.fontSize
    val basePx = if (baseSize.isSp) baseSize.toPx() else null
    if (fontSizeSpans.isEmpty()) return basePx
    var maxSpanPx: Float? = null
    for (i in fontSizeSpans.indices) {
        val range = fontSizeSpans[i]
        if (range.end <= start || range.start >= end) continue
        val fs = range.item.fontSize
        val px = when {
            fs.isSp -> fs.toPx()
            fs.isEm && basePx != null -> basePx * fs.value
            else -> null
        }
        if (px != null && (maxSpanPx == null || px > maxSpanPx)) {
            maxSpanPx = px
        }
    }
    return maxSpanPx ?: basePx
}

/**
 * The right edge of a right-to-left [line] as the places of its characters give it: the
 * right side of its first character, or of the number it starts with, which is written
 * left to right.
 *
 * On desktop the places of the characters of such a line are reported further right than
 * the line is drawn, by the width of what hangs at its end. The difference between this
 * edge and the line's own right edge, which is exact, is that shift.
 */
internal fun reportedRightEdge(layoutResult: TextLayoutResult, line: Int): Float {
    val start = layoutResult.getLineStart(line)
    val end = layoutResult.getLineEnd(line, visibleEnd = true)
    var edge = layoutResult.getBoundingBox(start).right
    var index = start
    while (index < end && layoutResult.getBidiRunDirection(index) == ResolvedTextDirection.Ltr) {
        edge = maxOf(edge, layoutResult.getBoundingBox(index).right)
        index++
    }
    if (index < end) edge = maxOf(edge, layoutResult.getBoundingBox(index).right)
    return edge
}
