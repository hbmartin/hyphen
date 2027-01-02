package com.denser.hyphen.markdown

/**
 * A line of the text opens more quotes and list items than are read: [markers] of them,
 * where a note has a handful. The text is not read as Markdown, because the memory the
 * parser needs grows with the square of that number.
 *
 * `HyphenTextState.parseFailure` carries this. The editor shows the text as it is and
 * saves it unchanged.
 */
class MarkdownTooDeepException(val markers: Int) : RuntimeException(
    "A line opens $markers quotes and list items; at most ${JetBrainsMarkdownEngine.MAX_MARKERS_ON_A_LINE} are read",
)
