package com.denser.hyphen.random

import com.denser.hyphen.corpus.CorpusRunner
import com.denser.hyphen.testing.EditorCase
import com.denser.hyphen.testing.Rule
import io.kotest.property.Arb
import io.kotest.property.Constraints
import io.kotest.property.PropTestConfig
import io.kotest.property.Shrinker
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds

/**
 * Small generated notes with up to six edits each, checked against the rules.
 *
 * Runs for a fixed time, not a fixed count. The seed is printed on failure; pass
 * `-Phyphen.seed=<n>` to repeat a run and `-Phyphen.property.seconds=<n>` to run longer.
 */
class EditorPropertyTest {

    private val seconds = System.getProperty("hyphen.property.seconds")?.toIntOrNull() ?: 30
    private val seed = System.getProperty("hyphen.seed")?.toLongOrNull()

    private val cases: Arb<EditorCase> = arbitrary(Shrinker { Shrink.candidates(it) }) { source ->
        ScriptGen.case(Chooser { bound -> source.random.nextInt(bound) })
    }

    /** Fails on the first generated case that breaks an enforced rule, shrunk. */
    @Test
    fun generatedNotesKeepTheEnforcedRules() {
        val rules = RandomChecks.enforcedRules
        if (rules.isEmpty()) return
        runBlocking {
            checkAll(PropTestConfig(seed = seed, constraints = Constraints.duration(seconds.seconds)), cases) { case ->
                val violation = RandomChecks.check(case, rules)
                if (violation != null) {
                    val file = RandomChecks.saveFailure("property-failures", "property test", case.resolved(), violation)
                    fail("$violation\n\nsource: ${com.denser.hyphen.testing.EditScript.quote(case.source)}\n" +
                        "script:\n${com.denser.hyphen.testing.EditScript.encode(case.resolved().script)}\nsaved to $file")
                }
            }
        }
    }

    /**
     * Counts how generated cases break each rule, without failing: the numbers a gate
     * comment quotes, and the way to see which fault classes are left. Each class is also
     * counted by the kind of edit that broke the rule, and one minimized example of each
     * of the most common of those is written to `build/reports/hyphen/survey-failures/`.
     */
    @Test
    fun surveyOfAllRules() {
        val surveySeconds = System.getProperty("hyphen.survey.seconds")?.toIntOrNull() ?: 5
        val surveySeed = seed ?: 20260101L
        val random = Random(surveySeed)
        val deadline = System.nanoTime() + surveySeconds * 1_000_000_000L
        val allRules = Rule.entries.toSet()
        val counts = sortedMapOf<String, Int>()
        val editCounts = sortedMapOf<String, Int>()
        val examples = mutableMapOf<String, Pair<EditorCase, com.denser.hyphen.testing.Violation>>()
        var total = 0
        var clean = 0
        while (System.nanoTime() < deadline) {
            val case = ScriptGen.case(Chooser { bound -> random.nextInt(bound) })
            total++
            val violation = RandomChecks.check(case, allRules)
            if (violation == null) {
                clean++
                continue
            }
            val label = "rule ${violation.rule.number} ${CorpusRunner.kindOf(violation)}" + if (violation.step < 0) " (on open)" else ""
            counts.merge(label, 1, Int::plus)
            val byEdit = "$label, after ${editKind(violation.edit)}"
            editCounts.merge(byEdit, 1, Int::plus)
            examples.putIfAbsent(byEdit, case to violation)
        }
        val shown = editCounts.entries.sortedByDescending { it.value }.take(SURVEY_EXAMPLES).map { it.key }
        if (System.getProperty("hyphen.survey.minimize") != "false") {
            shown.forEach { key ->
                val (case, violation) = examples.getValue(key)
                RandomChecks.saveFailure("survey-failures", "property survey, seed $surveySeed", RandomChecks.minimize(case, violation, allRules), violation)
            }
        }
        CorpusRunner.report(
            "property-survey.txt",
            buildString {
                append("Property survey, seed $surveySeed, $surveySeconds s: $total cases, $clean broke no rule (${percent(clean, total)}).\n")
                append("First rule broken, by class:\n")
                counts.entries.sortedByDescending { it.value }.forEach { append("  ${it.value.toString().padStart(6)}  ${percent(it.value, total).padStart(6)}  ${it.key}\n") }
                append("By the edit that broke the rule:\n")
                editCounts.entries.sortedByDescending { it.value }.take(40).forEach { append("  ${it.value.toString().padStart(6)}  ${percent(it.value, total).padStart(6)}  ${it.key}\n") }
            },
        )
    }

    /** `ToggleStyle Bold`, `Insert`, `Enter`: what kind of edit it was, without its place. */
    private fun editKind(edit: com.denser.hyphen.testing.Edit?): String = when (edit) {
        null -> "opening"
        is com.denser.hyphen.testing.Edit.ToggleStyle -> "ToggleStyle ${edit.style}"
        else -> edit::class.simpleName ?: "edit"
    }

    private val SURVEY_EXAMPLES = System.getProperty("hyphen.survey.examples")?.toIntOrNull() ?: 12

    private fun percent(part: Int, whole: Int): String = if (whole == 0) "-" else "%.1f%%".format(part * 100.0 / whole)
}
