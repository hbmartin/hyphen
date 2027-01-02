package com.denser.hyphen.document

import com.denser.hyphen.corpus.CorpusRunner
import com.denser.hyphen.testing.Edit
import com.denser.hyphen.testing.EditScript
import com.denser.hyphen.testing.EditorDriver
import com.denser.hyphen.testing.SectionModel
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import kotlin.test.Test

/**
 * A developer tool, not a check: shows what a note held in sections does at each step of
 * an edit script, and where it parts from the same note held whole.
 *
 * ```
 * ./gradlew :hyphen:desktopTest --tests '*TrySections*' -Phyphen.trySections=/path/to/cases.txt
 * ```
 * Each line of the file is a section size, a tab, a quoted source, a tab, then edits
 * separated by `;`. Positions count from the start of the whole note. The result is
 * `build/reports/hyphen/try-sections.txt`.
 */
class TrySections {
    @Test
    fun run() {
        val path = System.getProperty("hyphen.trySections")
        assumeTrue(path != null, "no -Phyphen.trySections file given")
        val out = StringBuilder()
        for (line in File(path!!).readLines().filter { it.isNotBlank() && !it.startsWith("#") }) {
            val fields = line.split('\t')
            val size = fields[0].trim().toInt()
            val source = EditScript.unquote(fields[1].trim())
            val script = fields.getOrElse(2) { "" }.split(';').map { it.trim() }.filter { it.isNotEmpty() }.map { EditScript.decode(it) }
            out.append("== size $size ${EditScript.quote(source)}\n")
            out.append(CorpusRunner.guarded { trace(source, script, size) }.getOrElse { "threw ${it.stackTraceToString().lineSequence().take(14).joinToString("\n")}\n" })
            val outcome = CorpusRunner.guarded { SectionModel.run(source, script, size) }
            out.append(
                outcome.fold(
                    {
                        val compared = "${it.comparedSteps} of ${script.count { edit -> edit != Edit.Undo && edit != Edit.Redo }} edits compared"
                        when {
                            it.difference != null -> "${it.difference}\n"
                            // The whole note stopped reopening as shown: nothing after that was compared.
                            it.modelLost -> "not compared to the end: the whole note is no model here ($compared)\n"
                            else -> "no difference ($compared)\n"
                        }
                    },
                    { "the model threw $it\n" },
                ),
            )
        }
        CorpusRunner.report("try-sections.txt", out.toString())
    }

    /** Each prefix of [script] run through the model, with the sections shown after it. */
    private fun trace(source: String, script: List<Edit>, size: Int): String {
        val log = StringBuilder()
        for (count in 0..script.size) {
            val document = HyphenDocument(source, size, undoDebounceMillis = 0)
            val whole = EditorDriver(source)
            var failed: String? = null
            for (edit in script.take(count)) {
                val placed = SectionModel.place(edit, whole, document)
                whole.apply(placed.global)
                try {
                    document.apply(placed.section, joinPrevious = placed.joinPrevious) { state, shift -> EditorDriver(state).apply(SectionModel.moved(placed.local, shift)) }
                } catch (t: Throwable) {
                    failed = t.toString()
                    break
                }
            }
            log.append(if (count == 0) "open\n" else "${EditScript.encode(script[count - 1])}\n")
            if (failed != null) {
                log.append("  threw $failed\n")
                break
            }
            for (index in 0 until document.sectionCount) {
                val state = document.section(index)
                log.append("  [$index] ${EditScript.quote(state.text)}  ${state.spans.joinToString { "${it.style}@${it.start}..${it.end}" }}\n")
                log.append("      saved ${EditScript.quote(document.sectionMarkdown(index))}\n")
            }
            log.append("  whole ${EditScript.quote(whole.state.text)}  ${whole.state.spans.joinToString { "${it.style}@${it.start}..${it.end}" }}\n")
            log.append("      saved ${EditScript.quote(whole.state.toMarkdown())}\n")
        }
        return log.toString()
    }
}
