package com.denser.hyphen.model

import androidx.compose.runtime.Immutable

/**
 * The kinds of GitHub alert. An alert is a quote whose first line holds nothing but its
 * [marker] in `[!` and `]`:
 *
 * ```
 * > [!NOTE]
 * > Useful information.
 * ```
 *
 * @property marker The name as GitHub writes it, in capitals. A file may write it in any case.
 */
enum class AlertType(val marker: String) {
    Note("NOTE"),
    Tip("TIP"),
    Important("IMPORTANT"),
    Warning("WARNING"),
    Caution("CAUTION");

    companion object {
        /** The type written as [name] in any case, or null when there is no such type. */
        fun of(name: CharSequence): AlertType? =
            entries.firstOrNull { it.marker.length == name.length && it.marker.contentEquals(name, ignoreCase = true) }
    }
}

/**
 * One alert in the text of an editor.
 *
 * An alert is not a style of its own: it is a quote, and every line of it has its
 * [MarkupStyle.Blockquote]. The marker line stays in the text as it is written, so the file
 * is saved as it was.
 *
 * @property type Which alert it is.
 * @property start Where its first line starts: the `>` before the marker.
 * @property end Where its last line ends.
 * @property markerStart Where `[!NOTE]` starts.
 * @property markerEnd Where `[!NOTE]` ends.
 */
@Immutable
data class AlertRange(
    val type: AlertType,
    val start: Int,
    val end: Int,
    val markerStart: Int,
    val markerEnd: Int,
)
