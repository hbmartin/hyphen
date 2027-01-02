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
     * What a reader sees, as HTML, with the inline styles put in one order.
     *
     * Two runs of one style that touch are joined: `<em>a</em><em>b</em>` looks exactly
     * like `<em>ab</em>`, and the editor holds the two as one run, so it writes one pair
     * of markers where the file had two. For the same reason which style is inside which
     * does not count: `~_a_~_b_` is a struck italic a and an italic b, and so is
     * `*~a~b*`, which is how the editor writes it once the two italic runs are one.
     */
    fun meaning(markdown: String): String {
        val document = parser.parse(markdown)
        inOneOrder(document)
        return renderer.render(document)
    }

    private const val STRONG = 1
    private const val EMPHASIS = 2
    private const val STRIKE = 4
    private val order = intArrayOf(STRONG, EMPHASIS, STRIKE)

    private fun styleOf(node: Node): Int = when (node) {
        is StrongEmphasis -> STRONG
        is Emphasis -> EMPHASIS
        is Strikethrough -> STRIKE
        else -> 0
    }

    /**
     * Rebuilds the styles under [parent]: every piece of content keeps the styles it is
     * in, and the styles are nested strong, then emphasis, then strikethrough, each
     * reaching as far as the pieces beside it share it.
     *
     * This works on the parsed tree, so only real styles are touched: the same characters
     * inside raw HTML, such as `<textarea></em><em></textarea>`, are content and stay.
     */
    private fun inOneOrder(parent: Node) {
        val pieces = ArrayList<Node>()
        val styles = ArrayList<Int>()
        fun collect(node: Node, inside: Int) {
            var child = node.firstChild
            while (child != null) {
                val next = child.next
                val style = styleOf(child)
                if (style != 0) collect(child, inside or style) else {
                    pieces.add(child)
                    styles.add(inside)
                }
                child = next
            }
        }
        collect(parent, 0)

        if (styles.any { it != 0 }) {
            var child = parent.firstChild
            while (child != null) {
                val next = child.next
                child.unlink()
                child = next
            }
            val open = ArrayList<Node>()
            val openStyles = ArrayList<Int>()
            for (index in pieces.indices) {
                val wanted = order.filter { styles[index] and it != 0 }
                var shared = 0
                while (shared < open.size && shared < wanted.size && openStyles[shared] == wanted[shared]) shared++
                while (open.size > shared) {
                    open.removeAt(open.size - 1)
                    openStyles.removeAt(openStyles.size - 1)
                }
                for (style in wanted.drop(shared)) {
                    val wrapper: Node = when (style) {
                        STRONG -> StrongEmphasis("**")
                        EMPHASIS -> Emphasis("*")
                        else -> Strikethrough("~~")
                    }
                    (open.lastOrNull() ?: parent).appendChild(wrapper)
                    open.add(wrapper)
                    openStyles.add(style)
                }
                (open.lastOrNull() ?: parent).appendChild(pieces[index])
            }
        }
        for (piece in pieces) inOneOrder(piece)
    }

    /** Null when the oracle itself cannot read one of the texts. */
    fun sameMeaning(original: String, saved: String): Boolean? = try {
        meaning(original) == meaning(saved)
    } catch (t: Throwable) {
        null
    }
}
