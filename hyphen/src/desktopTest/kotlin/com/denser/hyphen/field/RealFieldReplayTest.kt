package com.denser.hyphen.field

import com.denser.hyphen.corpus.CorpusRunner
import com.denser.hyphen.random.Chooser
import com.denser.hyphen.random.ScriptGen
import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.testing.EditScript
import com.denser.hyphen.testing.EditorCase
import com.denser.hyphen.testing.EditorDriver
import com.denser.hyphen.testing.EditorView
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Plays the same edit script through the headless driver and through the real text
 * field, and compares the two after every step.
 *
 * Random tests and fuzzers use the driver because it is thousands of times faster. This
 * test is what lets a failure found there be called something a user can reach.
 */
class RealFieldReplayTest {

    /** How the real field compared with the driver over one script. */
    class Replay(val kind: String, val step: Int, val detail: String) {
        val same: Boolean get() = kind == "same"
        override fun toString(): String = if (same) "same" else "$kind at step $step: $detail"
    }

    /** Every kind of edit, on a healthy note: the driver must match the field exactly. */
    @Test
    fun driverMatchesTheRealFieldOnEveryKindOfEdit() {
        val note = "# Title\n\nSome *styled* text with `code`.\n\n- one\n- two\n\n1. first\n2. second\n\n> quoted\n\nlast line\n"
        val scripts = listOf(
            "insert 12 \"x\"",
            "insert 0 \"a\"",
            "insert 7 \"**b**\"",
            "delete 2 5",
            "replace 8 12 \"new words\"",
            "ime 8 12 \"other\"",
            "backspace 10",
            "backspace 1",
            "enter 10",
            "enter 39\ninsert 40 \"three\"",
            "enter 39\nenter 40",
            "tab 38",
            "tab 38\nshifttab 40",
            "style 7 11 Bold",
            "style 7 11 Bold\nstyle 7 11 Bold",
            "style 7 11 Italic\nundo\nredo",
            "style 33 33 Checkbox\ncheckbox 37",
            "style 7 7 H2",
            "style 7 7 BulletList\nstyle 7 7 BulletList",
            "style 7 7 Blockquote",
            "clear 7 20",
            "codeblock 7 20",
            "insert 12 \"x\"\nenter 13\nundo\nundo\nredo",
            "delete 0 20\nundo",
            "select 12 12\nselect 3 9\ninsert 20 \"y\"",
        )
        val failures = scripts.mapNotNull { text ->
            val case = EditorCase(note, EditScript.decodeScript(text)).resolved()
            val replay = replay(case)
            if (replay.same) null else "${text.replace("\n", "; ")} -> $replay"
        }
        assertTrue(failures.isEmpty(), "The real field and the headless driver disagree:\n" + failures.joinToString("\n"))
    }

    /**
     * Each saved failure says whether a user can reach it (`userReachable`). This checks
     * that answer against the real field. `-Pratchet.update=true` rewrites the answers.
     */
    @Test
    fun savedFailuresSayWhetherAUserCanReachThem() {
        val dir = File(System.getProperty("hyphen.regressions.dir") ?: error("hyphen.regressions.dir is not set"))
        val update = System.getProperty("hyphen.ratchet.update") == "true"
        val report = StringBuilder()
        val wrong = mutableListOf<String>()
        for (file in dir.listFiles { f -> f.extension == "json" }.orEmpty().sortedBy { it.name }) {
            val obj = Json.parseToJsonElement(file.readText()).jsonObject
            val source = obj.getValue("source").jsonPrimitive.content
            val script = obj.getValue("script").jsonArray.map { EditScript.decode(it.jsonPrimitive.content) }
            val recorded = obj.getValue("userReachable").jsonPrimitive.content
            val replay = replay(EditorCase(source, script).resolved())
            val found = if (replay.same) "yes" else "no: ${replay.kind}"
            report.append("${file.nameWithoutExtension}: $found${if (replay.same) "" else " (step ${replay.step}: ${replay.detail})"}\n")
            if (found != recorded) {
                if (update) {
                    file.writeText(file.readText().replace("\"userReachable\": ${EditScript.quote(recorded)}", "\"userReachable\": ${EditScript.quote(found)}"))
                } else {
                    wrong += "${file.name}: records \"$recorded\", the real field says \"$found\""
                }
            }
        }
        CorpusRunner.report("field-replay.txt", report.toString())
        assertTrue(wrong.isEmpty(), wrong.joinToString("\n") + "\nRun with -Pratchet.update=true to record the new answers.")
    }

    /** Not a check: how often the driver and the real field agree on generated cases. */
    @Test
    fun surveyOfGeneratedCases() {
        val count = (System.getProperty("hyphen.fieldSurvey.cases") ?: "60").toInt()
        val random = Random(20260101)
        val kinds = sortedMapOf<String, Int>()
        val examples = StringBuilder()
        repeat(count) {
            val case = ScriptGen.case(Chooser { bound -> random.nextInt(bound) }).resolved()
            val replay = replay(case)
            kinds.merge(replay.kind, 1, Int::plus)
            if (!replay.same && examples.lines().size < 40) {
                examples.append("$replay\n  source ${EditScript.quote(case.source)}\n")
                case.script.forEach { examples.append("  ${EditScript.encode(it)}\n") }
            }
        }
        CorpusRunner.report("field-survey.txt", "$count generated cases, driver against real field:\n" +
            kinds.entries.joinToString("") { "  ${it.key}: ${it.value}\n" } + examples)
        assertEquals(count, kinds.values.sum())
    }

    private fun replay(case: EditorCase): Replay {
        val driver = try {
            EditorDriver(case.source)
        } catch (t: Throwable) {
            // The file cannot be opened at all. The field builds its state the same way.
            val fieldOpens = runCatching { HyphenTextState(case.source) }.isSuccess
            return if (fieldOpens) Replay("driver-threw-only", -1, t.toString()) else Replay("same", -1, "")
        }
        return try {
            withField(case.source, tableGrids = false) {
                for ((index, edit) in case.script.withIndex()) {
                    val driverError = runCatching { driver.apply(edit) }.exceptionOrNull()
                    val placed = try {
                        apply(edit)
                    } catch (t: Throwable) {
                        return@withField if (driverError != null) Replay("same", index, "") else Replay("field-threw-only", index, t.toString())
                    }
                    if (!placed) return@withField Replay("caret-not-placeable", index, EditScript.encode(edit))
                    if (driverError != null) return@withField Replay("driver-threw-only", index, driverError.toString())
                    val a = runCatching { view(driver.state) }
                    val b = runCatching { view(state) }
                    if (a.isFailure || b.isFailure) {
                        return@withField if (a.isFailure && b.isFailure) Replay("same", index, "") else Replay("export-threw-in-one", index, "${a.exceptionOrNull()} / ${b.exceptionOrNull()}")
                    }
                    val x = a.getOrThrow()
                    val y = b.getOrThrow()
                    when {
                        x.text != y.text -> return@withField Replay("differs-text", index, "driver ${EditScript.quote(x.text)} field ${EditScript.quote(y.text)}")
                        x.spans != y.spans -> return@withField Replay("differs-styles", index, "driver ${x.spans} field ${y.spans}")
                        x.export != y.export -> return@withField Replay("differs-export", index, "driver ${EditScript.quote(x.export)} field ${EditScript.quote(y.export)}")
                        driver.state.selection != state.selection -> return@withField Replay("differs-caret", index, "driver ${driver.state.selection} field ${state.selection}")
                    }
                }
                Replay("same", case.script.size, "")
            }
        } catch (t: Throwable) {
            Replay("field-threw-on-open", -1, t.toString())
        }
    }

    private fun view(state: HyphenTextState) = EditorView(state.text, state.spans.toList(), state.toMarkdown())
}
