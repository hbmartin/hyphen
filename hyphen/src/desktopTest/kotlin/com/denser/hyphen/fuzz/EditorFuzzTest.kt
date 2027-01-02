package com.denser.hyphen.fuzz

import com.code_intelligence.jazzer.junit.DictionaryEntries
import com.code_intelligence.jazzer.junit.FuzzTest
import com.denser.hyphen.random.ByteChooser
import com.denser.hyphen.random.RandomChecks
import com.denser.hyphen.random.ScriptGen
import com.denser.hyphen.random.pick
import com.denser.hyphen.testing.EditScript
import com.denser.hyphen.testing.EditorCase
import com.denser.hyphen.testing.SectionModel

/**
 * Coverage-guided fuzzing of the editor with Jazzer.
 *
 * In an ordinary test run each target replays the inputs saved under
 * `resources/com/denser/hyphen/fuzz/EditorFuzzTestInputs/<target>/`. To fuzz, start one
 * target by hand: `./gradlew :hyphen:fuzz -Pfuzz.target=editAnyFile -Pfuzz.duration=10m`.
 * A target fails on the rules in `enforced-rules.txt`, or on `-Phyphen.rules=...`;
 * `editSectionedNote` fails on any difference between the two ways of holding a note.
 */
class EditorFuzzTest {

    /** Any bytes, read as a UTF-8 file, then opened and saved with no edits. */
    @FuzzTest(maxDuration = "60s")
    // Entries are written in libFuzzer's dictionary form: bytes outside printable ASCII
    // as \\xNN, and a backslash doubled.
    @DictionaryEntries(
        value = [
            "**", "__", "~~", "==", "```", "~~~", "- [ ] ", "-[ ]", "* [x] ", "1. ", "1) ", "> ", "# ",
            "\\x0a\\x0a", "\\x0d\\x0a", "](", "[^1]", "[^1]: ", "<u>", "</u>", "<!--", "-->",
            "| a |\\x0a|---|\\x0a", "$$", "[[", "]]", "%%", "---\\x0a", "> [!NOTE]\\x0a", "http://", "www.",
            "\\\\", "\\xc2\\xa0", "\\xef\\xbb\\xbf", "&amp;", "<div>", "![", "    ",
        ],
    )
    fun openAnyFile(bytes: ByteArray) {
        expectNoViolation(EditorCase(String(bytes, Charsets.UTF_8), emptyList()))
    }

    /**
     * The first two bytes say how many of the following bytes steer the edits; the rest
     * is the file itself. A real Markdown file with two bytes in front is a valid seed.
     */
    @FuzzTest(maxDuration = "60s")
    fun editAnyFile(bytes: ByteArray) {
        expectNoViolation(decodeFileAndEdits(bytes))
    }

    /** Every byte steers the generator: the note and the edits are both built from pieces. */
    @FuzzTest(maxDuration = "60s")
    fun editGeneratedNote(bytes: ByteArray) {
        expectNoViolation(ScriptGen.case(ByteChooser(bytes), maxEdits = 12))
    }

    /**
     * A generated note of several blocks, held whole and held in sections, with the same
     * generated edits made in both: they must show and save the same after every edit
     * (see [SectionModel]). Every byte steers the generator, the section size first.
     */
    @FuzzTest(maxDuration = "60s")
    fun editSectionedNote(bytes: ByteArray) {
        val chooser = ByteChooser(bytes)
        val size = chooser.pick(ScriptGen.sectionSizes)
        val case = ScriptGen.longCase(chooser, maxEdits = 12)
        val difference = SectionModel.firstDifference(case.source, case.script, size) ?: return
        throw AssertionError(
            "A note in sections of $size differs from the same note held whole.\n$difference\n\n" +
                "source: ${EditScript.quote(case.source)}\n" +
                "script: ${EditScript.encode(case.script).replace("\n", "; ")}\n" +
                "To look at it: put the line `$size<TAB>${EditScript.quote(case.source)}<TAB>script` in a file and run TrySections.",
        )
    }

    private fun expectNoViolation(case: EditorCase) {
        val rules = RandomChecks.enforcedRules
        if (rules.isEmpty()) return
        val violation = RandomChecks.check(case, rules) ?: return
        val resolved = case.resolved()
        throw AssertionError(
            "$violation\n\nAs a saved case:\n" +
                RandomChecks.regressionJson("rule${violation.rule.number}-${violation.kind}", "fuzzer", resolved, violation) +
                "\nsource: ${EditScript.quote(case.source)}",
        )
    }

    companion object {
        fun decodeFileAndEdits(bytes: ByteArray): EditorCase {
            if (bytes.size < 2) return EditorCase("", emptyList())
            val steerLength = (((bytes[0].toInt() and 0xFF) shl 8) or (bytes[1].toInt() and 0xFF)) % 64
            val steerEnd = (2 + steerLength).coerceAtMost(bytes.size)
            val steer = bytes.copyOfRange(2, steerEnd)
            val source = String(bytes, steerEnd, bytes.size - steerEnd, Charsets.UTF_8)
            val script = if (steer.isEmpty()) emptyList() else ScriptGen.script(ByteChooser(steer), maxEdits = 12)
            return EditorCase(source, script)
        }
    }
}
