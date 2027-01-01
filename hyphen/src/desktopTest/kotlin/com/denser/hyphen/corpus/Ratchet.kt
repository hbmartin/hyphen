package com.denser.hyphen.corpus

import com.denser.hyphen.testing.Rule
import com.denser.hyphen.testing.SaveMode
import java.io.File

/**
 * One input that fails one check.
 *
 * @property check The rule's name, or `Display` for a fixture that is not drawn as expected.
 * @property kind How it failed, as a short fixed label (`same-meaning`, `crash-open:...`).
 * @property hash Digest of the input, so the list notices when the input itself changed.
 */
data class Finding(
    val inputId: String,
    val check: String,
    val mode: SaveMode,
    val kind: String,
    val hash: String,
) {
    constructor(inputId: String, rule: Rule, mode: SaveMode, kind: String, hash: String) :
        this(inputId, rule.name, mode, kind, hash)

    val key: String get() = "$inputId\t$check\t${mode.name}"

    /** `rule 4` for a rule, the check's own name otherwise. */
    val label: String get() = Rule.entries.firstOrNull { it.name == check }?.let { "rule ${it.number}" } ?: check
}

/**
 * A list of failures that are known, kept in `known-failures/<name>.tsv`.
 *
 * The build fails when an input fails that is not on the list, and also when an input on
 * the list passes, so the list can only shrink by someone removing lines on purpose.
 * Each line ends in `todo` (a fault still to fix) or `accepted` (a difference that has
 * been looked at and agreed). Run with `-Pratchet.update=true` to rewrite the lists from
 * what the tests found; `accepted` lines keep their status.
 *
 * @param file The list.
 * @param update True to rewrite the list from what is found, instead of comparing.
 */
class Ratchet(private val file: File, private val update: Boolean) {

    constructor(name: String) : this(
        File(System.getProperty("hyphen.knownFailures.dir") ?: error("hyphen.knownFailures.dir is not set"), "$name.tsv"),
        System.getProperty("hyphen.ratchet.update") == "true",
    )

    private data class Entry(val kind: String, val hash: String, val status: String, val note: String)

    private val name: String get() = file.nameWithoutExtension

    /**
     * Compares [findings] with the list.
     *
     * @param ran The ids of every input that was checked.
     * @param complete True when [ran] is everything the list is about. A listed input
     *   that was not checked then no longer exists (it was renamed or removed, or its
     *   place in the text moved), and its line has to go: left alone it would stay on the
     *   list for good and be counted as a known failure nobody can see. False for a
     *   sampled run, where listed inputs outside the sample are left alone.
     */
    fun verify(findings: List<Finding>, ran: Set<String>, complete: Boolean = true) {
        val listed = read()
        val actual = findings.associateBy { it.key }

        if (update) {
            write(listed, actual, ran, complete)
            return
        }

        val unlisted = actual.values.filter { it.key !in listed }
        val fixed = listed.keys.filter { it !in actual && it.substringBefore('\t') in ran }
        val gone = if (complete) listed.keys.filter { it.substringBefore('\t') !in ran } else emptyList()
        val changed = actual.values.filter { finding ->
            val entry = listed[finding.key] ?: return@filter false
            entry.kind != finding.kind || entry.hash != finding.hash
        }
        if (unlisted.isEmpty() && fixed.isEmpty() && changed.isEmpty() && gone.isEmpty()) return

        val message = buildString {
            append("known-failures/$name.tsv no longer matches what the tests found.\n")
            if (unlisted.isNotEmpty()) {
                append("\n${unlisted.size} new failure(s), not on the list:\n")
                unlisted.take(25).forEach { append("  ${it.key.replace('\t', ' ')}  ${it.kind}\n") }
            }
            if (changed.isNotEmpty()) {
                append("\n${changed.size} listed failure(s) now fail in a different way:\n")
                changed.take(25).forEach { append("  ${it.key.replace('\t', ' ')}  ${listed.getValue(it.key).kind} -> ${it.kind}\n") }
            }
            if (fixed.isNotEmpty()) {
                append("\n${fixed.size} listed failure(s) now pass. Remove their lines:\n")
                fixed.take(25).forEach { append("  ${it.replace('\t', ' ')}\n") }
            }
            if (gone.isNotEmpty()) {
                append("\n${gone.size} listed failure(s) are for inputs that were not checked, so no longer exist. Remove their lines:\n")
                gone.take(25).forEach { append("  ${it.replace('\t', ' ')}\n") }
            }
            append("\nTo rewrite the list from this run: ./gradlew :hyphen:desktopTest -Pratchet.update=true\n")
        }
        throw AssertionError(message)
    }

    /** How many listed lines carry each status, for reports. */
    fun statusCounts(): Map<String, Int> = read().values.groupingBy { it.status }.eachCount()

    private fun read(): Map<String, Entry> {
        if (!file.isFile) return emptyMap()
        return file.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.associate { line ->
            val parts = line.split('\t')
            require(parts.size >= 6) { "Bad line in ${file.name}: $line" }
            "${parts[0]}\t${parts[1]}\t${parts[2]}" to Entry(parts[3], parts[4], parts[5], parts.getOrElse(6) { "" })
        }
    }

    private fun write(listed: Map<String, Entry>, actual: Map<String, Finding>, ran: Set<String>, complete: Boolean) {
        val kept = if (complete) emptyMap() else listed.filterKeys { it.substringBefore('\t') !in ran }
        val lines = sortedMapOf<String, String>()
        kept.forEach { (key, entry) -> lines[key] = line(key, entry) }
        actual.forEach { (key, finding) ->
            val previous = listed[key]
            val status = if (previous != null && previous.kind == finding.kind) previous.status else "todo"
            lines[key] = line(key, Entry(finding.kind, finding.hash, status, previous?.note.orEmpty()))
        }
        file.parentFile.mkdirs()
        file.writeText(
            "# input\trule\tmode\tkind\thash\tstatus\tnote\n" +
                "# status is todo (a fault to fix) or accepted (looked at and agreed). See docs/testing.md.\n" +
                lines.values.joinToString("") { "$it\n" },
        )
    }

    private fun line(key: String, entry: Entry): String =
        listOf(key, entry.kind, entry.hash, entry.status, entry.note).joinToString("\t").trimEnd('\t')
}
