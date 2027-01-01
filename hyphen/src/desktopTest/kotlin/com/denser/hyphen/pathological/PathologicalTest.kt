package com.denser.hyphen.pathological

import com.denser.hyphen.corpus.CorpusCase
import com.denser.hyphen.corpus.CorpusRunner
import com.denser.hyphen.corpus.Finding
import com.denser.hyphen.corpus.Ratchet
import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.testing.SaveMode
import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.math.ln
import kotlin.test.Test

/**
 * Opens and saves inputs built to be slow or deep.
 *
 * Every pull request runs the nesting cases and each generator at 1/64 of full size.
 * The full sizes take minutes and are started by hand:
 * `./gradlew :hyphen:desktopTest --tests '*PathologicalTest*' -Phyphen.pathological=full`.
 */
class PathologicalTest {

    private class Timing(val millis: Long, val failure: String?)

    private fun openAndSave(text: String, timeoutMillis: Long): Timing {
        val start = System.nanoTime()
        val result = CorpusRunner.guarded(timeoutMillis) { HyphenTextState(text).toMarkdown().length }
        val millis = (System.nanoTime() - start) / 1_000_000
        val failure = result.exceptionOrNull()?.let { if (it is CorpusRunner.TimedOut) "timed-out" else "threw-${CorpusRunner.errorName(it)}" }
        return Timing(millis, failure)
    }

    @Test
    fun smallSizesOpenQuickly() {
        val findings = mutableListOf<Finding>()
        val ran = mutableSetOf<String>()
        val report = StringBuilder()
        fun check(id: String, text: String) {
            ran += id
            val timing = openAndSave(text, SMALL_TIMEOUT_MILLIS)
            report.append("$id: ${text.length / 1024} KB, ${timing.failure ?: "${timing.millis} ms"}\n")
            val kind = timing.failure ?: if (timing.millis > SMALL_BUDGET_MILLIS) "slow" else null
            if (kind != null) findings += Finding(id, "Pathological", SaveMode.Normal, kind, CorpusCase.sha256(text.toByteArray()).take(12))
        }
        Pathological.nesting.forEach { (name, text) -> check("nesting: $name", text) }
        Pathological.generators.forEach { check("small: ${it.name}", it.make(maxOf(1, it.full / 64))) }
        CorpusRunner.report("pathological.txt", report.toString())
        Ratchet("pathological").verify(findings, ran)
    }

    /**
     * Full size, and how the time grows from a quarter of full size to full size. An
     * exponent near 1 is linear; near 2 means twice the text takes four times as long.
     * A throw, a hang or more than ten seconds at full size fails; growth is reported.
     */
    @Test
    fun fullSizesStayWithinBudget() {
        assumeTrue(System.getProperty("hyphen.pathological") == "full", "started by hand: -Phyphen.pathological=full")
        val findings = mutableListOf<Finding>()
        val ran = mutableSetOf<String>()
        val report = StringBuilder("name\tKB\tn/16 ms\tn/4 ms\tn ms\tgrowth\n")
        for (generator in Pathological.generators) {
            val id = "full: ${generator.name}"
            ran += id
            val sizes = listOf(generator.full / 16, generator.full / 4, generator.full)
            val timings = mutableListOf<Timing>()
            for (n in sizes) {
                // Once a size has failed, the larger ones would only fail more slowly.
                timings += if (timings.lastOrNull()?.failure != null) {
                    Timing(0, "skipped")
                } else {
                    // The faster of two runs: the first also pays for warming up.
                    val text = generator.make(n)
                    val first = openAndSave(text, FULL_TIMEOUT_MILLIS)
                    if (first.failure != null) first else openAndSave(text, FULL_TIMEOUT_MILLIS).let { if (it.failure == null && it.millis < first.millis) it else first }
                }
            }
            val quarter = timings[1]
            val whole = timings[2]
            // Short times are mostly noise, so growth is only judged once it takes a while.
            val growth = if (quarter.failure == null && whole.failure == null && quarter.millis >= 20 && whole.millis >= 200) {
                ln(whole.millis.toDouble() / quarter.millis) / ln(4.0)
            } else null
            val text = generator.make(generator.full)
            report.append("${generator.name}\t${text.length / 1024}\t")
            report.append(timings.joinToString("\t") { it.failure ?: it.millis.toString() })
            report.append("\t${growth?.let { String.format(java.util.Locale.ROOT, "%.2f", it) } ?: "-"}\n")
            val failure = timings.firstNotNullOfOrNull { it.failure?.takeIf { f -> f != "skipped" } }
            // Growth is reported but not judged: it differs from machine to machine.
            val kind = when {
                failure != null -> failure
                whole.millis > FULL_BUDGET_MILLIS -> "slow"
                else -> null
            }
            if (kind != null) findings += Finding(id, "Pathological", SaveMode.Normal, kind, CorpusCase.sha256(generator.name.toByteArray()).take(12))
        }
        CorpusRunner.report("pathological-full.tsv", report.toString())
        Ratchet("pathological-full").verify(findings, ran)
    }

    private companion object {
        const val SMALL_BUDGET_MILLIS = 2_000L
        const val SMALL_TIMEOUT_MILLIS = 10_000L
        const val FULL_BUDGET_MILLIS = 10_000L
        const val FULL_TIMEOUT_MILLIS = 60_000L
    }
}
