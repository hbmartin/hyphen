package com.denser.hyphen.random

import com.denser.hyphen.testing.Edit
import com.denser.hyphen.testing.EditorCase

/** Makes a failing case smaller while it keeps failing the same way. */
object Shrink {

    /** Smaller variants of [case], most aggressive first. */
    fun candidates(case: EditorCase): List<EditorCase> {
        val out = mutableListOf<EditorCase>()
        val (source, script) = case

        // Fewer edits.
        if (script.size > 1) {
            out += EditorCase(source, script.take(script.size / 2))
            out += EditorCase(source, script.drop(script.size / 2))
        }
        for (i in script.indices.reversed()) out += EditorCase(source, script.filterIndexed { index, _ -> index != i })

        // Less source: halves, whole lines, then single characters.
        if (source.length > 1) {
            out += EditorCase(source.take(source.length / 2), script)
            out += EditorCase(source.drop(source.length / 2), script)
        }
        val lines = source.split('\n')
        if (lines.size > 1) {
            for (i in lines.indices) out += EditorCase(lines.filterIndexed { index, _ -> index != i }.joinToString("\n"), script)
        }
        if (source.length <= 400) {
            for (i in source.indices) out += EditorCase(source.removeRange(i, i + 1), script)
        }

        // Simpler edits: shorter inserted text, positions nearer the start.
        script.forEachIndexed { i, edit ->
            simpler(edit).forEach { smaller -> out += EditorCase(source, script.toMutableList().also { it[i] = smaller }) }
        }
        return out.filter { it != case }
    }

    private fun simpler(edit: Edit): List<Edit> = when (edit) {
        is Edit.Insert -> shorter(edit.text).map { edit.copy(text = it) }
        is Edit.Replace -> shorter(edit.text).map { edit.copy(text = it) } + Edit.Delete(edit.start, edit.end)
        is Edit.ImeReplace -> shorter(edit.text).map { edit.copy(text = it) }
        else -> emptyList()
    }

    private fun shorter(text: String): List<String> = buildList {
        if (text.length > 1) {
            add(text.take(text.length / 2))
            add(text.drop(1))
            add(text.dropLast(1))
        }
        if (text.isNotEmpty() && text != "a") add("a")
    }

    /** Repeatedly takes the first candidate that [stillFails], within a budget of checks. */
    fun minimize(case: EditorCase, budget: Int = 4000, stillFails: (EditorCase) -> Boolean): EditorCase {
        var current = case.resolved()
        var checks = 0
        var progressed = true
        while (progressed && checks < budget) {
            progressed = false
            for (candidate in candidates(current)) {
                if (checks++ >= budget) break
                if (stillFails(candidate)) {
                    current = candidate.resolved()
                    progressed = true
                    break
                }
            }
        }
        return current
    }
}
