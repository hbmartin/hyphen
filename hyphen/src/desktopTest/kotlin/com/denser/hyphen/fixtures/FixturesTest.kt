package com.denser.hyphen.fixtures

import com.denser.hyphen.corpus.CorpusCase
import com.denser.hyphen.corpus.CorpusRunner
import com.denser.hyphen.corpus.Finding
import com.denser.hyphen.corpus.Ratchet
import com.denser.hyphen.testing.EditScript
import com.denser.hyphen.testing.EditorRules
import com.denser.hyphen.testing.Rule
import com.denser.hyphen.testing.SaveMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** Our own fixtures and the failures saved from random tests. */
class FixturesTest {

    /** Rules 1 to 5 on every fixture, in both save modes. */
    @Test
    fun fixturesKeepTheFileRules() {
        val cases = Fixtures.all()
        assertTrue(cases.size >= 100, "expected the fixture set, found ${cases.size} files")
        val findings = mutableListOf<Finding>()
        val report = StringBuilder()
        for (mode in SaveMode.entries) {
            val (openSave, summary) = CorpusRunner.openSave("fixtures", cases, mode)
            findings += openSave
            report.append(summary).append('\n')
            // Rules 4 and 5 on the file as opened. Rule 3 is already counted above.
            val rules = setOf(Rule.NoThrow, Rule.MatchesFreshLoad, Rule.RawBlocksCurrent)
            for (case in cases) {
                val violation = CorpusRunner.guarded { EditorRules.checkScript(case.text, emptyList(), mode, rules) }.getOrNull()
                if (violation != null && violation.rule != Rule.NoThrow) {
                    findings += Finding(case.id, violation.rule, mode, CorpusRunner.kindOf(violation), case.hash)
                }
            }
        }
        CorpusRunner.report("fixtures.txt", report.toString())
        Ratchet("fixtures").verify(findings, cases.map { it.id }.toSet())
    }

    /** Each fixture with a `.expect` file is drawn the way that file says. */
    @Test
    fun fixturesAreDrawnAsExpected() {
        val cases = Fixtures.all()
        val findings = mutableListOf<Finding>()
        val ran = mutableSetOf<String>()
        val details = StringBuilder()
        var withExpectation = 0
        for (case in cases) {
            val expectation = Fixtures.expectation(case.id) ?: continue
            withExpectation++
            ran += case.id
            val unmet = CorpusRunner.guarded { expectation.unmet(case.text) }.getOrElse { listOf("threw ${it::class.simpleName}") }
            if (unmet.isNotEmpty()) {
                findings += Finding(case.id, "Display", SaveMode.Normal, "${unmet.size}-unmet", case.hash)
                details.append("${case.id}:\n").append(unmet.joinToString("") { "  missing: $it\n" })
                details.append(Fixtures.describe(case.text).joinToString("") { "  drawn:   $it\n" })
            }
        }
        CorpusRunner.report(
            "fixtures-display.txt",
            "$withExpectation fixtures say what should be drawn; ${findings.size} are not drawn that way yet.\n$details",
        )
        Ratchet("fixtures-display").verify(findings, ran)
    }

    /**
     * Failures saved from property tests and fuzzers, replayed against all seven rules.
     * A saved case stays here for good: once its fault is fixed it must pass.
     */
    @Test
    fun savedFailuresStayFixed() {
        val dir = File(System.getProperty("hyphen.regressions.dir") ?: error("hyphen.regressions.dir is not set"))
        val findings = mutableListOf<Finding>()
        val ran = mutableSetOf<String>()
        val files = dir.listFiles { file -> file.extension == "json" }.orEmpty().sortedBy { it.name }
        val details = StringBuilder()
        for (file in files) {
            val obj = Json.parseToJsonElement(file.readText()).jsonObject
            val id = obj.getValue("id").jsonPrimitive.content
            val source = obj.getValue("source").jsonPrimitive.content
            val script = obj.getValue("script").jsonArray.map { EditScript.decode(it.jsonPrimitive.content) }
            ran += id
            val hash = CorpusCase("", "", "", emptyList(), source).hash
            for (mode in SaveMode.entries) {
                // Rule 2 first: the file as opened, before any edit.
                val opened = CorpusRunner.guarded { EditorRules.checkOpenSave(source, mode) }.getOrNull()
                if (opened != null && opened.crash == null && !opened.identical) {
                    findings += Finding(id, Rule.OpenSaveIdentical, mode, "differs", hash)
                }
                val violation = CorpusRunner.guarded { EditorRules.checkScript(source, script, mode) }
                    .getOrElse { com.denser.hyphen.testing.Violation(Rule.NoThrow, -1, null, "check", it.toString(), it) }
                if (violation != null) {
                    findings += Finding(id, violation.rule, mode, CorpusRunner.kindOf(violation), hash)
                }
            }
            // A hand-written case can also say exactly what the save must be.
            val expectedSave = obj["expectedSave"]?.jsonPrimitive?.content
            if (expectedSave != null) {
                val saved = CorpusRunner.guarded {
                    val driver = com.denser.hyphen.testing.EditorDriver(source)
                    script.forEach { driver.apply(it) }
                    driver.state.toMarkdown()
                }.getOrNull()
                if (saved != expectedSave) {
                    findings += Finding(id, "ExpectedSave", SaveMode.Normal, if (saved == null) "threw" else "differs", hash)
                    details.append("$id\n  expected ${EditScript.quote(expectedSave)}\n  saved    ${saved?.let { EditScript.quote(it) }}\n")
                }
            }
        }
        CorpusRunner.report("regressions.txt", "${files.size} saved failures; ${findings.map { it.inputId }.toSet().size} still break a rule.\n$details")
        Ratchet("regressions").verify(findings, ran)
    }

    /**
     * Not a check: writes what the editor draws for every fixture to
     * `build/reports/hyphen/fixtures-drawn.txt`, as a starting point for `.expect` files.
     */
    @Test
    fun describeWhatIsDrawn() {
        val out = StringBuilder()
        for (case in Fixtures.all()) {
            out.append("== ${case.id}\n")
            out.append(CorpusRunner.guarded { Fixtures.describe(case.text) }.getOrElse { listOf("threw ${it::class.simpleName}") }.joinToString("") { "$it\n" })
        }
        val dir = File(System.getProperty("hyphen.reports.dir") ?: "build/reports/hyphen").apply { mkdirs() }
        File(dir, "fixtures-drawn.txt").writeText(out.toString())
    }
}
