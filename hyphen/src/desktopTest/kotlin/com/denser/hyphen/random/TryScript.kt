package com.denser.hyphen.random

import com.denser.hyphen.corpus.CorpusRunner
import com.denser.hyphen.testing.EditScript
import com.denser.hyphen.testing.EditorDriver
import com.denser.hyphen.testing.EditorRules
import com.denser.hyphen.testing.SaveMode
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import kotlin.test.Test

/**
 * A developer tool, not a check: runs edit scripts and prints what happens at each step.
 *
 * ```
 * ./gradlew :hyphen:desktopTest --tests '*TryScript*' -Phyphen.try=/path/to/cases.txt
 * ```
 * Each line of the file is a quoted source, a tab, then edits separated by `;`:
 * `"*it*\n"<TAB>insert 2 " "; enter 3`. The result is `build/reports/hyphen/try-script.txt`.
 */
class TryScript {
    @Test
    fun run() {
        val path = System.getProperty("hyphen.try")
        assumeTrue(path != null, "no -Phyphen.try file given")
        val out = StringBuilder()
        for (line in File(path!!).readLines().filter { it.isNotBlank() && !it.startsWith("#") }) {
            val source = EditScript.unquote(line.substringBefore('\t').trim())
            val script = line.substringAfter('\t', "").split(';').map { it.trim() }.filter { it.isNotEmpty() }.map { EditScript.decode(it) }
            out.append("== ${EditScript.quote(source)}\n")
            val result = CorpusRunner.guarded {
                val driver = EditorDriver(source)
                val log = StringBuilder()
                fun show(label: String) {
                    log.append("$label\n  text  ${EditScript.quote(driver.state.text)}\n  save  ${EditScript.quote(driver.state.toMarkdown())}\n")
                    log.append("  spans ${driver.state.spans.joinToString { "${it.style}@${it.start}..${it.end}" }}\n")
                }
                show("open")
                for (edit in script) {
                    driver.apply(edit)
                    show(EditScript.encode(edit))
                }
                log.toString()
            }
            out.append(result.getOrElse { "threw $it\n" })
            val violation = CorpusRunner.guarded { EditorRules.checkScript(source, script, SaveMode.Normal) }.getOrNull()
            out.append(if (violation == null) "no rule broken\n" else "rule ${violation.rule.number} (${violation.kind}) at step ${violation.step}\n${violation.detail}\n")
        }
        CorpusRunner.report("try-script.txt", out.toString())
    }
}
