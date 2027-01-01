package com.denser.hyphen.testing

import com.denser.hyphen.model.MarkupStyle

/** The styles an edit script can toggle. The names are the script's spelling. */
enum class StyleName(val style: MarkupStyle) {
    Bold(MarkupStyle.Bold),
    Italic(MarkupStyle.Italic),
    Underline(MarkupStyle.Underline),
    Strikethrough(MarkupStyle.Strikethrough),
    Highlight(MarkupStyle.Highlight),
    InlineCode(MarkupStyle.InlineCode),
    H1(MarkupStyle.H1),
    H2(MarkupStyle.H2),
    H3(MarkupStyle.H3),
    H4(MarkupStyle.H4),
    H5(MarkupStyle.H5),
    H6(MarkupStyle.H6),
    BulletList(MarkupStyle.BulletList),
    OrderedList(MarkupStyle.OrderedList),
    Blockquote(MarkupStyle.Blockquote),
    Checkbox(MarkupStyle.CheckboxUnchecked),
}

/**
 * One user action. Positions are offsets into the text on screen at the moment the edit
 * runs. A position outside the text wraps round, so any integer is a valid position and
 * a saved script keeps working when an earlier edit changes the text length.
 */
sealed interface Edit {
    /** Typing or pasting [text] at the caret. */
    data class Insert(val at: Int, val text: String) : Edit

    /** Deleting a selection. */
    data class Delete(val start: Int, val end: Int) : Edit

    /** Typing or pasting over a selection. */
    data class Replace(val start: Int, val end: Int, val text: String) : Edit

    /**
     * A keyboard swapping a range while the caret stays collapsed at its end: composing
     * text, autocorrect, a multi-character commit.
     */
    data class ImeReplace(val start: Int, val end: Int, val text: String) : Edit

    data class Backspace(val at: Int) : Edit

    /** The hardware Enter key. A keyboard's Enter is `Insert(at, "\n")`. */
    data class Enter(val at: Int) : Edit

    data class Tab(val at: Int, val shift: Boolean = false) : Edit

    data class ToggleStyle(val start: Int, val end: Int, val style: StyleName) : Edit

    data class ToggleCheckbox(val at: Int) : Edit

    data class ClearStyles(val start: Int, val end: Int) : Edit

    data class ToggleCodeBlock(val start: Int, val end: Int) : Edit

    /** Moves the caret or selection and changes nothing else: a tap or an arrow key. */
    data class Select(val start: Int, val end: Int) : Edit

    data object Undo : Edit

    data object Redo : Edit
}

/** Text form of edit scripts: one edit per line, strings quoted and ASCII-only. */
object EditScript {

    fun encode(edit: Edit): String = when (edit) {
        is Edit.Insert -> "insert ${edit.at} ${quote(edit.text)}"
        is Edit.Delete -> "delete ${edit.start} ${edit.end}"
        is Edit.Replace -> "replace ${edit.start} ${edit.end} ${quote(edit.text)}"
        is Edit.ImeReplace -> "ime ${edit.start} ${edit.end} ${quote(edit.text)}"
        is Edit.Backspace -> "backspace ${edit.at}"
        is Edit.Enter -> "enter ${edit.at}"
        is Edit.Tab -> if (edit.shift) "shifttab ${edit.at}" else "tab ${edit.at}"
        is Edit.ToggleStyle -> "style ${edit.start} ${edit.end} ${edit.style.name}"
        is Edit.ToggleCheckbox -> "checkbox ${edit.at}"
        is Edit.ClearStyles -> "clear ${edit.start} ${edit.end}"
        is Edit.ToggleCodeBlock -> "codeblock ${edit.start} ${edit.end}"
        is Edit.Select -> "select ${edit.start} ${edit.end}"
        Edit.Undo -> "undo"
        Edit.Redo -> "redo"
    }

    fun encode(script: List<Edit>): String = script.joinToString("\n") { encode(it) }

    fun decode(line: String): Edit {
        val trimmed = line.trim()
        val verb = trimmed.substringBefore(' ')
        val rest = trimmed.substringAfter(' ', "")
        fun ints(count: Int): List<Int> {
            val parts = rest.split(' ', limit = count + 1)
            require(parts.size >= count) { "Edit needs $count numbers: $line" }
            return parts.take(count).map { it.toInt() }
        }
        fun textAfter(count: Int): String {
            val parts = rest.split(' ', limit = count + 1)
            require(parts.size == count + 1) { "Edit needs a quoted string: $line" }
            return unquote(parts[count])
        }
        return when (verb) {
            "insert" -> Edit.Insert(ints(1)[0], textAfter(1))
            "delete" -> ints(2).let { Edit.Delete(it[0], it[1]) }
            "replace" -> ints(2).let { Edit.Replace(it[0], it[1], textAfter(2)) }
            "ime" -> ints(2).let { Edit.ImeReplace(it[0], it[1], textAfter(2)) }
            "backspace" -> Edit.Backspace(ints(1)[0])
            "enter" -> Edit.Enter(ints(1)[0])
            "tab" -> Edit.Tab(ints(1)[0], shift = false)
            "shifttab" -> Edit.Tab(ints(1)[0], shift = true)
            "style" -> ints(2).let {
                Edit.ToggleStyle(it[0], it[1], StyleName.valueOf(rest.split(' ')[2]))
            }
            "checkbox" -> Edit.ToggleCheckbox(ints(1)[0])
            "clear" -> ints(2).let { Edit.ClearStyles(it[0], it[1]) }
            "codeblock" -> ints(2).let { Edit.ToggleCodeBlock(it[0], it[1]) }
            "select" -> ints(2).let { Edit.Select(it[0], it[1]) }
            "undo" -> Edit.Undo
            "redo" -> Edit.Redo
            else -> throw IllegalArgumentException("Unknown edit: $line")
        }
    }

    fun decodeScript(text: String): List<Edit> =
        text.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }.map { decode(it) }.toList()

    /** Quotes [value] using only printable ASCII, so a script survives any file encoding. */
    fun quote(value: String): String {
        val out = StringBuilder(value.length + 2)
        out.append('"')
        for (ch in value) {
            when {
                ch == '\\' -> out.append("\\\\")
                ch == '"' -> out.append("\\\"")
                ch == '\n' -> out.append("\\n")
                ch == '\r' -> out.append("\\r")
                ch == '\t' -> out.append("\\t")
                ch.code in 0x20..0x7E -> out.append(ch)
                else -> out.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
            }
        }
        out.append('"')
        return out.toString()
    }

    fun unquote(quoted: String): String {
        require(quoted.length >= 2 && quoted.first() == '"' && quoted.last() == '"') {
            "Not a quoted string: $quoted"
        }
        val out = StringBuilder(quoted.length)
        var i = 1
        val end = quoted.length - 1
        while (i < end) {
            val ch = quoted[i]
            if (ch != '\\') {
                out.append(ch)
                i++
                continue
            }
            require(i + 1 < end) { "Dangling escape: $quoted" }
            when (val next = quoted[i + 1]) {
                'n' -> out.append('\n')
                'r' -> out.append('\r')
                't' -> out.append('\t')
                'u' -> {
                    require(i + 6 <= end) { "Short \\u escape: $quoted" }
                    out.append(quoted.substring(i + 2, i + 6).toInt(16).toChar())
                    i += 4
                }
                else -> out.append(next)
            }
            i += 2
        }
        return out.toString()
    }
}
