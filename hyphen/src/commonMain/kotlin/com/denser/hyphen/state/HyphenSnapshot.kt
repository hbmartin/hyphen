package com.denser.hyphen.state

/**
 * Opaque, immutable snapshot of editor text, selection, and formatting spans
 * used for instant undo/redo restoration without re-parsing Markdown.
 */
class HyphenSnapshot internal constructor(
    internal val data: EditorSnapshot,
) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is HyphenSnapshot && data == other.data)

    override fun hashCode(): Int = data.hashCode()
}

/**
 * The text, styles and ledger of a state, handed from one state to another without
 * reading anything again: two sections of a note joined into one, or one cut in two.
 */
internal class StateParts(
    val text: String,
    val spans: List<com.denser.hyphen.model.MarkupStyleRange>,
    val ledger: BlockLedger,
    val selection: androidx.compose.ui.text.TextRange = androidx.compose.ui.text.TextRange(0),
)
