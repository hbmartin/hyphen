package com.denser.hyphen.document

import com.denser.hyphen.corpus.Corpus
import com.denser.hyphen.corpus.CorpusRunner
import com.denser.hyphen.fixtures.Fixtures
import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.state.SaveCheck
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.test.Test
import kotlin.test.fail

/**
 * Every outside input and every fixture of our own, held in sections.
 *
 * With nothing edited a note in sections must be the same note: the sections put together
 * are the file, each section read on its own shows what that part of the whole file
 * shows, and the note saves as the file. Checked with a section for every block and with
 * sections of a few blocks.
 */
class SectionCorpusTest {

    private class Source(val id: String, val text: String)

    @Test
    fun gfmSpecificationInSections() {
        assumeFalse(Corpus.skipped, "the corpus was left out with -Pcorpus.offline=skip")
        assumeTrue(Corpus.fetched("A"), "tier A was left out with -Pcorpus.tiers")
        check("gfm", listOf("gfm-spec", "gfm-extensions", "gfm-regression").flatMap(Corpus::load).map { Source(it.id, it.text) })
    }

    @Test
    fun compatibilityDocumentInSections() {
        assumeFalse(Corpus.skipped, "the corpus was left out with -Pcorpus.offline=skip")
        assumeTrue(Corpus.fetched("C"), "tier C was left out with -Pcorpus.tiers")
        check("markdific", Corpus.load("markdific").map { Source(it.id, it.text) })
    }

    @Test
    fun ownFixturesInSections() {
        val sources = Fixtures.all().map { Source(it.id, it.text) }
        check(sources.isNotEmpty()) { "no fixtures were found" }
        check("fixtures", sources)
    }

    private fun check(name: String, sources: List<Source>) {
        val problems = ArrayList<String>()
        var sections = 0
        var cut = 0
        for (source in sources) {
            val whole = try {
                HyphenTextState(source.text)
            } catch (_: Exception) {
                continue
            }
            for (size in listOf(1, 40)) {
                val problem = try {
                    val document = HyphenDocument(source.text, sectionSize = size)
                    sections += document.sectionCount
                    if (document.sectionCount > 1) cut++
                    problemOf(source.text, whole, document)
                } catch (t: Throwable) {
                    "threw $t"
                }
                if (problem != null) problems += "${source.id} (sections of $size): $problem"
            }
        }
        CorpusRunner.report(
            "sections-$name.txt",
            "${sources.size} inputs in sections of 1 and of 40: $sections sections, $cut notes of more than one section, " +
                "${problems.size} problems\n" + problems.joinToString("\n"),
        )
        if (problems.isNotEmpty()) {
            fail("${problems.size} of ${sources.size} inputs differ when held in sections:\n" + problems.take(20).joinToString("\n"))
        }
    }

    private fun problemOf(source: String, whole: HyphenTextState, document: HyphenDocument): String? {
        val pieces = (0 until document.sectionCount).joinToString("") { document.sectionMarkdown(it) }
        val body = source.removePrefix("\uFEFF")
        if (pieces != body) return "the sections put together are not the file"
        if (document.toMarkdown() != source) return "saved before anything was read, the note is not the file"
        document.brokenInvariant()?.let { return "cut at a place that is no cut: $it" }

        val shown = document.plainText()
        if (shown != whole.text) {
            return "shows other text than the whole note, first at ${shown.commonPrefixWith(whole.text).length}"
        }
        // Every section has been read now.
        if (document.toMarkdown() != whole.toMarkdown()) return "saves other text than the whole note once read"
        if (document.checkSave() != SaveCheck.Matches && whole.checkSave() == SaveCheck.Matches) {
            return "a section would not reopen as shown: ${document.checkSave()}"
        }
        // The same styles, place for place.
        var offset = 0
        val styles = ArrayList<String>()
        for (index in 0 until document.sectionCount) {
            val state = document.section(index)
            state.spans.mapTo(styles) { "${it.style::class.simpleName} ${it.start + offset}-${it.end + offset}" }
            offset += state.text.length
        }
        val wholeStyles = whole.spans.map { "${it.style::class.simpleName} ${it.start}-${it.end}" }
        if (styles.sorted() != wholeStyles.sorted()) {
            val extra = (styles - wholeStyles.toSet()).take(3)
            val missing = (wholeStyles - styles.toSet()).take(3)
            return "other styles than the whole note: only in sections $extra, only whole $missing"
        }
        return null
    }
}
