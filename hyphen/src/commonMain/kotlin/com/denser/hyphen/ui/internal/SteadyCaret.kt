package com.denser.hyphen.ui.internal

import androidx.compose.foundation.ScrollState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.denser.hyphen.state.HyphenTextState
import kotlin.math.floor
import kotlin.math.roundToInt

/** As wide as the text field's own cursor. */
private val CaretWidth = 2.dp

/**
 * Where a steady cursor is drawn: its left edge, its top and its bottom, in the text's
 * own coordinates and on whole pixels. Null when there is none to draw.
 *
 * @param offset the caret's place in the editor's text
 * @param visualIndex maps it to the text as drawn, where markers are hidden or replaced
 */
internal fun steadyCaretBar(
    layout: TextLayoutResult,
    visualIndex: VisualTransform.VisualOffsetIndex?,
    offset: Int,
    caretWidth: Float,
): Triple<Float, Float, Float>? {
    val length = layout.layoutInput.text.length
    val visual = (visualIndex?.toVisual(offset) ?: offset).coerceIn(0, length)
    val rect = layout.getCursorRect(visual)
    if (rect.height <= 0f) return null
    // The places in a right-to-left line may be reported further right than the line is
    // drawn; the line's own right edge is exact.
    val shift = if (length > 0 && layout.getParagraphDirection(visual.coerceAtMost(length - 1)) == ResolvedTextDirection.Rtl) {
        val line = layout.getLineForOffset(visual)
        (reportedRightEdge(layout, line) - layout.getLineRight(line)).coerceAtLeast(0f)
    } else {
        0f
    }
    // The bar stands after the place in reading order, as the field's own cursor does, and
    // is kept inside the text's width so that one at the end of a full line is not cut off.
    val place = rect.left - shift
    val left = if (layout.layoutInput.layoutDirection == LayoutDirection.Rtl) place - caretWidth else place
    val most = (layout.size.width.toFloat() - caretWidth).coerceAtLeast(0f)
    return Triple(left.roundToInt().toFloat().coerceIn(0f, most), rect.top, rect.bottom)
}

/**
 * Draws the cursor as a steady bar over the text.
 *
 * The text field's own cursor always blinks, and on e-ink each blink is a refresh of the
 * screen. With blinking turned off the field draws none, and this draws one that changes
 * only when the caret moves.
 *
 * @param shown false while the editor cannot be typed into or its window is not in front
 */
internal fun Modifier.drawSteadyCaret(
    state: HyphenTextState,
    holder: SpanPainterHolder,
    textLayoutResult: () -> TextLayoutResult?,
    scrollState: ScrollState,
    brush: Brush,
    shown: Boolean,
    horizontalPadding: Dp,
    isSingleLine: Boolean,
): Modifier = this.drawWithContent {
    drawContent()
    if (!shown || !state.hasFocus) return@drawWithContent
    val selection = state.selection
    if (!selection.collapsed) return@drawWithContent
    val layout = textLayoutResult() ?: return@drawWithContent

    val text = state.textFieldState.text
    val index = holder.visualIndex?.takeIf {
        holder.visualIndexSpansVersion == state.spansVersion && holder.visualIndexRawTextLen == text.length
    } ?: VisualTransform.buildIndex(text, state.spans)

    // A whole number of pixels, and at least one, so that the bar has sharp edges.
    val width = floor(CaretWidth.toPx()).coerceAtLeast(1f)
    val (left, top, bottom) = steadyCaretBar(layout, index, selection.start, width) ?: return@drawWithContent
    val scrollX = if (isSingleLine) scrollState.value else 0
    val scrollY = if (isSingleLine) 0 else scrollState.value
    translate(left = horizontalPadding.roundToPx().toFloat() - scrollX, top = -scrollY.toFloat()) {
        drawRect(brush = brush, topLeft = Offset(left, top), size = Size(width, bottom - top))
    }
}
