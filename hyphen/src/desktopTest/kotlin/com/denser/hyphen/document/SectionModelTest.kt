package com.denser.hyphen.document

import com.denser.hyphen.corpus.CorpusRunner
import com.denser.hyphen.random.Chooser
import com.denser.hyphen.random.ScriptGen
import com.denser.hyphen.random.Shrink
import com.denser.hyphen.random.pick
import com.denser.hyphen.testing.Edit
import com.denser.hyphen.testing.EditScript
import com.denser.hyphen.testing.EditorCase
import com.denser.hyphen.testing.SectionModel
import java.io.File
import java.util.Locale
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.fail

/**
 * A note held in sections must behave as the same note held whole.
 *
 * Generated notes of four to fifteen blocks are edited both ways ([SectionModel]) with
 * sections small enough that every note has several. Runs for a fixed time:
 * `-Phyphen.sections.seconds=<n>` to run longer, `-Phyphen.seed=<n>` to repeat a run.
 */
class SectionModelTest {

    private val seconds = System.getProperty("hyphen.sections.seconds")?.toIntOrNull() ?: 20
    private val seed = System.getProperty("hyphen.seed")?.toLongOrNull() ?: 20260201L

    @Test
    fun generatedNotesBehaveTheSameInSections() {
        val random = Random(seed)
        val deadline = System.nanoTime() + seconds * 1_000_000_000L
        var cases = 0
        var steps = 0
        var sections = 0
        var restructured = 0
        var cutShort = 0
        while (System.nanoTime() < deadline) {
            val chooser = Chooser { bound -> random.nextInt(bound) }
            val size = chooser.pick(ScriptGen.sectionSizes)
            val case = ScriptGen.longCase(chooser)
            val outcome = runCase(case, size)
            cases++
            steps += outcome.comparedSteps
            sections += outcome.sections
            if (outcome.restructured) restructured++
            if (outcome.modelLost) cutShort++
            val difference = outcome.difference ?: continue
            val (small, again) = minimized(case, size, difference)
            val file = save(small, size, again)
            fail(
                "A note in sections of $size differs from the same note held whole (seed $seed, case $cases).\n$again\n\n" +
                    "source: ${EditScript.quote(small.source)}\nscript: ${EditScript.encode(small.script).replace("\n", "; ")}\nsaved to $file",
            )
        }
        CorpusRunner.report(
            "section-model.txt",
            "Section model, seed $seed, $seconds s: $cases notes, $steps edits compared, " +
                "${"%.1f".format(Locale.ROOT, sections.toDouble() / maxOf(1, cases))} sections a note at the start, " +
                "$restructured notes had sections joined or cut, $cutShort were followed only part of the way " +
                "(the whole note stopped reopening as shown). No difference.\n",
        )
    }

    /**
     * Counts the differences without failing, by what differed and the kind of edit, and
     * writes a minimized example of each of the commonest: the way to see what is left.
     * Runs only when asked for: `-Phyphen.sections.survey=<seconds>`.
     */
    @Test
    fun surveyOfDifferences() {
        val surveySeconds = System.getProperty("hyphen.sections.survey")?.toIntOrNull() ?: return
        val random = Random(seed)
        val deadline = System.nanoTime() + surveySeconds * 1_000_000_000L
        val counts = sortedMapOf<String, Int>()
        val examples = mutableMapOf<String, Pair<EditorCase, Int>>()
        var cases = 0
        var same = 0
        var cutShort = 0
        while (System.nanoTime() < deadline) {
            val chooser = Chooser { bound -> random.nextInt(bound) }
            val size = chooser.pick(ScriptGen.sectionSizes)
            val case = ScriptGen.longCase(chooser)
            cases++
            val outcome = runCase(case, size)
            val difference = outcome.difference
            if (difference == null) {
                // A case the whole note stopped being a model for was not compared to its
                // end: it is neither the same nor different.
                if (outcome.modelLost) cutShort++ else same++
                continue
            }
            val edit = case.script.getOrNull(difference.step)
            val kind = when (edit) {
                null -> if (difference.step < 0) "opening" else "end"
                is Edit.ToggleStyle -> "ToggleStyle ${edit.style}"
                else -> edit::class.simpleName ?: "edit"
            }
            val label = "${difference.what}, after $kind"
            counts.merge(label, 1, Int::plus)
            examples.putIfAbsent(label, case to size)
        }
        val shown = counts.entries.sortedByDescending { it.value }.take(10).map { it.key }
        val text = StringBuilder()
        text.append(
            "Section model survey, seed $seed, $surveySeconds s: $cases notes, $same the same " +
                "(${"%.1f".format(Locale.ROOT, same * 100.0 / maxOf(1, cases))}%), $cutShort followed only part of the way.\n",
        )
        counts.entries.sortedByDescending { it.value }.forEach { text.append("  ${it.value.toString().padStart(6)}  ${it.key}\n") }
        for (label in shown) {
            val (case, size) = examples.getValue(label)
            val first = runCase(case, size).difference ?: continue
            val (small, again) = minimized(case, size, first)
            text.append("\n-- $label (size $size)\n$size\t${EditScript.quote(small.source)}\t${EditScript.encode(small.script).replace("\n", "; ")}\n$again\n")
        }
        CorpusRunner.report("section-model-survey.txt", text.toString())
    }

    private fun runCase(case: EditorCase, size: Int): SectionModel.Outcome = try {
        SectionModel.run(case.source, case.script, size)
    } catch (t: Throwable) {
        SectionModel.Outcome(SectionModel.Difference(-1, "threw", t.stackTraceToString().lineSequence().take(12).joinToString("\n")), 0, 0, false)
    }

    /**
     * A smaller case that differs the same way, with its difference. The model skips undo
     * and redo, so they are taken out first; and if the shrunk case does not differ after
     * all, the case as it was found is reported.
     */
    private fun minimized(case: EditorCase, size: Int, difference: SectionModel.Difference): Pair<EditorCase, SectionModel.Difference> {
        val plain = EditorCase(case.source, case.script.filter { it != Edit.Undo && it != Edit.Redo })
        val small = Shrink.minimize(plain, budget = 1500) { candidate -> runCase(candidate, size).difference?.what == difference.what }
        val again = runCase(small, size).difference
        return if (again != null) small to again else case to difference
    }

    private fun save(case: EditorCase, size: Int, difference: SectionModel.Difference): File {
        val dir = File(System.getProperty("hyphen.reports.dir") ?: "build/reports/hyphen", "section-failures").apply { mkdirs() }
        val name = "${difference.what}-${Integer.toHexString((case.source + EditScript.encode(case.script)).hashCode())}.txt"
        return File(dir, name).apply {
            writeText("size: $size\nsource: ${EditScript.quote(case.source)}\nscript: ${EditScript.encode(case.script).replace("\n", "; ")}\n\n$difference\n")
        }
    }
}
