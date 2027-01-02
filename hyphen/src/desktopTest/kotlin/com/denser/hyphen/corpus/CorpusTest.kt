package com.denser.hyphen.corpus

import com.denser.hyphen.testing.SaveMode
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Opens and saves every pinned outside input, and checks the result against the lists of
 * known failures. The inputs are downloaded by the `fetchCorpus` task.
 */
class CorpusTest {

    /** The 728 examples of the GFM specification: the set the gates are counted on. */
    @Test
    fun tierA_gfmSpecification() = openSave("A", "tier-a", listOf("gfm-spec", "gfm-extensions", "gfm-regression"), combinedAs = "GFM specification")

    @Test
    fun tierA_otherCmarkGfmFiles() = openSave(
        "A-extra",
        "tier-a-extra",
        listOf("gfm-smart-punct", "gfm-full-info-string", "gfm-table-style-attributes", "gfm-afl-seed"),
    )

    /** One typed letter per line of each of the 728: the edit must stay in its block. */
    @Test
    fun tierA_editsStayInTheirBlock() = blockEdits("A", "tier-a-block-edits", listOf("gfm-spec", "gfm-extensions", "gfm-regression"))

    /** The test suites of ten other Markdown parsers, as collected by mdastic. */
    @Test
    fun tierB_otherParsersTestSuites() = openSave("B", "tier-b", listOf("mdastic"), byGroup = true)

    /** The Markdific compatibility document, whole and section by section. */
    @Test
    fun tierC_compatibilityDocument() = openSave("C", "tier-c", listOf("markdific"))

    @Test
    fun tierC_editsStayInTheirBlock() = blockEdits("C", "tier-c-block-edits", listOf("markdific"))

    /**
     * Real public documents: book chapters, design documents, documentation sites with
     * front matter, and READMEs. Every pull request runs the same 200 of them (the ten
     * largest and a fixed spread of the rest). `-Phyphen.realDocs=all` runs every one,
     * and then only reports, because the list of known failures covers the 200.
     */
    @Test
    fun tierF_realDocuments() {
        assumeFetched("F")
        val all = Corpus.suites("real-").flatMap { Corpus.load(it) }
        assertTrue(all.isNotEmpty(), "tier F was not fetched")
        val everything = System.getProperty("hyphen.realDocs") == "all"
        val cases = if (everything) all else sampleOf(all, 200)
        val findings = mutableListOf<Finding>()
        val report = StringBuilder("${cases.size} of ${all.size} real documents, ${cases.sumOf { it.text.length } / 1024} KB\n")
        for (mode in SaveMode.entries) {
            cases.groupBy { it.suite }.toSortedMap().forEach { (suite, suiteCases) ->
                val (suiteFindings, summary) = CorpusRunner.openSave(suite, suiteCases, mode)
                findings += suiteFindings
                report.append(summary).append('\n')
            }
        }
        // How long the largest take to open, which is what a reader waits for.
        report.append("Opening time of the ten largest:\n")
        cases.sortedByDescending { it.text.length }.take(10).forEach { case ->
            val start = System.nanoTime()
            val opened = CorpusRunner.guarded { com.denser.hyphen.state.HyphenTextState(case.text) }
            val ms = (System.nanoTime() - start) / 1_000_000
            report.append("  ${case.text.length / 1024} KB in $ms ms${if (opened.isFailure) " (threw)" else ""}: ${case.id}\n")
        }
        CorpusRunner.report(if (everything) "tier-f-all.txt" else "tier-f.txt", report.toString())
        if (!everything) Ratchet("tier-f").verify(findings, cases.map { it.id }.toSet(), complete = false)
    }

    /** The ten largest, then the rest in the order of a hash of their names, up to [size]. */
    private fun sampleOf(all: List<CorpusCase>, size: Int): List<CorpusCase> {
        val largest = all.sortedWith(compareByDescending<CorpusCase> { it.text.length }.thenBy { it.id }).take(10)
        val rest = (all - largest.toSet()).sortedBy { CorpusCase.sha256(it.id.toByteArray()) }
        return (largest + rest).take(size)
    }

    /**
     * Hand-started tiers: MDX inputs and the public OSS-Fuzz corpora. They run only when
     * fetched (`-Pcorpus.tiers=B-mdx,G`). The OSS-Fuzz copies are not pinned, so there is
     * no list of known failures for them: the counts are reported and every crash is
     * written out as a case to minimize and keep.
     */
    @Test
    fun manualTiers() {
        val suites = listOf("mdastic-mdx", "oss-fuzz-cmark", "oss-fuzz-md4c", "oss-fuzz-pulldown-cmark").filter { Corpus.has(it) }
        assumeFalse(suites.isEmpty(), "no hand-started tier was fetched")
        val report = StringBuilder()
        for (suite in suites) {
            val cases = Corpus.load(suite)
            val (findings, summary) = CorpusRunner.openSave(suite, cases, SaveMode.Normal)
            report.append(summary).append('\n')
            val byId = cases.associateBy { it.id }
            findings.filter { it.check == "NoThrow" }.forEach { finding ->
                val case = byId.getValue(finding.inputId)
                report.append("  crash ${finding.kind}: ${finding.inputId}\n")
                com.denser.hyphen.random.RandomChecks.saveFailure(
                    "manual-tier-failures", suite,
                    com.denser.hyphen.testing.EditorCase(case.text, emptyList()),
                    com.denser.hyphen.testing.Violation(com.denser.hyphen.testing.Rule.NoThrow, -1, null, finding.kind.substringBefore(':'), finding.kind),
                )
            }
        }
        CorpusRunner.report("manual-tiers.txt", report.toString())
    }

    /** Leaves a test out when the corpus, or the [tier] it reads, was not fetched on purpose. */
    private fun assumeFetched(tier: String) {
        assumeFalse(Corpus.skipped, "the corpus was left out with -Pcorpus.offline=skip")
        assumeTrue(Corpus.fetched(tier), "tier $tier was left out with -Pcorpus.tiers")
    }

    private fun openSave(tier: String, name: String, suites: List<String>, combinedAs: String? = null, byGroup: Boolean = false) {
        assumeFetched(tier)
        val findings = mutableListOf<Finding>()
        val ran = mutableSetOf<String>()
        val report = StringBuilder()
        val differences = StringBuilder()
        for (mode in SaveMode.entries) {
            val summaries = mutableListOf<SuiteSummary>()
            for (suite in suites) {
                val cases = Corpus.load(suite)
                ran += cases.map { it.id }
                if (byGroup) {
                    cases.groupBy { it.group }.toSortedMap().forEach { (group, groupCases) ->
                        val (groupFindings, summary) = CorpusRunner.openSave("$suite/$group", groupCases, mode, differences)
                        findings += groupFindings
                        summaries += summary
                    }
                } else {
                    val (suiteFindings, summary) = CorpusRunner.openSave(suite, cases, mode, differences)
                    findings += suiteFindings
                    summaries += summary
                }
            }
            summaries.forEach { report.append(it).append('\n') }
            if (summaries.size > 1) {
                report.append(
                    SuiteSummary(
                        combinedAs ?: "$name total", mode,
                        summaries.sumOf { it.total }, summaries.sumOf { it.identical }, summaries.sumOf { it.sameMeaning },
                        summaries.sumOf { it.differentMeaning }, summaries.sumOf { it.crashed }, summaries.sumOf { it.unstable },
                    ),
                ).append('\n')
            }
        }
        CorpusRunner.report("$name.txt", report.toString())
        // Every case that saves differently, with its source and what was saved.
        CorpusRunner.reportQuietly("$name-differences.txt", differences.toString())
        Ratchet(name).verify(findings, ran)
    }

    private fun blockEdits(tier: String, name: String, suites: List<String>) {
        assumeFetched(tier)
        val cases = suites.flatMap { Corpus.load(it) }
        val findings = mutableListOf<Finding>()
        val ran = mutableSetOf<String>()
        val report = StringBuilder()
        for (mode in SaveMode.entries) {
            val (modeFindings, modeRan) = CorpusRunner.blockEdits(cases, mode)
            findings += modeFindings
            ran += modeRan
            report.append("$name [$mode]: ${modeRan.size} edits in ${cases.size} inputs, ${modeFindings.size} broke a rule: ")
            report.append(modeFindings.groupingBy { "${it.label} ${it.kind}" }.eachCount().toSortedMap()).append('\n')
        }
        CorpusRunner.report("$name.txt", report.toString())
        Ratchet(name).verify(findings, ran)
    }
}
