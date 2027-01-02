package com.denser.hyphen.recorded

import com.denser.hyphen.model.SpanOrigin
import com.denser.hyphen.random.Chooser
import com.denser.hyphen.random.ScriptGen
import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.testing.Edit
import com.denser.hyphen.testing.EditScript
import com.denser.hyphen.testing.EditorCase
import com.denser.hyphen.testing.EditorDriver
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.fail

/**
 * What the editor does with 3,000 generated notes and edits, compared with what it did
 * when the lists in `resources/recorded/` were written.
 *
 * This test does not say the behaviour is right. The rules, the fixtures and the unit
 * tests do that. It says the behaviour is the same: the text, the caret, every style with
 * the markers it came with, the saved file in both modes and the answer of the save check,
 * after opening and after each edit. A change to the library that alters any of these on
 * any of the cases fails here, which is what makes a change to the reading or writing code
 * visible even where no rule is broken by it.
 *
 * The cases come from the generator of the random tests with fixed seeds. Undo and redo
 * are left out of the scripts: which edits share an undo step depends on the clock.
 *
 * After a change that is meant to alter behaviour, look at a few of the cases the failure
 * prints, then record the new behaviour:
 *
 * ```
 * ./gradlew :hyphen:desktopTest --tests '*RecordedBehaviourTest*' -Pratchet.update=true
 * ```
 *
 * The full traces of a run are written to `build/reports/hyphen/recorded/`, so two runs
 * can be compared line by line.
 */
class RecordedBehaviourTest {

    @Test fun batch01() = check(1)
    @Test fun batch02() = check(2)
    @Test fun batch03() = check(3)
    @Test fun batch04() = check(4)
    @Test fun batch05() = check(5)
    @Test fun batch06() = check(6)
    @Test fun batch07() = check(7)
    @Test fun batch08() = check(8)
    @Test fun batch09() = check(9)
    @Test fun batch10() = check(10)
    @Test fun batch11() = check(11)
    @Test fun batch12() = check(12)

    private fun check(batch: Int) {
        val name = "batch-%02d.txt".format(Locale.ROOT, batch)
        val cases = cases(batch)
        val traces = cases.map(::trace)
        val hashes = traces.map(::hash)

        System.getProperty("hyphen.reports.dir")?.let { reports ->
            val out = File(reports, "recorded/$name")
            out.parentFile.mkdirs()
            out.writeText(
                cases.indices.joinToString("\n") { i -> "== $i ${hashes[i]}\n${describe(cases[i])}\n${traces[i]}" } + "\n",
            )
        }

        val file = File(recordedDir(), name)
        if (System.getProperty("hyphen.ratchet.update") == "true") {
            file.parentFile.mkdirs()
            file.writeText(
                "# Recorded behaviour of $CASES_PER_BATCH generated cases, seed ${seed(batch)}. See RecordedBehaviourTest.\n" +
                    hashes.withIndex().joinToString("\n") { (i, h) -> "%03d %s".format(Locale.ROOT, i, h) } + "\n",
            )
            return
        }
        if (!file.exists()) fail("$file is missing. Record it with -Pratchet.update=true.")
        val recorded = file.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { it.substringAfter(' ') }
        if (recorded.size != hashes.size) fail("$name lists ${recorded.size} cases, the generator gives ${hashes.size}. Record again.")
        val changed = hashes.indices.filter { hashes[it] != recorded[it] }
        if (changed.isEmpty()) return
        fail(
            buildString {
                append("${changed.size} of ${hashes.size} cases in $name no longer behave as recorded.\n")
                append("If the change is meant, record it: ./gradlew :hyphen:desktopTest --tests '*RecordedBehaviourTest*' -Pratchet.update=true\n")
                changed.take(SHOWN).forEach { i ->
                    append("\n-- case $i\n${describe(cases[i])}\nnow:\n${traces[i]}\n")
                }
                if (changed.size > SHOWN) append("\n... and ${changed.size - SHOWN} more: ${changed.drop(SHOWN).take(40)}\n")
            },
        )
    }

    private fun seed(batch: Int): Long = 20260101L + batch * 7919L

    private fun cases(batch: Int): List<EditorCase> {
        val random = Random(seed(batch))
        return List(CASES_PER_BATCH) {
            val case = ScriptGen.case(Chooser { bound -> random.nextInt(bound) })
            case.copy(script = case.script.filterNot { it == Edit.Undo || it == Edit.Redo })
        }
    }

    private fun describe(case: EditorCase): String =
        "source: ${EditScript.quote(case.source)}\nscript: ${EditScript.encode(case.script).replace("\n", "; ")}"

    private fun trace(case: EditorCase): String = buildString {
        val driver = try {
            EditorDriver(case.source)
        } catch (t: Throwable) {
            append("open throws ${t::class.simpleName}\n")
            return@buildString
        }
        appendState(driver.state)
        for (edit in case.script) {
            try {
                driver.apply(edit)
            } catch (t: Throwable) {
                append("edit throws ${t::class.simpleName}\n")
                return@buildString
            }
            appendState(driver.state)
        }
    }

    private fun StringBuilder.appendState(state: HyphenTextState) {
        append("text   ").append(EditScript.quote(state.text)).append('\n')
        append("caret  ").append(state.selection.start).append("..").append(state.selection.end).append('\n')
        append("styles ")
        state.spans
            .map { "${it.style}@${it.start}..${it.end}" + (it.origin?.let { o -> "{${shown(o)}}" } ?: "") }
            .sorted()
            .joinTo(this, ", ")
        append('\n')
        val saved = attempt { state.toMarkdown() }
        append("saved  ").append(EditScript.quote(saved)).append('\n')
        append("forced ").append(EditScript.quote(attempt { state.toMarkdownRewritingEveryBlock() })).append('\n')
        append("check  ").append(attempt { state.checkSave()::class.simpleName.orEmpty() }).append('\n')
    }

    private inline fun attempt(block: () -> String): String = try {
        block()
    } catch (t: Throwable) {
        "throws ${t::class.simpleName}"
    }

    private fun hash(trace: String): String =
        MessageDigest.getInstance("SHA-256").digest(trace.toByteArray(Charsets.UTF_8))
            .take(6).joinToString("") { "%02x".format(it) }

    private fun recordedDir(): File =
        File(System.getProperty("hyphen.recorded.dir") ?: error("hyphen.recorded.dir is not set"))

    /** The markers as the traces have always shown them, with the line-end record only where it is set. */
    private fun shown(origin: SpanOrigin): String =
        "SpanOrigin(open=${origin.open}, close=${origin.close}" + (if (origin.aroundLineEnds) ", aroundLineEnds=true)" else ")")

    private companion object {
        const val CASES_PER_BATCH = 250
        const val SHOWN = 3
    }
}
