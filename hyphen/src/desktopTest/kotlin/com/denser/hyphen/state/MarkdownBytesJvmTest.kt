package com.denser.hyphen.state

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [MarkdownBytes] against the JVM's own strict UTF-8 decoder, on bytes made to be nearly
 * valid: every verdict, every offset and every decoded text has to agree.
 */
class MarkdownBytesJvmTest {

    /** The text, or the offset of the first malformed byte as a negative number minus one. */
    private fun strictJvm(bytes: ByteArray): Pair<String?, Int> {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val input = ByteBuffer.wrap(bytes)
        val output = CharBuffer.allocate(bytes.size + 1)
        val result = decoder.decode(input, output, true)
        if (result.isError) return null to input.position()
        decoder.flush(output)
        output.flip()
        return output.toString() to -1
    }

    private val pieces = listOf(
        "a", " ", "\n", "#", "*", "\u0000", "\u007F", "\u0080", "\u00E9", "\u07FF", "\u0800", "\u20AC", "\uD7FF",
        "\uE000", "\uFEFF", "\uFFFD", "\uFFFF", "\uD800\uDC00", "\uD83D\uDE00", "\uDBFF\uDFFF",
    )

    private fun nearlyValid(random: Random): ByteArray {
        val text = buildString { repeat(random.nextInt(0, 12)) { append(pieces[random.nextInt(pieces.size)]) } }
        val bytes = text.encodeToByteArray().toMutableList()
        repeat(random.nextInt(0, 3)) {
            when (random.nextInt(4)) {
                0 -> if (bytes.isNotEmpty()) bytes[random.nextInt(bytes.size)] = random.nextInt(256).toByte()
                1 -> if (bytes.isNotEmpty()) bytes.removeAt(random.nextInt(bytes.size))
                2 -> bytes.add(random.nextInt(bytes.size + 1), random.nextInt(256).toByte())
                else -> if (bytes.isNotEmpty()) repeat(random.nextInt(1, 3)) { if (bytes.isNotEmpty()) bytes.removeAt(bytes.size - 1) }
            }
        }
        return bytes.toByteArray()
    }

    @Test
    fun agreesWithTheJvmOnNearlyValidBytes() {
        val random = Random(20270101)
        var refused = 0
        var accepted = 0
        repeat(60_000) {
            val bytes = nearlyValid(random)
            val (expectedText, expectedOffset) = strictJvm(bytes)
            val shown = bytes.joinToString(" ") { "%02X".format(it) }
            when (val decoded = MarkdownBytes.decode(bytes)) {
                is MarkdownBytes.Decoded.Text -> {
                    accepted++
                    assertEquals(expectedText, decoded.text, shown)
                    val back = MarkdownBytes.encode(decoded.text)
                    assertTrue(back is MarkdownBytes.Encoded.Bytes, shown)
                    assertContentEquals(bytes, back.bytes, shown)
                }
                is MarkdownBytes.Decoded.NotUtf8 -> {
                    refused++
                    assertEquals(null, expectedText, "the JVM reads these bytes: $shown")
                    assertEquals(expectedOffset, decoded.offset, shown)
                }
            }
        }
        // Both outcomes have to be common, or the comparison proves little.
        assertTrue(refused > 10_000 && accepted > 10_000, "refused $refused, accepted $accepted")
    }

    @Test
    fun agreesWithTheJvmOnEveryTwoByteFile() {
        for (first in 0..255) {
            for (second in 0..255) {
                val bytes = byteArrayOf(first.toByte(), second.toByte())
                val (expectedText, expectedOffset) = strictJvm(bytes)
                when (val decoded = MarkdownBytes.decode(bytes)) {
                    is MarkdownBytes.Decoded.Text -> assertEquals(expectedText, decoded.text, "$first $second")
                    is MarkdownBytes.Decoded.NotUtf8 -> {
                        assertEquals(null, expectedText, "$first $second")
                        assertEquals(expectedOffset, decoded.offset, "$first $second")
                    }
                }
            }
        }
    }

    @Test
    fun agreesWithTheJvmOnEveryThreeByteCharacterStart() {
        // Every lead byte of a longer character with every pair of following bytes from the
        // edges of the ranges that decide between well-formed and not.
        val edges = intArrayOf(0x00, 0x7F, 0x80, 0x8F, 0x90, 0x9F, 0xA0, 0xBF, 0xC0, 0xFF)
        for (lead in 0xE0..0xFF) {
            for (second in edges) for (third in edges) for (fourth in edges) {
                val bytes = byteArrayOf(lead.toByte(), second.toByte(), third.toByte(), fourth.toByte())
                val (expectedText, expectedOffset) = strictJvm(bytes)
                val decoded = MarkdownBytes.decode(bytes)
                val offset = (decoded as? MarkdownBytes.Decoded.NotUtf8)?.offset ?: -1
                assertEquals(expectedOffset, offset, bytes.joinToString(" ") { "%02X".format(it) })
                if (decoded is MarkdownBytes.Decoded.Text) assertEquals(expectedText, decoded.text)
            }
        }
    }
}
