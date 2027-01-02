package com.denser.hyphen.sample.files

/**
 * Notes of a given size for timing. The same arguments always give the same note.
 *
 * The desktop keystroke benchmark of the library and the benchmark on a device both take
 * their notes from here, so that their times are for the same text.
 */
object BenchNotes {

    enum class Kind { Styled, ListHeavy, TableHeavy }

    /** The sentence the benchmark types into: every note has one in each paragraph. */
    const val ANCHOR = "typing happens here"

    private val words = listOf(
        "paper", "screen", "ink", "margin", "note", "draft", "page", "line", "word", "reader",
        "slow", "quiet", "plain", "steady", "small", "long", "short", "clear", "early", "late",
    )

    /** The kind called [name], whatever its letters' case; null when there is none. */
    fun kindOf(name: String): Kind? = Kind.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }

    /**
     * Where typing happens in [text]: the end of the first [ANCHOR] sentence at or after the
     * middle, which is far from both ends of the note.
     */
    fun typingPlace(text: String): Int {
        val middle = text.length / 2
        val after = text.indexOf(ANCHOR, middle)
        val found = if (after >= 0) after else text.lastIndexOf(ANCHOR)
        return if (found < 0) middle else found + ANCHOR.length
    }

    fun make(kind: Kind, bytes: Int): String {
        val out = StringBuilder(bytes + 512)
        var n = 0
        while (out.length < bytes) {
            when (kind) {
                Kind.Styled -> styledBlock(out, n)
                Kind.ListHeavy -> listBlock(out, n)
                Kind.TableHeavy -> tableBlock(out, n)
            }
            n++
        }
        return out.toString()
    }

    private fun word(i: Int): String = words[Math.floorMod(i * 7 + i / 3, words.size)]

    private fun sentence(seed: Int, count: Int): String = (0 until count).joinToString(" ") { word(seed + it) }

    private fun paragraph(out: StringBuilder, n: Int) {
        out.append(sentence(n, 9)).append(", ").append(ANCHOR).append(" and ").append(sentence(n + 4, 8)).append(".\n\n")
    }

    private fun styledBlock(out: StringBuilder, n: Int) {
        if (n % 6 == 0) out.append("## ").append(sentence(n, 4)).append("\n\n")
        out.append(sentence(n, 5)).append(" **").append(sentence(n + 1, 2)).append("** ")
            .append(sentence(n + 2, 4)).append(" *").append(word(n + 3)).append("* and `").append(word(n + 5))
            .append("` with [").append(sentence(n + 6, 2)).append("](https://example.com/").append(word(n)).append(") ")
            .append(sentence(n + 7, 6)).append(" ~~").append(word(n + 8)).append("~~ ").append(sentence(n + 9, 5)).append(".\n\n")
        paragraph(out, n)
    }

    private fun listBlock(out: StringBuilder, n: Int) {
        when (n % 4) {
            0 -> repeat(6) { out.append("- ").append(sentence(n + it, 6)).append('\n') }
            1 -> repeat(6) { out.append(it + 1).append(". ").append(sentence(n + it, 6)).append('\n') }
            2 -> repeat(6) { out.append(if (it % 2 == 0) "- [ ] " else "- [x] ").append(sentence(n + it, 5)).append('\n') }
            else -> repeat(4) { out.append("> ").append(sentence(n + it, 7)).append('\n') }
        }
        out.append('\n')
        if (n % 3 == 0) paragraph(out, n)
    }

    private fun tableBlock(out: StringBuilder, n: Int) {
        out.append("| ").append(word(n)).append(" | ").append(word(n + 1)).append(" | ").append(word(n + 2)).append(" | ").append(word(n + 3)).append(" |\n")
        out.append("| --- | :---: | ---: | --- |\n")
        repeat(5) { row ->
            out.append("| ").append(sentence(n + row, 2)).append(" | ").append(word(n + row + 2)).append(" | ")
                .append(n * 7 + row).append(" | **").append(word(n + row + 5)).append("** |\n")
        }
        out.append('\n')
        paragraph(out, n)
    }
}
