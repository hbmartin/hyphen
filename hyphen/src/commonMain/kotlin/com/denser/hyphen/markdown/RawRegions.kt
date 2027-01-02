package com.denser.hyphen.markdown

/**
 * Finds the pieces of a note that are not Markdown and are kept as they are written:
 *
 * - front matter: a first line of `---`, lines of settings, and another line of `---`;
 * - a wiki-link `[[Page]]` or `[[Page|shown text]]`, and an embed `![[picture.png]]`;
 * - a comment between two `%%`, on one line or over many.
 *
 * Nothing in them is a marker. A `#` in front matter starts no heading, the underscores of
 * `[[my_page_name]]` are no emphasis, and a comment hides whatever is written in it.
 *
 * They are found before the text is read as Markdown. None of them starts inside code: a
 * code block is known from the parser, which reads the blocks of the text first, and a
 * code span is found here by its backticks.
 */
internal object RawRegions {

    /** True when [text] has a `[[` or a `%%` in it. */
    fun mayHoldOne(text: CharSequence): Boolean {
        var i = 0
        val last = text.length - 1
        while (i < last) {
            val c = text[i]
            if ((c == '%' || c == '[') && text[i + 1] == c) return true
            i++
        }
        return false
    }

    /** True when [text] may have a code block in it: a fence, or a line indented as code. */
    fun mayHoldCodeBlocks(text: CharSequence): Boolean {
        var i = 0
        var atLineStart = true
        while (i < text.length) {
            val c = text[i]
            if (c == '\n') {
                atLineStart = true
                i++
                continue
            }
            if (atLineStart) {
                if (c == '\t') return true
                if (c == ' ' && i + 3 < text.length && text[i + 1] == ' ' && text[i + 2] == ' ' && text[i + 3] == ' ') return true
                atLineStart = false
            }
            if ((c == '`' || c == '~') && i + 2 < text.length && text[i + 1] == c && text[i + 2] == c) return true
            i++
        }
        return false
    }

    /**
     * Adds the raw pieces of [text] from [from] on to [found], as start and end pairs.
     *
     * A comment over several lines can hold what reads as the start of a code block, and
     * then the blocks after it are not what they seemed. So the reading stops after such
     * a comment when [stopAfterLines] is set, and returns where it stopped: the caller
     * reads the blocks again with the comment out of the way and goes on from there.
     * Returns [DONE] when the text was read to its end, and [DONE_OPEN] when it was and a
     * `%%` in it has no other after it: a comment that text added below could close.
     *
     * @param codeBlocks The code blocks of [text], as start and end pairs in rising order.
     * @param isEscape Whether a backslash at a place is an escape, as it is in a file.
     */
    fun scan(
        text: CharSequence,
        from: Int,
        codeBlocks: IntArray,
        isEscape: (Int) -> Boolean,
        found: MutableList<Int>,
        stopAfterLines: Boolean,
    ): Int {
        val length = text.length
        var i = from
        var block = 0
        var open = false
        while (i < length) {
            while (block < codeBlocks.size && codeBlocks[block + 1] <= i) block += 2
            if (block < codeBlocks.size && codeBlocks[block] <= i) {
                i = codeBlocks[block + 1]
                continue
            }
            val c = text[i]
            when {
                c == '\\' && isEscape(i) && i + 1 < length && MarkdownProcessor.isEscapable(text[i + 1]) -> i += 2
                c == '`' -> i = afterCodeSpan(text, i)
                c == '%' && i + 1 < length && text[i + 1] == '%' -> {
                    val close = indexOf(text, "%%", i + 2)
                    if (close == -1) {
                        open = true
                        i += 2
                    } else {
                        found.add(i)
                        found.add(close + 2)
                        var lines = false
                        for (inside in i until close) {
                            if (text[inside] == '\n') {
                                lines = true
                                break
                            }
                        }
                        i = close + 2
                        if (lines && stopAfterLines) return i
                    }
                }
                c == '[' && i + 1 < length && text[i + 1] == '[' -> {
                    val end = wikiLinkEnd(text, i)
                    if (end == -1) {
                        i++
                    } else {
                        // An embed is a wiki-link with `!` before it.
                        val free = found.isEmpty() || found[found.size - 1] < i
                        found.add(if (i > from && text[i - 1] == '!' && free) i - 1 else i)
                        found.add(end)
                        i = end
                    }
                }
                else -> i++
            }
        }
        return if (open) DONE_OPEN else DONE
    }

    const val DONE = -1
    const val DONE_OPEN = -2

    /** True for the text of a comment: `%%`, anything, `%%`. */
    fun isComment(raw: String): Boolean = raw.length >= 4 && raw.startsWith("%%") && raw.endsWith("%%")

    /** True when [place] lies strictly inside one of [regions]: not at its start or its end. */
    fun holdsInside(regions: IntArray, place: Int): Boolean {
        var i = 0
        while (i < regions.size) {
            if (place <= regions[i]) return false
            if (place < regions[i + 1]) return true
            i += 2
        }
        return false
    }

    /**
     * Where front matter ends when [text] starts with it, or -1.
     *
     * Front matter is `---` on the first line, a setting on the second (`name: value`, or
     * `name:` alone), and a closing line of `---` further down; or the two lines of `---`
     * with nothing between them. A note can also start with a rule and have another
     * further down, and the setting is what tells the two apart.
     */
    fun frontMatterEnd(text: CharSequence): Int {
        if (text.length < 7 || text[0] != '-' || text[1] != '-' || text[2] != '-') return -1
        val firstEnd = lineEnd(text, 0)
        if (!isBlank(text, 3, firstEnd) || firstEnd >= text.length) return -1

        var lineStart = firstEnd + 1
        var end = lineEnd(text, lineStart)
        if (isClosingLine(text, lineStart, end)) return end
        if (settingNameEnd(text, lineStart, end) == -1) return -1
        while (end < text.length) {
            lineStart = end + 1
            end = lineEnd(text, lineStart)
            if (isClosingLine(text, lineStart, end)) return end
        }
        return -1
    }

    /** True for a line that closes front matter: `---`, with nothing but spaces after. */
    fun isClosingLine(text: CharSequence, start: Int, end: Int): Boolean {
        if (end - start < 3) return false
        return text[start] == '-' && text[start + 1] == '-' && text[start + 2] == '-' && isBlank(text, start + 3, end)
    }

    /**
     * Where the name of the setting on the line from [start] to [end] ends, which is where
     * its colon is; -1 when the line is no setting.
     *
     * A name is letters and digits, with single spaces, hyphens and underscores between
     * them: `title`, `date created`, `created_at`. No marker can be written in one, so the
     * name in a file is the name the text shows.
     */
    fun settingNameEnd(text: CharSequence, start: Int, end: Int): Int {
        var i = start
        var afterWord = false
        while (i < end) {
            val c = text[i]
            if (c.isLetterOrDigit()) {
                afterWord = true
            } else if (c == ':') {
                if (!afterWord) return -1
                return if (i + 1 == end || text[i + 1] == ' ' || text[i + 1] == '\t') i else -1
            } else if ((c == ' ' || c == '-' || c == '_') && afterWord) {
                afterWord = false
            } else {
                return -1
            }
            i++
        }
        return -1
    }

    /**
     * Where the wiki-link that starts with the `[[` at [start] ends, or -1 when it is none.
     *
     * It ends at the first `]]` on its line, has something between its brackets, and no
     * bracket among that. `[[text]](address)` and `[[text]][name]` are left to Markdown:
     * those are links whose text is in brackets.
     */
    private fun wikiLinkEnd(text: CharSequence, start: Int): Int {
        var i = start + 2
        while (i < text.length) {
            val c = text[i]
            if (c == '\n' || c == '[') return -1
            if (c == ']') break
            i++
        }
        if (i == start + 2 || i + 1 >= text.length || text[i + 1] != ']') return -1
        val end = i + 2
        if (end < text.length && (text[end] == '(' || text[end] == '[')) return -1
        return end
    }

    /**
     * The place after the code span that the backticks at [start] open, or after those
     * backticks when nothing closes them before the paragraph ends.
     */
    private fun afterCodeSpan(text: CharSequence, start: Int): Int {
        var open = start
        while (open < text.length && text[open] == '`') open++
        val run = open - start
        var i = open
        while (i < text.length) {
            val c = text[i]
            if (c == '\n') {
                // An empty line ends the paragraph, and the span with it.
                val next = lineEnd(text, i + 1)
                if (isBlank(text, i + 1, next)) return open
                i++
            } else if (c == '`') {
                var close = i
                while (close < text.length && text[close] == '`') close++
                if (close - i == run) return close
                i = close
            } else {
                i++
            }
        }
        return open
    }

    private fun lineEnd(text: CharSequence, from: Int): Int {
        var i = from
        while (i < text.length && text[i] != '\n') i++
        return i
    }

    private fun isBlank(text: CharSequence, start: Int, end: Int): Boolean {
        for (i in start until end) if (text[i] != ' ' && text[i] != '\t') return false
        return true
    }

    private fun indexOf(text: CharSequence, what: String, from: Int): Int {
        var i = from
        val last = text.length - what.length
        while (i <= last) {
            var same = true
            for (k in what.indices) {
                if (text[i + k] != what[k]) {
                    same = false
                    break
                }
            }
            if (same) return i
            i++
        }
        return -1
    }
}
