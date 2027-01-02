package com.denser.hyphen.bench

import com.denser.hyphen.sample.files.BenchNotes
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.text.TextRange
import com.denser.hyphen.corpus.CorpusRunner
import com.denser.hyphen.document.HyphenDocument
import com.denser.hyphen.field.FieldKind
import com.denser.hyphen.field.FieldSession
import com.denser.hyphen.field.withField
import com.denser.hyphen.testing.Edit
import com.denser.hyphen.testing.EditorDriver
import com.denser.hyphen.ui.HyphenBasicTextEditor
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Times one keystroke in the real text field, drawn off screen.
 *
 * Median of 15 keys after 6 warm-up keys, in a 600 x 800 field, typed into a plain
 * sentence nearest the middle of the note. The time covers the key, the editor's own
 * work, layout and drawing. "Editor code only" is the same key through the headless
 * driver, which leaves out layout and drawing. "Sections" is the same note held as a
 * [HyphenDocument], each section in a text field of its own in a lazy column, so that
 * only the sections on the page are laid out.
 *
 * Started by hand: `./gradlew :hyphen:keystrokeBench`. Times depend on the machine, so a
 * result is only compared with a baseline from the same machine (`-Pbench.baseline`).
 */
class KeystrokeBench {

    private class Row(val note: String, val kb: Int, val mountedAs: String, val medianMs: Double, val minMs: Double, val maxMs: Double) {
        val key: String get() = "$note\t$kb\t$mountedAs"
    }

    @Test
    fun keystrokeTimes() {
        assumeTrue(System.getProperty("hyphen.bench") == "true", "started by hand: ./gradlew :hyphen:keystrokeBench")
        val sizes = (System.getProperty("hyphen.bench.sizes") ?: "10,50,150").split(',').map { it.trim().toInt() }
        val rows = mutableListOf<Row>()
        for (kind in BenchNotes.Kind.entries) {
            for (kb in sizes) {
                val note = BenchNotes.make(kind, kb * 1024)
                rows += time(kind.name, kb, "editor", note) { FieldKind.Hyphen }
                rows += driverOnly(kind.name, kb, note)
                rows += sectioned(kind.name, kb, note)
                if (kind == BenchNotes.Kind.Styled) rows += time(kind.name, kb, "plain text field", note) { FieldKind.PlainTextField }
            }
        }

        val table = StringBuilder("note\tkB\tfield\tmedian ms\tmin ms\tmax ms\n")
        rows.forEach { table.append("${it.key}\t${fmt(it.medianMs)}\t${fmt(it.minMs)}\t${fmt(it.maxMs)}\n") }
        CorpusRunner.report("keystroke-bench.tsv", table.toString())
        CorpusRunner.report("keystroke-bench-sections.txt", sectionNotes.toString())
        println(table)
        println(sectionNotes)

        val baselinePath = System.getProperty("hyphen.bench.baseline") ?: return
        val tolerance = (System.getProperty("hyphen.bench.tolerance") ?: "1.25").toDouble()
        val baseline = File(baselinePath).readLines().drop(1).filter { it.isNotBlank() }.associate { line ->
            val cells = line.split('\t')
            "${cells[0]}\t${cells[1]}\t${cells[2]}" to cells[3].toDouble()
        }
        val slower = rows.mapNotNull { row ->
            val before = baseline[row.key] ?: return@mapNotNull null
            // Very short times are mostly noise; compare only what a reader would feel.
            if (row.medianMs > before * tolerance && row.medianMs - before > 2.0) {
                "${row.key.replace('\t', ' ')}: ${fmt(before)} ms before, ${fmt(row.medianMs)} ms now"
            } else null
        }
        assertTrue(slower.isEmpty(), "Slower than the baseline by more than ${tolerance}x:\n" + slower.joinToString("\n"))
    }

    private fun time(note: String, kb: Int, label: String, source: String, kind: () -> FieldKind): Row {
        val times = withField(source, kind()) {
            check(select(anchor(mounted.text))) { "could not place the caret" }
            measure { type("a") }
        }
        return row(note, kb, label, times)
    }

    /**
     * The note in sections of the usual size, one text field each. After every key the
     * note is asked to keep its sections valid, as an app would ask it.
     */
    @OptIn(ExperimentalTestApi::class)
    private fun sectioned(note: String, kb: Int, source: String): Row {
        var times = emptyList<Double>()
        runDesktopComposeUiTest(width = FieldSession.WIDTH, height = FieldSession.HEIGHT) {
            val document = HyphenDocument(source)
            // The section that holds the sentence nearest the middle, found in the file
            // itself so that no other section has to be read for it.
            var before = 0
            var target = 0
            val middle = anchor(source) - BenchNotes.ANCHOR.length
            while (target < document.sectionCount - 1 && before + document.sectionMarkdown(target).length <= middle) {
                before += document.sectionMarkdown(target).length
                target++
            }
            setContent {
                // Read here so that a join or a cut shows the new row of sections.
                document.structureVersion
                LazyColumn(Modifier.fillMaxSize(), rememberLazyListState(initialFirstVisibleItemIndex = target)) {
                    items(document.sectionCount) { index ->
                        HyphenBasicTextEditor(
                            state = document.section(index),
                            modifier = Modifier.fillMaxWidth().testTag("section-$index"),
                        )
                    }
                }
            }
            val field = onNodeWithTag("section-$target")
            field.requestFocus()
            waitForIdle()
            val at = anchor(document.section(target).text)
            field.performTextInputSelection(TextRange(at))
            waitForIdle()
            check(document.section(target).selection == TextRange(at)) { "could not place the caret" }
            times = measure {
                field.performTextInput("a")
                waitForIdle()
                document.settle(target)
            }
            check(document.section(target).text.startsWith("a".repeat(WARM_UP + MEASURED), at)) { "the keys did not arrive" }
            val read = (0 until document.sectionCount).count { document.isLoaded(it) }
            sectionNotes.append("$note, $kb KB: ${document.sectionCount} sections, $read read, typed in section $target\n")
        }
        return row(note, kb, "sections of ${HyphenDocument.DEFAULT_SECTION_SIZE / 1024} KB", times)
    }

    /** How many sections each sectioned run had and how many it read: for the report. */
    private val sectionNotes = StringBuilder()

    private fun driverOnly(note: String, kb: Int, source: String): Row {
        val driver = EditorDriver(source)
        var at = anchor(driver.state.textFieldState.text)
        val times = measure {
            driver.apply(Edit.Insert(at, "a"))
            at++
        }
        return row(note, kb, "editor code only", times)
    }

    private fun measure(key: () -> Unit): List<Double> {
        repeat(WARM_UP) { key() }
        return (0 until MEASURED).map {
            val start = System.nanoTime()
            key()
            (System.nanoTime() - start) / 1e6
        }
    }

    private fun row(note: String, kb: Int, field: String, times: List<Double>): Row {
        val sorted = times.sorted()
        return Row(note, kb, field, sorted[sorted.size / 2], sorted.first(), sorted.last())
    }

    /** The end of the marked sentence nearest the middle of [text]. */
    private fun anchor(text: CharSequence): Int {
        val middle = text.length / 2
        val after = text.indexOf(BenchNotes.ANCHOR, middle)
        val found = if (after >= 0) after else text.lastIndexOf(BenchNotes.ANCHOR)
        check(found >= 0) { "the note has no sentence to type into" }
        return found + BenchNotes.ANCHOR.length
    }

    private fun fmt(ms: Double): String = String.format(java.util.Locale.ROOT, "%.1f", ms)

    private companion object {
        const val WARM_UP = 6
        const val MEASURED = 15
    }
}
