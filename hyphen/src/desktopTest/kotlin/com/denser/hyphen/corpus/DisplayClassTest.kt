package com.denser.hyphen.corpus

import com.denser.hyphen.model.MarkdownTable
import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.ui.interaction.PassthroughKind
import com.denser.hyphen.ui.interaction.classifyPassthrough
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * What becomes of every stretch of a note that the editor keeps as source.
 *
 * Each one is either drawn (a table as a grid, a code block as a card, a reference link
 * as a link) or shown as written on purpose (math, HTML, an image). A stretch that is
 * neither has no reason to be source, and fails the test: it is either a syntax the
 * editor should draw, or a kind to add to the list here with its reason.
 */
class DisplayClassTest {

    /** How a stretch kept as source is shown. */
    enum class Shown(val drawn: Boolean, val reason: String) {
        CodeCard(true, "a code block, drawn as a card"),
        TableGrid(true, "a table, drawn as a grid"),
        Rule(true, "a horizontal rule, drawn as a line"),
        ReferenceLink(true, "a reference link with a definition, drawn as a link"),
        FootnoteMark(true, "a footnote reference or the label of its definition, drawn raised or bold"),
        AlertLabel(true, "the marker of an alert, drawn as its label"),

        BracketText(false, "text in brackets with no definition: Markdown shows it as written"),
        LinkDefinition(false, "a link definition: it is the address book of the note, not text to read"),
        Image(false, "an image: the editor loads no files"),
        Html(false, "HTML: the editor runs none"),
        Math(false, "math: protected, not typeset"),
        FrontMatter(false, "front matter: settings, kept as written"),
        WikiLink(false, "an Obsidian link: where it leads is the app's to say"),
        Embed(false, "an Obsidian embed: the editor loads no files"),
        Comment(false, "an Obsidian comment: hidden by Obsidian, shown here so that it can be edited"),
        UnderlinedHeading(false, "a heading underlined with = or -: kept in the form it was written"),
        IndentedCode(false, "indented code: kept in the form it was written"),
        NestedBlock(false, "a block inside a list item or a quote that is only drawn at the top level"),
    }

    companion object {
        /** How the raw block [raw], at [start] in [state], is shown; null when there is no reason for it. */
        fun shownAs(state: HyphenTextState, start: Int, raw: String): Shown? {
            val trimmed = raw.trimStart()
            return when (classifyPassthrough(raw)) {
                PassthroughKind.CodeFence -> Shown.CodeCard
                PassthroughKind.Table -> if (MarkdownTable.parse(raw) != null) Shown.TableGrid else null
                PassthroughKind.HorizontalRule -> Shown.Rule
                PassthroughKind.Reference -> when {
                    state.referenceLinks.any { it.start == start } -> Shown.ReferenceLink
                    state.alerts.any { it.markerStart == start } -> Shown.AlertLabel
                    else -> Shown.BracketText
                }
                PassthroughKind.Footnote -> if (state.footnotes.any { it.start == start }) Shown.FootnoteMark else Shown.BracketText
                PassthroughKind.ReferenceLink -> Shown.LinkDefinition
                PassthroughKind.Image, PassthroughKind.BadgeLink -> Shown.Image
                PassthroughKind.HtmlBlock -> Shown.Html
                PassthroughKind.FrontMatter -> Shown.FrontMatter
                PassthroughKind.WikiLink -> Shown.WikiLink
                PassthroughKind.Embed -> Shown.Embed
                PassthroughKind.Comment -> Shown.Comment
                PassthroughKind.Other -> when {
                    trimmed.startsWith("$") -> Shown.Math
                    isUnderlinedHeading(raw) -> Shown.UnderlinedHeading
                    raw.startsWith("    ") || raw.startsWith("\t") -> Shown.IndentedCode
                    trimmed.startsWith("<") || trimmed.startsWith("&") -> Shown.Html
                    startsNestedBlock(trimmed) -> Shown.NestedBlock
                    else -> null
                }
            }
        }

        private fun isUnderlinedHeading(raw: String): Boolean {
            val last = raw.trimEnd().substringAfterLast('\n', "").trim()
            return raw.contains('\n') && last.isNotEmpty() && (last.all { it == '=' } || last.all { it == '-' })
        }

        /** A code block, table or the like written inside a list item or a quote. */
        private fun startsNestedBlock(trimmed: String): Boolean =
            trimmed.startsWith(">") || trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("+ ") ||
                Regex("^\\d{1,9}[.)] ").containsMatchIn(trimmed)
    }

    private class Found(val case: String, val shown: Shown?, val raw: String)

    private fun survey(cases: List<Pair<String, String>>): List<Found> = cases.flatMap { (id, text) ->
        val state = HyphenTextState(text)
        state.spans.mapNotNull { span ->
            val raw = (span.style as? MarkupStyle.Passthrough)?.rawMarkdown ?: return@mapNotNull null
            Found(id, shownAs(state, span.start, raw), raw)
        }
    }

    private fun report(name: String, title: String, found: List<Found>): List<Found> {
        val unexplained = found.filter { it.shown == null }
        val text = buildString {
            appendLine(title)
            appendLine("${found.size} stretches kept as source: ${found.count { it.shown?.drawn == true }} drawn, " +
                "${found.count { it.shown?.drawn == false }} shown as written on purpose, ${unexplained.size} with no reason.")
            appendLine()
            for (shown in Shown.entries) {
                val count = found.count { it.shown == shown }
                if (count > 0) appendLine("${count.toString().padStart(5)}  ${if (shown.drawn) "drawn    " else "on purpose"}  ${shown.reason}")
            }
            if (unexplained.isNotEmpty()) {
                appendLine()
                appendLine("With no reason:")
                for (one in unexplained) appendLine("  ${one.case}: ${one.raw.take(100).replace("\n", "\\n")}")
            }
        }
        File(System.getProperty("hyphen.reports.dir") ?: "build/reports/hyphen", "$name.txt").apply { parentFile.mkdirs() }.writeText(text)
        return unexplained
    }

    /** Tier C: the compatibility document, section by section. */
    @Test
    fun everySourceStretchOfTheCompatibilityDocumentIsDrawnOrSourceOnPurpose() {
        assumeTrue(Corpus.has("markdific"), "The corpus was not fetched")
        val sections = Corpus.load("markdific").filter { !it.id.endsWith("#whole") }
        assertEquals(30, sections.size)
        val found = survey(sections.map { it.id to it.text })
        val unexplained = report("display-tier-c", "The compatibility document (tier C), 30 sections.", found)
        assertTrue(found.count { it.shown?.drawn == true } > 20, "the document has tables, code blocks, links and footnotes to draw")
        if (unexplained.isNotEmpty()) {
            fail("${unexplained.size} stretches of the compatibility document are kept as source for no stated reason:\n" +
                unexplained.joinToString("\n") { "  ${it.case}: ${it.raw.take(100).replace("\n", "\\n")}" })
        }
    }

    /** Tier D: our own fixtures. Their expectation files say what is drawn; this says why the rest is source. */
    @Test
    fun everySourceStretchOfOurFixturesIsDrawnOrSourceOnPurpose() {
        val dir = File(System.getProperty("hyphen.fixtures.dir") ?: "src/desktopTest/resources/fixtures")
        assumeTrue(dir.isDirectory, "No fixtures at $dir")
        val files = dir.walkTopDown().filter { it.isFile && it.extension == "md" }.sortedBy { it.path }.toList()
        assertTrue(files.size > 80, "found ${files.size} fixtures")
        val found = survey(files.map { it.relativeTo(dir).path.removeSuffix(".md") to it.readText() })
        val unexplained = report("display-tier-d", "Our own fixtures (tier D), ${files.size} files.", found)
        if (unexplained.isNotEmpty()) {
            fail("${unexplained.size} stretches of the fixtures are kept as source for no stated reason:\n" +
                unexplained.joinToString("\n") { "  ${it.case}: ${it.raw.take(100).replace("\n", "\\n")}" })
        }
    }
}
