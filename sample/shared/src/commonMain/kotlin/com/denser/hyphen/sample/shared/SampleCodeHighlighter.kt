package com.denser.hyphen.sample.shared

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import com.denser.hyphen.ui.code.CodeHighlight
import com.denser.hyphen.ui.code.CodeHighlighter
import dev.snipme.highlights.Highlights
import dev.snipme.highlights.model.BoldHighlight
import dev.snipme.highlights.model.ColorHighlight
import dev.snipme.highlights.model.PhraseLocation
import dev.snipme.highlights.model.SyntaxLanguage
import dev.snipme.highlights.model.SyntaxThemes

enum class SampleHighlightTheme {
    Atom,
    Darcula,
    Monokai,
    Pastel,

    /** No colours: keywords and annotations are bold, comments are italic. For e-ink. */
    Monochrome,
}

internal object SampleCodeHighlighter {

    val supportedLanguages: List<String> = listOf("plain") + SyntaxLanguage.entries
        .filter { it != SyntaxLanguage.DEFAULT }
        .map { it.name.lowercase() }

    private val cache = mutableMapOf<Pair<SampleHighlightTheme, Boolean>, CodeHighlighter>()

    fun forTheme(theme: SampleHighlightTheme, dark: Boolean): CodeHighlighter =
        cache.getOrPut(theme to dark) { create(theme, dark) }

    /**
     * Highlighting that needs no colour and no shades of grey, for a black-and-white
     * screen: keywords and annotations are bold, comments are italic, and everything else
     * is left as it is.
     */
    val monochrome: CodeHighlighter = CodeHighlighter { code, language ->
        if (code.isEmpty()) return@CodeHighlighter emptyList()
        val syntaxLanguage = mapLanguage(language) ?: return@CodeHighlighter emptyList()
        val structure = Highlights.Builder().code(code).language(syntaxLanguage).build().getCodeStructure()
        monochromeHighlights(
            length = code.length,
            bold = structure.keywords + structure.annotations,
            italic = structure.comments + structure.multilineComments,
        )
    }

    /**
     * The bold and italic stretches as highlights, in the order they stand in the code.
     * A keyword inside a comment is part of the comment, so it is italic and not bold.
     */
    internal fun monochromeHighlights(
        length: Int,
        bold: Collection<PhraseLocation>,
        italic: Collection<PhraseLocation>,
    ): List<CodeHighlight> {
        val comments = italic.filter { it.start < it.end && it.start >= 0 && it.end <= length }.sortedBy { it.start }
        val result = ArrayList<CodeHighlight>(bold.size + comments.size)
        for (comment in comments) result += CodeHighlight(comment.start, comment.end, MonochromeComment)
        for (word in bold) {
            if (word.start >= word.end || word.start < 0 || word.end > length) continue
            if (comments.any { word.start < it.end && it.start < word.end }) continue
            result += CodeHighlight(word.start, word.end, MonochromeKeyword)
        }
        result.sortBy { it.start }
        return result
    }

    internal val MonochromeKeyword = SpanStyle(fontWeight = FontWeight.Bold)
    internal val MonochromeComment = SpanStyle(fontStyle = FontStyle.Italic)

    private fun create(theme: SampleHighlightTheme, dark: Boolean): CodeHighlighter {
        val syntaxTheme = when (theme) {
            SampleHighlightTheme.Atom -> SyntaxThemes.atom(darkMode = dark)
            SampleHighlightTheme.Darcula -> SyntaxThemes.darcula(darkMode = dark)
            SampleHighlightTheme.Monokai -> SyntaxThemes.monokai(darkMode = dark)
            SampleHighlightTheme.Pastel -> SyntaxThemes.pastel(darkMode = dark)
            SampleHighlightTheme.Monochrome -> return monochrome
        }
        return CodeHighlighter { code, language ->
            if (code.isEmpty()) return@CodeHighlighter emptyList()
            val syntaxLanguage = mapLanguage(language) ?: return@CodeHighlighter emptyList()
            val highlights = Highlights.Builder()
                .code(code)
                .theme(syntaxTheme)
                .language(syntaxLanguage)
                .build()
                .getHighlights()
            val result = ArrayList<CodeHighlight>(highlights.size)
            for (h in highlights) {
                val start = h.location.start
                val end = h.location.end
                if (start >= end) continue
                when (h) {
                    is ColorHighlight -> result += CodeHighlight(
                        start = start,
                        end = end,
                        style = SpanStyle(color = Color(h.rgb or 0xFF000000.toInt())),
                    )
                    is BoldHighlight -> result += CodeHighlight(
                        start = start,
                        end = end,
                        style = SpanStyle(fontWeight = FontWeight.Bold),
                    )
                }
            }
            result
        }
    }

    private fun mapLanguage(name: String): SyntaxLanguage? = when (name.trim().lowercase()) {
        "kotlin", "kt" -> SyntaxLanguage.KOTLIN
        "java" -> SyntaxLanguage.JAVA
        "python", "py" -> SyntaxLanguage.PYTHON
        "javascript", "js" -> SyntaxLanguage.JAVASCRIPT
        "typescript", "ts" -> SyntaxLanguage.TYPESCRIPT
        "c" -> SyntaxLanguage.C
        "cpp", "c++" -> SyntaxLanguage.CPP
        "csharp", "c#", "cs" -> SyntaxLanguage.CSHARP
        "go", "golang" -> SyntaxLanguage.GO
        "rust", "rs" -> SyntaxLanguage.RUST
        "swift" -> SyntaxLanguage.SWIFT
        "dart" -> SyntaxLanguage.DART
        "bash", "sh", "shell", "zsh" -> SyntaxLanguage.SHELL
        "ruby", "rb" -> SyntaxLanguage.RUBY
        "php" -> SyntaxLanguage.PHP
        "perl", "pl" -> SyntaxLanguage.PERL
        "coffeescript" -> SyntaxLanguage.COFFEESCRIPT
        else -> null
    }
}

/**
 * A code highlighter that uses weight and slant and no colour, for a screen that shows
 * colours as greys.
 */
val monochromeCodeHighlighter: CodeHighlighter get() = SampleCodeHighlighter.monochrome
