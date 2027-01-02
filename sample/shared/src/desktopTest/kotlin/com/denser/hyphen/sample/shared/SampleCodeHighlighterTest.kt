package com.denser.hyphen.sample.shared

import androidx.compose.ui.graphics.Color
import com.denser.hyphen.ui.code.CodeHighlight
import dev.snipme.highlights.model.PhraseLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Highlighting for a black-and-white screen: weight and slant, and no colour. */
class SampleCodeHighlighterTest {

    private val code = """
        // adds one
        fun next(n: Int): Int {
            val one = 1 /* the step */
            return n + one
        }
    """.trimIndent()

    private fun List<CodeHighlight>.of(code: String) = map { code.substring(it.start, it.end) to it.style }

    @Test
    fun keywordsAreBoldAndCommentsAreItalic() {
        val highlights = SampleCodeHighlighter.monochrome.highlight(code, "kotlin").of(code)
        val bold = highlights.filter { it.second == SampleCodeHighlighter.MonochromeKeyword }.map { it.first }
        val italic = highlights.filter { it.second == SampleCodeHighlighter.MonochromeComment }.map { it.first }
        assertEquals(listOf("fun", "val", "return"), bold)
        assertEquals(listOf("// adds one", "/* the step */"), italic)
        assertEquals(bold.size + italic.size, highlights.size, "nothing else is styled")
    }

    @Test
    fun noHighlightHasAColour() {
        for (language in listOf("kotlin", "python", "js", "rust", "bash")) {
            for (highlight in SampleCodeHighlighter.monochrome.highlight(code, language)) {
                assertEquals(Color.Unspecified, highlight.style.color, language)
                assertEquals(Color.Unspecified, highlight.style.background, language)
            }
        }
    }

    @Test
    fun theHighlightsAreInOrderAndInsideTheCode() {
        val highlights = SampleCodeHighlighter.monochrome.highlight(code, "kotlin")
        assertTrue(highlights.isNotEmpty())
        assertEquals(highlights.sortedBy { it.start }, highlights)
        for (highlight in highlights) assertTrue(highlight.start >= 0 && highlight.start < highlight.end && highlight.end <= code.length)
    }

    @Test
    fun aKeywordInsideACommentIsPartOfTheComment() {
        val highlights = SampleCodeHighlighter.monochromeHighlights(
            length = 40,
            bold = listOf(PhraseLocation(0, 3), PhraseLocation(12, 15)),
            italic = listOf(PhraseLocation(10, 30)),
        )
        assertEquals(
            listOf(
                CodeHighlight(0, 3, SampleCodeHighlighter.MonochromeKeyword),
                CodeHighlight(10, 30, SampleCodeHighlighter.MonochromeComment),
            ),
            highlights,
        )
    }

    @Test
    fun whatIsOutsideTheCodeOrEmptyIsLeftOut() {
        val highlights = SampleCodeHighlighter.monochromeHighlights(
            length = 10,
            bold = listOf(PhraseLocation(4, 4), PhraseLocation(8, 12), PhraseLocation(1, 3)),
            italic = listOf(PhraseLocation(9, 20), PhraseLocation(5, 7)),
        )
        assertEquals(
            listOf(
                CodeHighlight(1, 3, SampleCodeHighlighter.MonochromeKeyword),
                CodeHighlight(5, 7, SampleCodeHighlighter.MonochromeComment),
            ),
            highlights,
        )
    }

    @Test
    fun codeInALanguageItDoesNotKnowAndEmptyCodeGetNoHighlights() {
        assertTrue(SampleCodeHighlighter.monochrome.highlight(code, "mermaid").isEmpty())
        assertTrue(SampleCodeHighlighter.monochrome.highlight(code, "plain").isEmpty())
        assertTrue(SampleCodeHighlighter.monochrome.highlight("", "kotlin").isEmpty())
    }

    @Test
    fun theMonochromeThemeIsTheSameInLightAndDark() {
        val light = SampleCodeHighlighter.forTheme(SampleHighlightTheme.Monochrome, dark = false)
        val dark = SampleCodeHighlighter.forTheme(SampleHighlightTheme.Monochrome, dark = true)
        assertEquals(light.highlight(code, "kotlin"), dark.highlight(code, "kotlin"))
        assertEquals(SampleCodeHighlighter.monochrome.highlight(code, "kotlin"), light.highlight(code, "kotlin"))
    }
}
