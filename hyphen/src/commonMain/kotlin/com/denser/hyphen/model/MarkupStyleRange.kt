package com.denser.hyphen.model

/**
 * A style applied to the text between [start] and [end].
 *
 * @property origin The markers the style was written with in the file, when they are not the
 * ones the editor writes by itself. `null` for a style the user applied and for a style
 * written the editor's own way.
 */
data class MarkupStyleRange(
    val style: MarkupStyle,
    val start: Int,
    val end: Int,
    val origin: SpanOrigin? = null,
) {
    init {
        require(start <= end) { "Invalid range: start ($start) > end ($end)" }
        require(start >= 0) { "Invalid range: start cannot be negative" }
    }
}

/**
 * The exact characters a style was opened and closed with in the file: `__` for bold
 * written with underscores, a heading's closing hashes, a link's title and brackets.
 *
 * Saving writes these instead of the editor's own markers, so that editing a paragraph
 * does not rewrite the styles in it the author did not touch. They are used only while
 * they still fit the text they surround.
 */
data class SpanOrigin(
    val open: String,
    val close: String,
    /**
     * True when the file had these markers around a line end: the text between them
     * started or ended with one. Only then are they written that way again. A style that
     * gets a line end at its edge from an edit has its markers put on the line its text
     * is on, so that the closing marker never lands on the empty line below.
     */
    val aroundLineEnds: Boolean = false,
)
