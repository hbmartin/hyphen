package com.denser.hyphen.corpus

import com.denser.hyphen.testing.SaveMode
import org.junit.jupiter.api.Assumptions.assumeFalse
import kotlin.test.Test

/**
 * Opens and saves every pinned outside input, and checks the result against the lists of
 * known failures. The inputs are downloaded by the `fetchCorpus` task.
 */
class CorpusTest {

    /** The 728 examples of the GFM specification: the set the gates are counted on. */
    @Test
    fun tierA_gfmSpecification() = openSave("tier-a", listOf("gfm-spec", "gfm-extensions", "gfm-regression"), combinedAs = "GFM specification")

    @Test
    fun tierA_otherCmarkGfmFiles() = openSave(
        "tier-a-extra",
        listOf("gfm-smart-punct", "gfm-full-info-string", "gfm-table-style-attributes", "gfm-afl-seed"),
    )

    /** One typed letter per line of each of the 728: the edit must stay in its block. */
    @Test
    fun tierA_editsStayInTheirBlock() = blockEdits("tier-a-block-edits", listOf("gfm-spec", "gfm-extensions", "gfm-regression"))

    /** The test suites of ten other Markdown parsers, as collected by mdastic. */
    @Test
    fun tierB_otherParsersTestSuites() = openSave("tier-b", listOf("mdastic"), byGroup = true)

    /** The Markdific compatibility document, whole and section by section. */
    @Test
    fun tierC_compatibilityDocument() = openSave("tier-c", listOf("markdific"))

    @Test
    fun tierC_editsStayInTheirBlock() = blockEdits("tier-c-block-edits", listOf("markdific"))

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

    private fun openSave(name: String, suites: List<String>, combinedAs: String? = null, byGroup: Boolean = false) {
        assumeFalse(Corpus.skipped, "the corpus was left out with -Pcorpus.offline=skip")
        val findings = mutableListOf<Finding>()
        val ran = mutableSetOf<String>()
        val report = StringBuilder()
        for (mode in SaveMode.entries) {
            val summaries = mutableListOf<SuiteSummary>()
            for (suite in suites) {
                val cases = Corpus.load(suite)
                ran += cases.map { it.id }
                if (byGroup) {
                    cases.groupBy { it.group }.toSortedMap().forEach { (group, groupCases) ->
                        val (groupFindings, summary) = CorpusRunner.openSave("$suite/$group", groupCases, mode)
                        findings += groupFindings
                        summaries += summary
                    }
                } else {
                    val (suiteFindings, summary) = CorpusRunner.openSave(suite, cases, mode)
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
        Ratchet(name).verify(findings, ran)
    }

    private fun blockEdits(name: String, suites: List<String>) {
        assumeFalse(Corpus.skipped, "the corpus was left out with -Pcorpus.offline=skip")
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
