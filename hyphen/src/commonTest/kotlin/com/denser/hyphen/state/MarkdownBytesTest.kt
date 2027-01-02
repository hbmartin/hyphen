package com.denser.hyphen.state

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Files are read and written byte for byte, or refused: never repaired without a word. */
class MarkdownBytesTest {

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun textOf(bytes: ByteArray): String = assertIs<MarkdownBytes.Decoded.Text>(MarkdownBytes.decode(bytes)).text

    private fun refusedAt(bytes: ByteArray): Int = assertIs<MarkdownBytes.Decoded.NotUtf8>(MarkdownBytes.decode(bytes)).offset

    private fun bytesOf(text: String): ByteArray = assertIs<MarkdownBytes.Encoded.Bytes>(MarkdownBytes.encode(text)).bytes

    @Test
    fun plainTextIsReadAsItIs() {
        assertEquals("# Title\n\ntext\n", textOf("# Title\n\ntext\n".encodeToByteArray()))
        assertEquals("", textOf(ByteArray(0)))
    }

    @Test
    fun everyLengthOfCharacterIsRead() {
        // One, two, three and four bytes: a, e-acute, the euro sign, an emoji.
        val source = bytes(0x61, 0xC3, 0xA9, 0xE2, 0x82, 0xAC, 0xF0, 0x9F, 0x98, 0x80)
        assertEquals("a\u00E9\u20AC\uD83D\uDE00", textOf(source))
        assertContentEquals(source, bytesOf(textOf(source)))
    }

    @Test
    fun theFirstAndLastCharacterOfEachLengthAreRead() {
        val edges = listOf(
            bytes(0x00), bytes(0x7F),
            bytes(0xC2, 0x80), bytes(0xDF, 0xBF),
            bytes(0xE0, 0xA0, 0x80), bytes(0xED, 0x9F, 0xBF), bytes(0xEE, 0x80, 0x80), bytes(0xEF, 0xBF, 0xBF),
            bytes(0xF0, 0x90, 0x80, 0x80), bytes(0xF4, 0x8F, 0xBF, 0xBF),
        )
        for (edge in edges) {
            assertEquals(-1, MarkdownBytes.firstInvalidByte(edge), edge.joinToString { it.toUByte().toString(16) })
            assertContentEquals(edge, bytesOf(textOf(edge)))
        }
    }

    @Test
    fun aNulCharacterIsKept() {
        val source = bytes(0x61, 0x00, 0x62)
        assertEquals("a\u0000b", textOf(source))
        assertContentEquals(source, bytesOf("a\u0000b"))
    }

    @Test
    fun aByteOrderMarkIsKeptAsACharacter() {
        val source = bytes(0xEF, 0xBB, 0xBF, 0x23, 0x20, 0x61)
        val text = textOf(source)
        assertEquals("\uFEFF# a", text)
        // The editor takes the mark off the text and gives it back on save.
        val state = HyphenTextState(text)
        assertEquals("a", state.text)
        assertContentEquals(source, bytesOf(state.toMarkdown()))
    }

    @Test
    fun aFileInAnotherEncodingIsRefusedWhereItGoesWrong() {
        // "caf\u00E9" in Latin-1: the last byte starts a character that never arrives.
        assertEquals(3, refusedAt(bytes(0x63, 0x61, 0x66, 0xE9)))
        // The same followed by plain text: E9 must be followed by two more bytes of one kind.
        assertEquals(3, refusedAt(bytes(0x63, 0x61, 0x66, 0xE9, 0x20, 0x61, 0x62)))
        // UTF-16 text starts with FF FE, which UTF-8 never holds.
        assertEquals(0, refusedAt(bytes(0xFF, 0xFE, 0x61, 0x00)))
    }

    @Test
    fun aCharacterCutOffByTheEndOfTheFileIsRefused() {
        assertEquals(1, refusedAt(bytes(0x61, 0xC3)))
        assertEquals(1, refusedAt(bytes(0x61, 0xE2, 0x82)))
        assertEquals(0, refusedAt(bytes(0xF0, 0x9F, 0x98)))
    }

    @Test
    fun aFollowingByteWithNothingBeforeItIsRefused() {
        assertEquals(0, refusedAt(bytes(0x80)))
        assertEquals(2, refusedAt(bytes(0xC3, 0xA9, 0xA9)))
        assertEquals(1, refusedAt(bytes(0x61, 0xBF, 0x62)))
    }

    @Test
    fun overLongFormsAreRefused() {
        // Each of these spells a character that has a shorter form.
        assertEquals(0, refusedAt(bytes(0xC0, 0x80)))
        assertEquals(0, refusedAt(bytes(0xC1, 0xBF)))
        assertEquals(0, refusedAt(bytes(0xE0, 0x9F, 0xBF)))
        assertEquals(0, refusedAt(bytes(0xF0, 0x8F, 0xBF, 0xBF)))
    }

    @Test
    fun surrogatesAndValuesPastTheLastCharacterAreRefused() {
        assertEquals(0, refusedAt(bytes(0xED, 0xA0, 0x80)))
        assertEquals(0, refusedAt(bytes(0xED, 0xBF, 0xBF)))
        assertEquals(0, refusedAt(bytes(0xF4, 0x90, 0x80, 0x80)))
        assertEquals(0, refusedAt(bytes(0xF5, 0x80, 0x80, 0x80)))
        assertEquals(0, refusedAt(bytes(0xF8, 0x88, 0x80, 0x80, 0x80)))
    }

    @Test
    fun aWrongByteInTheMiddleOfACharacterIsReportedAtItsStart() {
        assertEquals(1, refusedAt(bytes(0x61, 0xE2, 0x28, 0xAC)))
        assertEquals(0, refusedAt(bytes(0xF0, 0x9F, 0x28, 0x80)))
        assertEquals(0, refusedAt(bytes(0xF0, 0x9F, 0x98, 0x28)))
    }

    @Test
    fun halfACharacterIsNotWritten() {
        assertEquals(MarkdownBytes.Encoded.NotText(1), MarkdownBytes.encode("a\uD83Db"))
        assertEquals(MarkdownBytes.Encoded.NotText(1), MarkdownBytes.encode("a\uDE00b"))
        assertEquals(MarkdownBytes.Encoded.NotText(2), MarkdownBytes.encode("ab\uD83D"))
        assertEquals(MarkdownBytes.Encoded.NotText(2), MarkdownBytes.encode("\uD83D\uDE00\uDE00"))
        assertEquals(-1, MarkdownBytes.firstUnpairedSurrogate("a\uD83D\uDE00b"))
        assertEquals(-1, MarkdownBytes.firstUnpairedSurrogate(""))
    }

    @Test
    fun aFileOpenedAndSavedUnchangedKeepsEveryByte() {
        val source = "\uFEFF---\r\ntitle: caf\u00E9\r\n---\r\n\r\n# \u00DCber \uD83D\uDE00\r\n\r\n* a\u00A0b\r\n".encodeToByteArray()
        val state = HyphenTextState(textOf(source))
        assertContentEquals(source, bytesOf(state.toMarkdown()))
    }
}
