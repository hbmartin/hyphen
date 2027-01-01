package com.denser.hyphen.corpus

import com.denser.hyphen.oracle.HtmlOracle
import com.denser.hyphen.testing.Edit
import com.denser.hyphen.testing.EditScript
import com.denser.hyphen.testing.EditorRules
import com.denser.hyphen.testing.OpenSaveResult
import com.denser.hyphen.testing.Rule
import com.denser.hyphen.testing.SaveMode
import com.denser.hyphen.testing.Violation
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/** Counts for one suite in one save mode: the three-way split the gates are written in. */
data class SuiteSummary(
    val suite: String,
    val mode: SaveMode,
    val total: Int,
    val identical: Int,
    val sameMeaning: Int,
    val differentMeaning: Int,
    val crashed: Int,
    val unstable: Int,
) {
    override fun toString(): String =
        "$suite [$mode]: $total inputs, $identical identical, $sameMeaning different text with the same meaning, " +
            "$differentMeaning different meaning, $crashed crashed; second save differs for $unstable"
}

object CorpusRunner {

    /**
     * Stack for the thread a check runs on. Fixed, so a deeply nested input overflows on
     * every machine or on none; 1 MB is what an Android background thread gets.
     */
    const val STACK_BYTES = 1L shl 20

    /** An input that takes longer than this is reported as a hang. */
    const val TIMEOUT_MILLIS = 30_000L

    class TimedOut(millis: Long = TIMEOUT_MILLIS) : RuntimeException("did not finish in ${millis / 1000} s")

    /** Runs [block] on a thread with a fixed stack, giving up after [timeoutMillis]. */
    fun <T> guarded(timeoutMillis: Long = TIMEOUT_MILLIS, block: () -> T): Result<T> {
        val outcome = AtomicReference<Result<T>?>(null)
        val thread = Thread(null, {
            outcome.set(try { Result.success(block()) } catch (t: Throwable) { Result.failure(t) })
        }, "hyphen-check", STACK_BYTES)
        thread.isDaemon = true
        thread.start()
        thread.join(timeoutMillis)
        return outcome.get() ?: Result.failure(TimedOut(timeoutMillis))
    }

    /**
     * Rules 1 to 3 on every case. When [differences] is given, each case that saves
     * differently is written to it with its source and what was saved.
     */
    fun openSave(
        suite: String,
        cases: List<CorpusCase>,
        mode: SaveMode,
        differences: StringBuilder? = null,
    ): Pair<List<Finding>, SuiteSummary> {
        val findings = mutableListOf<Finding>()
        var identical = 0
        var same = 0
        var different = 0
        var crashed = 0
        var unstable = 0
        for (case in cases) {
            val result = guarded { EditorRules.checkOpenSave(case.text, mode) }
                .getOrElse { OpenSaveResult(case.text, it, "open", null, null) }
            val saved = result.saved
            when {
                result.crash != null -> {
                    crashed++
                    findings += Finding(case.id, Rule.NoThrow, mode, "crash-${result.crashStage}:${errorName(result.crash)}", case.hash)
                }
            }
            if (saved != null) {
                if (result.identical) {
                    identical++
                } else {
                    val kind = when (guarded { HtmlOracle.sameMeaning(case.text, saved) }.getOrNull()) {
                        true -> "same-meaning".also { same++ }
                        false -> "different-meaning".also { different++ }
                        null -> "different-meaning-oracle-failed".also { different++ }
                    }
                    findings += Finding(case.id, Rule.OpenSaveIdentical, mode, kind, case.hash)
                    differences?.append(
                        "${case.id} [$mode] $kind\n  source ${EditScript.quote(case.text)}\n  saved  ${EditScript.quote(saved)}\n",
                    )
                }
                if (result.resaved != null && !result.stable) {
                    unstable++
                    findings += Finding(case.id, Rule.SaveReopenSaveStable, mode, "second-save", case.hash)
                }
            }
        }
        return findings to SuiteSummary(suite, mode, cases.size, identical, same, different, crashed, unstable)
    }

    /**
     * Types one letter into the middle of up to [perCase] lines of each case and checks
     * that nothing throws, no raw block goes stale, and only the edited block changes.
     */
    fun blockEdits(cases: List<CorpusCase>, mode: SaveMode, perCase: Int = 8): Pair<List<Finding>, Set<String>> {
        val findings = mutableListOf<Finding>()
        val ran = mutableSetOf<String>()
        val rules = setOf(Rule.NoThrow, Rule.RawBlocksCurrent, Rule.EditStaysInBlock)
        for (case in cases) {
            val positions = guarded { editPositions(case.text, perCase) }.getOrElse { emptyList() }
            for (position in positions) {
                val id = "${case.id}@$position"
                ran += id
                val violation = guarded { EditorRules.checkScript(case.text, listOf(Edit.Insert(position, "x")), mode, rules) }
                    .getOrElse { Violation(Rule.NoThrow, 0, null, "edit", it.toString(), it) }
                if (violation != null && violation.step >= 0) {
                    findings += Finding(id, violation.rule, mode, kindOf(violation), case.hash)
                }
            }
        }
        return findings to ran
    }

    /** The middle of each line that has text, thinned evenly to at most [limit]. */
    private fun editPositions(source: String, limit: Int): List<Int> {
        val text = com.denser.hyphen.state.HyphenTextState(source).text
        val middles = mutableListOf<Int>()
        var lineStart = 0
        while (lineStart <= text.length) {
            val lineEnd = text.indexOf('\n', lineStart).let { if (it == -1) text.length else it }
            if (text.substring(lineStart, lineEnd).isNotBlank()) middles += (lineStart + lineEnd) / 2
            lineStart = lineEnd + 1
        }
        if (middles.size <= limit) return middles
        return (0 until limit).map { middles[it * middles.size / limit] }
    }

    fun kindOf(violation: Violation): String =
        if (violation.error != null) "${violation.kind}:${errorName(violation.error)}" else violation.kind

    fun errorName(t: Throwable): String = when (t) {
        is TimedOut -> "timeout"
        else -> t::class.simpleName ?: "Throwable"
    }

    /** Appends to `build/reports/hyphen/<name>`, the numbers a gate comment quotes. */
    /** Like [report], for a file too long to print. */
    fun reportQuietly(name: String, text: String) {
        val dir = File(System.getProperty("hyphen.reports.dir") ?: "build/reports/hyphen").apply { mkdirs() }
        File(dir, name).writeText(text)
    }

    fun report(name: String, text: String) {
        val dir = File(System.getProperty("hyphen.reports.dir") ?: "build/reports/hyphen").apply { mkdirs() }
        File(dir, name).writeText(text)
        println(text)
    }
}
