package com.denser.hyphen.random

import com.denser.hyphen.testing.Edit
import com.denser.hyphen.testing.EditorCase
import com.denser.hyphen.testing.StyleName

/**
 * A source of choices. Property tests back it with a seeded random generator; the fuzzer
 * backs it with its input bytes, so every byte string is a valid note and script and the
 * fuzzer's coverage feedback steers the structure directly.
 */
fun interface Chooser {
    /** A number in `0 until bound`. */
    fun int(bound: Int): Int
}

fun <T> Chooser.pick(items: List<T>): T = items[int(items.size)]
fun Chooser.chance(oneIn: Int): Boolean = int(oneIn) == 0

/** Reads choices from bytes; once they run out every choice is the first one. */
class ByteChooser(private val bytes: ByteArray) : Chooser {
    private var next = 0
    override fun int(bound: Int): Int {
        if (bound <= 1) return 0
        var value = 0
        val width = if (bound <= 256) 1 else 2
        repeat(width) { value = (value shl 8) or (if (next < bytes.size) bytes[next++].toInt() and 0xFF else 0) }
        return value % bound
    }
}

/** Small Markdown notes built from pieces that each exercise one thing the editor handles. */
object NoteGen {

    private val words = listOf(
        "alpha", "beta", "gamma", "x", "1", "2 * 3", "a_b", "snake_case_name", "caf\u00e9", "\uD83D\uDE00",
        "e\u0301", "\u05E9\u05DC\u05D5\u05DD", "https://example.com/a_b", "www.example.com", "user@example.com",
        "a  b", "$5", "#tag", "<br>", "&amp;", "\\*", "[x]", "C:\\dir", "a\u00A0b", "under_score_", "*", "1.", "~",
    )

    private val urls = listOf("https://example.com", "http://a.co/b?c=d", "/relative/path", "#anchor", "<a b>", "mailto:a@b.co")

    fun word(c: Chooser): String = c.pick(words)

    fun phrase(c: Chooser): String = (0..c.int(3)).joinToString(" ") { word(c) }

    fun inline(c: Chooser): String {
        val w = phrase(c)
        return when (c.int(26)) {
            0 -> "**$w**"
            1 -> "__${w}__"
            2 -> "*$w*"
            3 -> "_${w}_"
            4 -> "~~$w~~"
            5 -> "~$w~"
            6 -> "==$w=="
            7 -> "`$w`"
            8 -> "`` a`b $w ``"
            9 -> "<u>$w</u>"
            10 -> "[$w](${c.pick(urls)})"
            11 -> "[$w](${c.pick(urls)} \"title\")"
            12 -> "<https://example.com/$w>".replace(" ", "")
            13 -> "![$w](image.png)"
            14 -> "[$w][ref]"
            15 -> "[^1]"
            16 -> "\$x^2\$"
            17 -> "***$w***"
            18 -> "**$w _${word(c)}_ ${word(c)}**"
            19 -> "[[Page|$w]]"
            20 -> "![[file.png]]"
            21 -> "%%$w%%"
            22 -> "$w  \n${word(c)}"
            23 -> "$w\\\n${word(c)}"
            24 -> "https://example.com/${word(c)}".replace(" ", "")
            else -> w
        }
    }

    fun line(c: Chooser): String = (0..c.int(3)).joinToString(" ") { inline(c) }

    fun block(c: Chooser): String = when (c.int(30)) {
        0, 1, 2, 3 -> line(c)
        4 -> "${"#".repeat(1 + c.int(6))} ${line(c)}"
        5 -> "## ${line(c)} ##"
        6 -> "${phrase(c)}\n${c.pick(listOf("===", "---"))}"
        7 -> (0..c.int(3)).joinToString("\n") { "${c.pick(listOf("-", "*", "+"))} ${line(c)}" }
        8 -> "- ${line(c)}\n  - ${line(c)}\n    - ${line(c)}\n- ${line(c)}"
        9 -> "- ${line(c)}\n\n- ${line(c)}"
        10 -> (0..c.int(3)).joinToString("\n") { "${it + 1}. ${line(c)}" }
        11 -> "${3 + c.int(5)}. ${line(c)}\n${9}. ${line(c)}"
        12 -> "1) ${line(c)}\n2) ${line(c)}"
        13 -> "- [ ] ${line(c)}\n- [x] ${line(c)}"
        14 -> "* [ ] ${line(c)}\n+ [X] ${line(c)}\n1. [ ] ${line(c)}"
        15 -> "> ${line(c)}\n> ${line(c)}"
        16 -> "> ${line(c)}\n>\n> - ${line(c)}\n> > ${line(c)}"
        17 -> "```${c.pick(listOf("", "kotlin", "mermaid", "c++ extra"))}\n${phrase(c)}\n\n# not a heading\n1. not a list\n```"
        18 -> "~~~\n${phrase(c)}\n~~~"
        19 -> "    ${phrase(c)}\n    ${phrase(c)}"
        20 -> "| a | b |\n| :-- | --: |\n| ${inline(c).replace("\n", " ")} | x \\| y |"
        21 -> "a | b\n--- | ---\n1 | 2\n3"
        22 -> c.pick(listOf("---", "***", "___", "- - -"))
        23 -> "<div class=\"x\">\n${phrase(c)}\n</div>"
        24 -> "<!-- ${phrase(c)} -->"
        25 -> "[ref]: https://example.com \"Title\""
        26 -> "[^1]: ${line(c)}"
        27 -> "> [!${c.pick(listOf("NOTE", "TIP", "IMPORTANT", "WARNING", "CAUTION"))}]\n> ${line(c)}"
        28 -> "\$\$\n${phrase(c)}\n\$\$"
        else -> "${phrase(c)}\n${phrase(c)}"
    }

    fun note(c: Chooser): String {
        val blocks = (0..c.int(4)).map { block(c) }.toMutableList()
        if (c.chance(12)) blocks.add(0, "---\ntitle: ${word(c)}\ntags: [a, b]\n---")
        val joined = StringBuilder()
        blocks.forEachIndexed { index, block ->
            if (index > 0) joined.append(if (c.chance(6)) "\n" else if (c.chance(8)) "\n\n\n" else "\n\n")
            joined.append(block)
        }
        if (!c.chance(4)) joined.append('\n')
        var text = joined.toString()
        if (c.chance(20)) text = text.replace("\n", "\r\n")
        if (c.chance(40)) text = "\uFEFF$text"
        return text
    }

    /** A note of four to fifteen blocks: long enough to be held in several sections. */
    fun longNote(c: Chooser): String {
        val blocks = (0..3 + c.int(12)).map { block(c) }
        val joined = StringBuilder()
        blocks.forEachIndexed { index, block ->
            if (index > 0) joined.append(if (c.chance(10)) "\n" else if (c.chance(8)) "\n\n\n" else "\n\n")
            joined.append(block)
        }
        if (!c.chance(4)) joined.append('\n')
        var text = joined.toString()
        if (c.chance(20)) text = text.replace("\n", "\r\n")
        if (c.chance(40)) text = "\uFEFF$text"
        return text
    }
}

/** Short edit scripts biased toward the characters that turn text into Markdown. */
object ScriptGen {

    val inserts = listOf(
        "a", "b", " ", "\n", "\n\n", "*", "**", "_", "`", "```", "~", "~~", "=", "==", "#", "# ", "-", "- ",
        "-[ ]", "- [ ] ", "[ ]", "[", "]", "(", ")", "](", "<", ">", "> ", "|", "1. ", "1) ", "+ ", "\\", "\t",
        "\u00A0", "x y", "http://a.co", "www.a.co", "\uD83D\uDE00", "\u0301", "$", "$$", "[[", "]]", "%%",
        "<u>", "</u>", "---", "!", ":", "\r\n", "word ", ".", "**b**", "*i*", "`c`", "[t](u)",
    )

    /** Positions are drawn from a wide range; the driver wraps them into the text. */
    private fun position(c: Chooser): Int = c.int(4096)

    fun edit(c: Chooser): Edit = when (c.int(26)) {
        0, 1, 2, 3, 4, 5, 6 -> Edit.Insert(position(c), c.pick(inserts))
        7, 8, 9 -> Edit.Backspace(position(c))
        10 -> Edit.Delete(position(c), position(c))
        11 -> position(c).let { Edit.Delete(it, it + 1 + c.int(3)) }
        12 -> Edit.Replace(position(c), position(c), c.pick(inserts))
        13 -> position(c).let { Edit.ImeReplace(it, it + 1 + c.int(5), NoteGen.word(c)) }
        14, 15 -> Edit.Enter(position(c))
        16 -> Edit.Tab(position(c), shift = c.chance(3))
        17, 18 -> position(c).let { Edit.ToggleStyle(it, it + c.int(8), c.pick(StyleName.entries)) }
        19 -> Edit.ToggleStyle(position(c), position(c), c.pick(StyleName.entries))
        20 -> Edit.ToggleCheckbox(position(c))
        21 -> if (c.chance(2)) Edit.ClearStyles(position(c), position(c)) else Edit.ToggleCodeBlock(position(c), position(c))
        22 -> Edit.Undo
        23 -> Edit.Redo
        24 -> position(c).let { Edit.Select(it, it) }
        else -> position(c).let { Edit.Select(it, it + c.int(12)) }
    }

    fun script(c: Chooser, maxEdits: Int = 6): List<Edit> = (0 until 1 + c.int(maxEdits)).map { edit(c) }

    fun case(c: Chooser, maxEdits: Int = 6): EditorCase = EditorCase(NoteGen.note(c), script(c, maxEdits))

    /** A longer note and its edits, for the tests that hold a note in sections. */
    fun longCase(c: Chooser, maxEdits: Int = 8): EditorCase = EditorCase(NoteGen.longNote(c), script(c, maxEdits))

    /** Section sizes that make many sections of a short note, down to one for each block. */
    val sectionSizes = listOf(1, 1, 24, 60, 150)
}
