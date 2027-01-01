package com.denser.hyphen.random

import com.denser.hyphen.corpus.CorpusRunner
import com.denser.hyphen.testing.EditScript
import com.denser.hyphen.testing.EditorCase
import com.denser.hyphen.testing.EditorRules
import com.denser.hyphen.testing.Rule
import com.denser.hyphen.testing.SaveMode
import com.denser.hyphen.testing.Violation
import java.io.File

/**
 * What the random tests (property tests and fuzzers) hold the editor to.
 *
 * Random tests cannot use a list of known failing inputs, because they make new inputs
 * every run. They use a list of rules instead: `enforced-rules.txt` names the rules with
 * no known fault left, and a random test fails the build only on those. A rule is added
 * when the last fault class that breaks it is fixed. Set `-Phyphen.rules=all` (or a list of
 * rule numbers) to hunt with more rules than are enforced.
 */
object RandomChecks {

    val enforcedRules: Set<Rule> by lazy {
        val override = System.getProperty("hyphen.rules").orEmpty()
        when {
            override == "all" -> Rule.entries.toSet()
            override.isNotBlank() -> override.split(',').map { number -> Rule.entries.first { it.number == number.trim().toInt() } }.toSet()
            else -> javaClass.getResourceAsStream("/enforced-rules.txt")!!.bufferedReader().readLines()
                .map { it.substringBefore('#').trim() }
                .filter { it.isNotEmpty() }
                .map { Rule.valueOf(it) }
                .toSet()
        }
    }

    /** The first violation of [rules], with a hang or a stack overflow counted as a throw. */
    fun check(case: EditorCase, rules: Set<Rule>, mode: SaveMode = SaveMode.Normal): Violation? =
        CorpusRunner.guarded { EditorRules.checkScript(case.source, case.script, mode, rules) }
            .getOrElse { Violation(Rule.NoThrow, -1, null, "check", it.toString(), it) }

    /** Shrinks [case] while it still breaks the same rule in the same way. */
    fun minimize(case: EditorCase, violation: Violation, rules: Set<Rule>): EditorCase =
        Shrink.minimize(case) { candidate ->
            val again = check(candidate, rules)
            again != null && again.rule == violation.rule && again.kind == violation.kind
        }

    /** A saved failure in the format `regressions/` holds, ready to be reviewed and moved there. */
    fun regressionJson(id: String, foundBy: String, case: EditorCase, violation: Violation): String = buildString {
        append("{\n")
        append("  \"id\": ${EditScript.quote(id)},\n")
        append("  \"foundBy\": ${EditScript.quote(foundBy)},\n")
        append("  \"rule\": ${EditScript.quote(violation.rule.name)},\n")
        append("  \"kind\": ${EditScript.quote(CorpusRunner.kindOf(violation))},\n")
        append("  \"userReachable\": \"unknown\",\n")
        append("  \"source\": ${EditScript.quote(case.source)},\n")
        append("  \"script\": [")
        append(case.script.joinToString(",") { "\n    " + EditScript.quote(EditScript.encode(it)) })
        append(if (case.script.isEmpty()) "]\n" else "\n  ]\n")
        append("}\n")
    }

    /** Writes a minimized failure under `build/reports/hyphen/<folder>/` and returns the file. */
    fun saveFailure(folder: String, foundBy: String, case: EditorCase, violation: Violation): File {
        val dir = File(System.getProperty("hyphen.reports.dir") ?: "build/reports/hyphen", folder).apply { mkdirs() }
        val id = "rule${violation.rule.number}-${violation.kind}-" +
            com.denser.hyphen.corpus.CorpusCase.sha256((case.source + "\u0000" + EditScript.encode(case.script)).toByteArray()).take(8)
        return File(dir, "$id.json").apply { writeText(regressionJson(id, foundBy, case, violation)) }
    }
}
