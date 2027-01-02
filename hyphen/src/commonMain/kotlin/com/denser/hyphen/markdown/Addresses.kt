package com.denser.hyphen.markdown

/**
 * Addresses that are links because of their text alone: `https://example.com`,
 * `www.example.com` and `user@example.com`, with nothing around them or in angle brackets.
 *
 * These functions say how such an address is spelled and where the link goes. Whether a
 * file reads given characters as a link also depends on what stands beside them; writing
 * finds that out by reading back what it wrote.
 */
internal object Addresses {

    /**
     * Where a link goes when [text] from [start] to [end] stands in a file with nothing
     * around it: the text itself when it starts with `http://` or `https://`, `http://` and
     * the text when it starts with `www.`, `mailto:` and the text when it is an e-mail
     * address. `null` for any other text.
     */
    fun bareAddressOf(text: CharSequence, start: Int, end: Int): String? {
        if (start < 0 || start >= end || end > text.length) return null
        for (i in start until end) if (text[i].isWhitespace()) return null
        return when {
            startsWith(text, start, end, "http://") || startsWith(text, start, end, "https://") ->
                text.substring(start, end)
            // Before `www.`: `www.user@example.com` is an e-mail address.
            isEmail(text, start, end) -> "mailto:" + text.substring(start, end)
            startsWith(text, start, end, "www.") -> "http://" + text.substring(start, end)
            else -> null
        }
    }

    /** The same for text written in angle brackets, `<address>`. */
    fun angleAddressOf(text: CharSequence, start: Int, end: Int): String? {
        if (start < 0 || start >= end || end > text.length) return null
        // No space and no ASCII control character. A no-break space is neither. Whether
        // an angle bracket inside ends the address is for the reader to say: `<br>` does
        // not, and what is written is always read back before it is used.
        for (i in start until end) {
            val c = text[i]
            if (c <= ' ' || c == '\u007F') return null
        }
        return when {
            startsWith(text, start, end, "http://") || startsWith(text, start, end, "https://") ||
                startsWith(text, start, end, "mailto:") -> text.substring(start, end)
            isEmail(text, start, end) -> "mailto:" + text.substring(start, end)
            else -> null
        }
    }

    /**
     * The e-mail address around the `@` at [at], looking no further than [from] and [to]:
     * its start and end, or `null` when the `@` is in none.
     *
     * The rule is GitHub's. Before the `@`: letters, digits, `.`, `+`, `-` and `_`. After
     * it: letters, digits, `-` and `_`, in parts divided by single periods, with at least
     * one period and a letter at the end. All of these are ASCII.
     */
    fun emailAround(text: CharSequence, at: Int, from: Int, to: Int): IntRange? {
        var start = at
        while (start > from && isLocalChar(text[start - 1])) start--
        if (start == at) return null
        var end = at + 1
        var periods = 0
        while (end < to) {
            val c = text[end]
            if (isAlnum(c) || c == '-' || c == '_') {
                end++
            } else if (c == '.' && end + 1 < to && isAlnum(text[end + 1])) {
                periods++
                end++
            } else {
                break
            }
        }
        // A second @ right after makes neither an address.
        if (end < to && text[end] == '@') return null
        if (periods == 0 || !isLetter(text[end - 1])) return null
        return start until end
    }

    /** True when the text from [start] to [end] is one e-mail address and nothing else. */
    fun isEmail(text: CharSequence, start: Int, end: Int): Boolean {
        var at = -1
        for (i in start until end) {
            if (text[i] == '@') {
                if (at != -1) return false
                at = i
            }
        }
        if (at == -1) return false
        val found = emailAround(text, at, start, end) ?: return false
        return found.first == start && found.last + 1 == end
    }

    private fun startsWith(text: CharSequence, start: Int, end: Int, prefix: String): Boolean {
        if (end - start < prefix.length) return false
        for (i in prefix.indices) {
            if (!text[start + i].equals(prefix[i], ignoreCase = true)) return false
        }
        return true
    }

    private fun isLetter(c: Char) = c in 'a'..'z' || c in 'A'..'Z'
    private fun isAlnum(c: Char) = isLetter(c) || c in '0'..'9'
    private fun isLocalChar(c: Char) = isAlnum(c) || c == '.' || c == '+' || c == '-' || c == '_'
}
