package com.denser.hyphen.ui.style

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

/**
 * A checkbox as a square outline, with a tick when [checked]. One colour, no fill, no
 * animation. Where the editor cannot be typed into the box is drawn with a thinner line.
 */
@Composable
internal fun PlainCheckbox(checked: Boolean, enabled: Boolean, color: Color) {
    Canvas(Modifier.size(16.dp)) {
        val line = (if (enabled) 1.5.dp else 1.dp).toPx()
        val inset = 2.dp.toPx()
        val side = size.minDimension - 2 * inset
        drawRect(color, topLeft = Offset(inset, inset), size = Size(side, side), style = Stroke(line))
        if (checked) {
            val a = Offset(inset + side * 0.22f, inset + side * 0.52f)
            val b = Offset(inset + side * 0.44f, inset + side * 0.74f)
            val c = Offset(inset + side * 0.80f, inset + side * 0.26f)
            drawLine(color, a, b, strokeWidth = line, cap = StrokeCap.Square)
            drawLine(color, b, c, strokeWidth = line, cap = StrokeCap.Square)
        }
    }
}
