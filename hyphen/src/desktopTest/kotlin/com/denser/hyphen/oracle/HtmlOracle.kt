package com.denser.hyphen.oracle

import org.commonmark.ext.autolink.AutolinkExtension
import org.commonmark.ext.footnotes.FootnotesExtension
import org.commonmark.ext.gfm.alerts.AlertsExtension
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import org.commonmark.node.Emphasis
import org.commonmark.node.Node
import org.commonmark.node.StrongEmphasis
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer

/**
 * Says whether two Markdown texts mean the same thing, by rendering both to HTML with a
 * parser that shares no code with Hyphen (commonmark-java with the GFM extensions).
 *
 * It sorts a save that changed the text into "different text, same meaning" and
 * "different meaning". It is not a judge of Hyphen's own extensions: `==highlight==` is
 * plain text to it on both sides.
 */
object HtmlOracle {
    private val extensions = listOf(
        TablesExtension.create(),
        StrikethroughExtension.create(),
        AutolinkExtension.create(),
        TaskListItemsExtension.create(),
        FootnotesExtension.create(),
        AlertsExtension.create(),
    )
    private val parser = Parser.builder().extensions(extensions).build()
    private val renderer = HtmlRenderer.builder().extensions(extensions).build()

    fun render(markdown: String): String = renderer.render(parser.parse(markdown))

    /**
     * What a reader sees, as HTML. Two runs of one inline style that touch are joined:
     * `<em>a</em><em>b</em>` looks exactly like `<em>ab</em>`, and the editor holds the two
     * as one run, so it writes one pair of markers where the file had two.
     */
    fun meaning(markdown: String): String {
        val document = parser.parse(markdown)
        joinTouchingRuns(document)
        return renderer.render(document)
    }

    /**
     * Joins in the parsed tree, so that only real styles are joined: the same characters
     * inside raw HTML, such as `<textarea></em><em></textarea>`, are content and stay.
     */
    private fun joinTouchingRuns(node: Node) {
        var child = node.firstChild
        while (child != null) {
            var next = child.next
            while (next != null && isSameStyle(child, next)) {
                var moved = next.firstChild
                while (moved != null) {
                    val following = moved.next
                    child.appendChild(moved)
                    moved = following
                }
                val following = next.next
                next.unlink()
                next = following
            }
            joinTouchingRuns(child)
            child = child.next
        }
    }

    private fun isSameStyle(first: Node, second: Node): Boolean =
        (first is Emphasis && second is Emphasis) ||
            (first is StrongEmphasis && second is StrongEmphasis) ||
            (first is Strikethrough && second is Strikethrough)

    /** Null when the oracle itself cannot read one of the texts. */
    fun sameMeaning(original: String, saved: String): Boolean? = try {
        meaning(original) == meaning(saved)
    } catch (t: Throwable) {
        null
    }
}
