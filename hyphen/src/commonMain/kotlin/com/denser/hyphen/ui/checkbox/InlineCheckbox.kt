package com.denser.hyphen.ui.checkbox

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.ui.style.CheckboxStyle

/**
 * Scroll-safe Material 3 checkbox overlaid at a task list item's collapsed prefix slot.
 * Leaves `Down` unconsumed so drags starting on a checkbox still scroll the editor, and only
 * consumes `Up` to toggle when released inside touch slop and bounds.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InlineCheckbox(
    style: MarkupStyle,
    startIndex: Int,
    state: HyphenTextState,
    textStyle: TextStyle,
    checkboxStyle: CheckboxStyle = CheckboxStyle(),
    interactive: Boolean = true,
) {
    val fontSize = textStyle.fontSize.takeIf { it.isSp } ?: 16.sp
    // The checkbox is as large as the text next to it: it follows the font size and the
    // text size the reader has set for the device.
    val ratio = fontSize.value / 16f * LocalDensity.current.fontScale
    val checked = style is MarkupStyle.CheckboxChecked
    val customContent = checkboxStyle.content
    // The press is shown by a circle that fades in and out. Where it is turned off, or the
    // checkbox is drawn by the app, nothing is animated and a press is not even noted:
    // every frame of an animation is a refresh of the screen on e-ink.
    val showsPress = checkboxStyle.pressIndicator && customContent == null
    var isPressed by remember { mutableStateOf(false) }
    val pressAlpha = if (showsPress) {
        animateFloatAsState(
            targetValue = if (isPressed) 0.22f else 0f,
            animationSpec = tween(durationMillis = if (isPressed) 120 else 180),
        ).value
    } else {
        0f
    }
    val indicatorColor = MaterialTheme.colorScheme.onSurface

    CompositionLocalProvider(
        LocalRippleConfiguration provides null
    ) {
        Box(
            modifier = Modifier
                // The box takes the room of a checkbox at this text size, so that it is
                // placed by its real edges; the drawing is scaled about its centre.
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    val width = (placeable.width * ratio).roundToInt()
                    val height = (placeable.height * ratio).roundToInt()
                    layout(width, height) {
                        placeable.place((width - placeable.width) / 2, (height - placeable.height) / 2)
                    }
                }
                .scale(checkboxStyle.scale * ratio),
            contentAlignment = Alignment.Center,
        ) {
            if (customContent != null) {
                customContent(checked, interactive)
            } else {
                Checkbox(
                    checked = checked,
                    onCheckedChange = null,
                    enabled = interactive,
                    colors = checkboxStyle.colors ?: CheckboxDefaults.colors(),
                )
            }

            Box(
                modifier = Modifier
                    .matchParentSize()
                    .drawBehind {
                        if (showsPress && pressAlpha > 0f) {
                            drawCircle(color = indicatorColor.copy(alpha = pressAlpha), radius = size.minDimension * 0.72f)
                        }
                    }
                    .then(if (interactive) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
                    .then(
                        if (interactive) {
                            Modifier.pointerInput(startIndex, state, showsPress) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(
                                        requireUnconsumed = true,
                                        pass = PointerEventPass.Initial,
                                    )
                                    if (showsPress) isPressed = true
                                    try {
                                        val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                                            waitForUpOrCancellation(PointerEventPass.Initial)
                                        }
                                        if (up != null) {
                                            val moved = (up.position - down.position).getDistance()
                                            val inBounds = up.position.x in 0f..size.width.toFloat() &&
                                                up.position.y in 0f..size.height.toFloat()
                                            if (moved <= viewConfiguration.touchSlop && inBounds) {
                                                up.consume()
                                                state.toggleCheckbox(startIndex)
                                            }
                                        }
                                    } finally {
                                        isPressed = false
                                    }
                                }
                            }
                        } else {
                            Modifier
                        }
                    )
            )
        }
    }
}
