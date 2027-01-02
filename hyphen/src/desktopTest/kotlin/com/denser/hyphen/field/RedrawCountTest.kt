package com.denser.hyphen.field

import com.denser.hyphen.corpus.CorpusCase
import com.denser.hyphen.corpus.CorpusRunner
import com.denser.hyphen.corpus.Finding
import com.denser.hyphen.corpus.Ratchet
import com.denser.hyphen.testing.SaveMode
import kotlin.test.Test

/**
 * Counts how often the screen changes. On e-ink every change is a visible refresh, so an
 * idle editor must not change at all and one keystroke should change the screen once.
 *
 * A change is a frame whose pixels differ from the frame before it. Time is stepped by
 * hand, one 16 ms frame at a time, so the counts are exact and repeatable.
 */
class RedrawCountTest {

    private class Scenario(val id: String, val kind: FieldKind, val typed: String?, val budget: Int)

    private val note = "# Title\n\nSome *styled* text with `code` and a [link](https://example.com).\n\n- one\n- two\n"

    private val scenarios = listOf(
        Scenario("idle-caret-hidden", FieldKind.HyphenNoCaret, typed = null, budget = 0),
        Scenario("idle-caret-shown", FieldKind.Hyphen, typed = null, budget = 0),
        Scenario("key-caret-hidden", FieldKind.HyphenNoCaret, typed = "x", budget = 1),
        Scenario("key-caret-shown", FieldKind.Hyphen, typed = "x", budget = 1),
        // As an e-ink screen sets the editor up: the cursor is shown and does not blink.
        Scenario("idle-caret-steady", FieldKind.HyphenSteadyCaret, typed = null, budget = 0),
        Scenario("key-caret-steady", FieldKind.HyphenSteadyCaret, typed = "x", budget = 1),
    )

    @Test
    fun screenChangesStayWithinBudget() {
        val findings = mutableListOf<Finding>()
        val report = StringBuilder("Screen changes in ${SECONDS}s of ${FieldSession.WIDTH} x ${FieldSession.HEIGHT} frames.\n")
        for (scenario in scenarios) {
            val (changes, area) = withField(note, scenario.kind) {
                select(12)
                manualFrames()
                // Let the field settle after the caret moved.
                repeat(FRAMES_PER_SECOND) { nextFrame() }
                var last = pixels()
                scenario.typed?.let { type(it) }
                var changes = 0
                var area = 0
                repeat(FRAMES_PER_SECOND * SECONDS) {
                    nextFrame()
                    val now = pixels()
                    if (!now.contentEquals(last)) {
                        changes++
                        area = maxOf(area, changedArea(last, now))
                    }
                    last = now
                }
                changes to area
            }
            report.append("${scenario.id}: $changes changes (budget ${scenario.budget}), largest changed area $area px\n")
            if (changes > scenario.budget) {
                findings += Finding(scenario.id, "Redraw", SaveMode.Normal, "$changes-changes", CorpusCase.sha256(note.toByteArray()).take(12))
            }
        }
        CorpusRunner.report("redraw.txt", report.toString())
        Ratchet("redraw").verify(findings, scenarios.map { it.id }.toSet())
    }

    /**
     * A tap on a checkbox. The default checkbox shows the press by a circle that fades in
     * and out and draws its tick stroke by stroke, so the screen changes many times. The
     * plain checkbox without the press indicator changes it once.
     */
    @Test
    fun aTapOnAPlainCheckboxChangesTheScreenOnce() {
        val tasks = "- [ ] task\n\nSome text.\n"
        fun changesAfterTap(kind: FieldKind): Pair<Int, Boolean> = withField(tasks, kind) {
            select(state.text.length)
            manualFrames()
            repeat(FRAMES_PER_SECOND) { nextFrame() }
            var last = pixels()
            // The box stands at the start of the first line.
            clickAt(BOX_X, BOX_Y)
            var changes = 0
            repeat(FRAMES_PER_SECOND * 2) {
                nextFrame()
                val now = pixels()
                if (!now.contentEquals(last)) changes++
                last = now
            }
            changes to state.toMarkdown().startsWith("- [x] task")
        }
        val (plain, plainChecked) = changesAfterTap(FieldKind.HyphenEink)
        val (default, defaultChecked) = changesAfterTap(FieldKind.HyphenNoCaret)
        CorpusRunner.report("redraw-checkbox.txt", "A tap on a checkbox: plain $plain changes, default $default changes.\n")
        kotlin.test.assertTrue(plainChecked, "the tap checks the plain box")
        kotlin.test.assertTrue(defaultChecked, "the tap checks the default box")
        kotlin.test.assertEquals(1, plain, "screen changes after a tap on the plain checkbox")
        kotlin.test.assertTrue(default > 1, "the default checkbox is animated: $default changes")
    }

    /** Area of the smallest rectangle holding every changed pixel. */
    private fun changedArea(a: IntArray, b: IntArray): Int {
        var minX = Int.MAX_VALUE
        var maxX = -1
        var minY = Int.MAX_VALUE
        var maxY = -1
        for (i in a.indices) {
            if (a[i] != b[i]) {
                val x = i % FieldSession.WIDTH
                val y = i / FieldSession.WIDTH
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
        }
        return if (maxX < 0) 0 else (maxX - minX + 1) * (maxY - minY + 1)
    }

    private companion object {
        const val FRAMES_PER_SECOND = 60
        const val SECONDS = 3

        // Inside the checkbox of a task in the first line, at the usual text size.
        const val BOX_X = 18f
        const val BOX_Y = 12f
    }
}
