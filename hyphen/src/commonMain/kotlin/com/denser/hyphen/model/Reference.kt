package com.denser.hyphen.model

import androidx.compose.runtime.Immutable

/**
 * A reference link whose definition was found: `[text][label]`, `[text][]` or `[label]`,
 * with `[label]: address` somewhere in the note.
 *
 * The link stays in the text as it is written. The editor draws its text as a link.
 *
 * @property start Where the first `[` is.
 * @property end Where the link ends, after its last `]`.
 * @property textStart Where the text of the link starts, after the first `[`.
 * @property textEnd Where the text of the link ends, before its `]`.
 * @property label The label the link refers to, as the link writes it.
 * @property url The address its definition gives.
 */
@Immutable
data class ReferenceLinkRange(
    val start: Int,
    val end: Int,
    val textStart: Int,
    val textEnd: Int,
    val label: String,
    val url: String,
)

/**
 * A footnote reference `[^label]`, or the `[^label]` that starts the footnote's definition.
 *
 * Only footnotes that have a definition are found: `[^x]` with no `[^x]: …` is plain source.
 *
 * @property label The label between `[^` and `]`.
 * @property number The footnote's number: footnotes are counted in the order they are first
 *   referred to. 0 for a definition nothing refers to.
 * @property start Where `[^label]` starts.
 * @property end Where `[^label]` ends: the colon of a definition is not in it.
 * @property isDefinition True for the `[^label]` that starts a definition.
 */
@Immutable
data class FootnoteRange(
    val label: String,
    val number: Int,
    val start: Int,
    val end: Int,
    val isDefinition: Boolean,
)

/**
 * The link definitions and footnotes of a whole note, for an editor that shows a part of it.
 *
 * A reference and its definition may be far apart. An editor over one section of a long
 * note is given this so that it finds the definitions the other sections hold.
 *
 * @property linkDefinitions The address of each label, by the label as [normalizedLabel] gives it.
 * @property footnoteLabels The labels that have a footnote definition, normalized the same way.
 * @property footnoteNumbers The number of each footnote that is referred to, by its normalized label.
 */
@Immutable
data class NoteReferences(
    val linkDefinitions: Map<String, String> = emptyMap(),
    val footnoteLabels: Set<String> = emptySet(),
    val footnoteNumbers: Map<String, Int> = emptyMap(),
) {
    companion object {
        /** Nothing from outside: the editor holds the whole note. */
        val None = NoteReferences()

        /**
         * A label as it is compared: without the spaces around it, with every run of spaces
         * and line ends inside as one space, in lower case.
         */
        fun normalizedLabel(label: CharSequence): String {
            val out = StringBuilder(label.length)
            var gap = false
            for (char in label) {
                if (char == ' ' || char == '\t' || char == '\n' || char == '\r') {
                    gap = out.isNotEmpty()
                } else {
                    if (gap) out.append(' ')
                    gap = false
                    out.append(char)
                }
            }
            return out.toString().lowercase()
        }
    }
}
