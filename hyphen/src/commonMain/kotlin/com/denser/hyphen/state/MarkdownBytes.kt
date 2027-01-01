package com.denser.hyphen.state

/**
 * Turns the bytes of a Markdown file into text and back without changing any of them.
 *
 * The usual ways to decode a file replace every byte that is not valid UTF-8 with U+FFFD
 * and say nothing, so a file in another encoding, or a damaged one, is rewritten on the
 * first save with its text destroyed. [decode] refuses such a file instead, and the app
 * can then open it read-only or ask which encoding it is in. For every file it accepts,
 * `encode(decode(bytes))` gives back exactly `bytes`.
 *
 * A byte order mark at the start is kept as the character U+FEFF; [HyphenTextState] takes
 * it off the text on load and puts it back in [HyphenTextState.toMarkdown].
 */
object MarkdownBytes {

    /** What [decode] made of a file's bytes. */
    sealed interface Decoded {
        /** The file is valid UTF-8 and this is its text. */
        data class Text(val text: String) : Decoded

        /**
         * The file is not valid UTF-8.
         *
         * @property offset The first byte that cannot be read.
         */
        data class NotUtf8(val offset: Int) : Decoded
    }

    /** What [encode] made of a text. */
    sealed interface Encoded {
        /** The text as UTF-8. */
        class Bytes(val bytes: ByteArray) : Encoded

        /**
         * The text cannot be written: it holds half of a character (a surrogate without its
         * pair), which no file can store.
         *
         * @property offset Where in the text the half character is.
         */
        data class NotText(val offset: Int) : Encoded
    }

    /** The text of [bytes], or where they stop being UTF-8. Nothing is replaced or dropped. */
    fun decode(bytes: ByteArray): Decoded {
        val bad = firstInvalidByte(bytes)
        return if (bad >= 0) Decoded.NotUtf8(bad) else Decoded.Text(bytes.decodeToString())
    }

    /** [text] as UTF-8, or where it holds something that cannot be written. */
    fun encode(text: String): Encoded {
        val bad = firstUnpairedSurrogate(text)
        return if (bad >= 0) Encoded.NotText(bad) else Encoded.Bytes(text.encodeToByteArray())
    }

    /**
     * The place of the first byte in [bytes] that is not part of a well-formed UTF-8
     * character, or -1. Over-long forms, surrogates and values past U+10FFFF are not
     * well-formed, and neither is a character cut off by the end of the file.
     */
    fun firstInvalidByte(bytes: ByteArray): Int {
        var i = 0
        val size = bytes.size
        while (i < size) {
            val lead = bytes[i].toInt() and 0xFF
            if (lead < 0x80) {
                i++
                continue
            }
            // How many bytes follow, and the range the first of them must be in. That
            // first range is what rules out over-long forms, surrogates and large values.
            val following: Int
            var low = 0x80
            var high = 0xBF
            when (lead) {
                in 0xC2..0xDF -> following = 1
                0xE0 -> { following = 2; low = 0xA0 }
                in 0xE1..0xEC, 0xEE, 0xEF -> following = 2
                0xED -> { following = 2; high = 0x9F }
                0xF0 -> { following = 3; low = 0x90 }
                in 0xF1..0xF3 -> following = 3
                0xF4 -> { following = 3; high = 0x8F }
                else -> return i
            }
            if (i + following >= size) return i
            val second = bytes[i + 1].toInt() and 0xFF
            if (second < low || second > high) return i
            for (k in 2..following) {
                val next = bytes[i + k].toInt() and 0xFF
                if (next < 0x80 || next > 0xBF) return i
            }
            i += following + 1
        }
        return -1
    }

    /** The place of the first surrogate in [text] that is not half of a pair, or -1. */
    fun firstUnpairedSurrogate(text: CharSequence): Int {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c.isHighSurrogate()) {
                if (i + 1 >= text.length || !text[i + 1].isLowSurrogate()) return i
                i += 2
            } else if (c.isLowSurrogate()) {
                return i
            } else {
                i++
            }
        }
        return -1
    }
}
