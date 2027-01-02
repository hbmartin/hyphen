package com.denser.hyphen.fixtures

import com.denser.hyphen.corpus.CorpusCase
import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.testing.EditScript
import com.denser.hyphen.ui.interaction.classifyPassthrough
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/**
 * Our own test files under `resources/fixtures`.
 *
 * A fixture is a `.md` file, or an entry in `escaped.json` when its exact bytes matter
 * (line endings, a byte order mark, control characters) and a text editor or Git could
 * change them. Next to a `.md` file, a `.expect` file says what the editor should draw.
 */
object Fixtures {

    val dir: File
        get() = File(System.getProperty("hyphen.fixtures.dir") ?: error("hyphen.fixtures.dir is not set"))

    fun all(): List<CorpusCase> {
        val files = dir.walkTopDown().filter { it.isFile && it.extension == "md" }.sortedBy { it.path }.map { file ->
            val id = file.relativeTo(dir).invariantSeparatorsPath.removeSuffix(".md")
            CorpusCase(id, "fixtures", id.substringBefore('/'), emptyList(), file.readText(Charsets.UTF_8))
        }.toList()
        val escaped = Json.parseToJsonElement(File(dir, "escaped.json").readText()).jsonArray.map { element ->
            val obj = element.jsonObject
            CorpusCase(obj.getValue("id").jsonPrimitive.content, "fixtures", "escaped", emptyList(), obj.getValue("source").jsonPrimitive.content)
        }
        return files + escaped
    }

    /** The expectation file of a fixture, if it has one. */
    fun expectation(id: String): Expectation? {
        val file = File(dir, "$id.expect")
        return if (file.isFile) Expectation.parse(file.readText(Charsets.UTF_8)) else null
    }

    /** Style name as the expectation files spell it. */
    fun styleName(style: MarkupStyle): String = when (style) {
        is MarkupStyle.Link -> "Link(${style.url})"
        is MarkupStyle.Mention -> "Mention(${style.scheme}:${style.id})"
        is MarkupStyle.Passthrough -> "Raw"
        else -> style.toString()
    }

    /** What the editor draws for [source], one line per style, in the expectation format. */
    fun describe(source: String): List<String> {
        val state = HyphenTextState(source)
        val text = state.text
        val styles = state.spans
            .sortedWith(compareBy<MarkupStyleRange>({ it.start }, { it.end }, { it.style.toString() }))
            .map { span -> "${styleName(span.style)} ${EditScript.quote(text.substring(span.start, span.end.coerceAtMost(text.length)))}" }
        // An alert is no style: it is read off the quote. It is named here like one.
        val alerts = state.alerts.map { alert ->
            "Alert(${alert.type.marker}) ${EditScript.quote(text.substring(alert.start, alert.end))}"
        }
        // So are a reference link whose definition is found, and a footnote.
        val links = state.referenceLinks.map { link ->
            "Link(${link.url}) ${EditScript.quote(text.substring(link.textStart, link.textEnd))}"
        }
        val footnotes = state.footnotes.map { note ->
            val name = if (note.isDefinition) "FootnoteDefinition" else "FootnoteReference"
            "$name ${EditScript.quote(text.substring(note.start, note.end))}"
        }
        return styles + alerts + links + footnotes
    }
}

/**
 * What the editor should draw for one fixture.
 *
 * ```
 * # A comment.
 * status: drawn            # or: source-on-purpose
 * text "italic and bold"   # the text on screen, markers removed
 * Italic "italic"          # a style and exactly the text it covers
 * Link(https://example.com) "text"
 * Raw "```\ncode\n```"     # kept as source
 * Alert(NOTE) "> [!NOTE]\n> text"   # an alert and the quote lines it covers
 * any Blockquote           # at least one run of this style, wherever it is
 * not Italic               # this style must not appear at all
 * kind Table               # every raw block here is one the editor treats as a table
 * ```
 */
class Expectation(
    val status: String,
    val text: String?,
    val present: List<String>,
    val absent: List<String>,
    val any: List<String>,
    val rawKind: String?,
) {
    /** The lines of this expectation the editor does not meet for [source]. */
    fun unmet(source: String): List<String> {
        val state = HyphenTextState(source)
        val drawn = Fixtures.describe(source).toSet()
        val names = state.spans.map { Fixtures.styleName(it.style).substringBefore('(') }.toSet() +
            (if (state.alerts.isEmpty()) emptySet() else setOf("Alert")) +
            (if (state.referenceLinks.isEmpty()) emptySet() else setOf("Link")) +
            state.footnotes.map { if (it.isDefinition) "FootnoteDefinition" else "FootnoteReference" }
        return buildList {
            if (text != null && state.text != text) add("text ${EditScript.quote(text)}")
            present.filter { it !in drawn }.forEach { add(it) }
            any.filter { it !in names }.forEach { add("any $it") }
            absent.filter { it in names }.forEach { add("not $it") }
            if (rawKind != null) {
                val kinds = state.spans.mapNotNull { (it.style as? MarkupStyle.Passthrough)?.rawMarkdown }
                    .map { classifyPassthrough(it).name }
                if (kinds.isEmpty() || kinds.any { it != rawKind }) add("kind $rawKind")
            }
        }
    }

    companion object {
        fun parse(content: String): Expectation {
            var status = "drawn"
            var text: String? = null
            val present = mutableListOf<String>()
            val absent = mutableListOf<String>()
            val any = mutableListOf<String>()
            var rawKind: String? = null
            for (raw in content.lines()) {
                val line = raw.trim()
                when {
                    line.isEmpty() || line.startsWith("#") -> {}
                    line.startsWith("status:") -> status = line.removePrefix("status:").substringBefore('#').trim()
                    line.startsWith("text ") -> text = EditScript.unquote(line.removePrefix("text ").trim())
                    line.startsWith("not ") -> absent += line.removePrefix("not ").trim()
                    line.startsWith("any ") -> any += line.removePrefix("any ").trim()
                    line.startsWith("kind ") -> rawKind = line.removePrefix("kind ").trim()
                    else -> {
                        val quoteAt = line.indexOf(" \"")
                        require(quoteAt > 0) { "Expectation line needs a style and a quoted text: $line" }
                        // Re-quote so the comparison does not depend on how the file spelled it.
                        present += line.substring(0, quoteAt) + " " + EditScript.quote(EditScript.unquote(line.substring(quoteAt + 1)))
                    }
                }
            }
            return Expectation(status, text, present, absent, any, rawKind)
        }
    }
}
