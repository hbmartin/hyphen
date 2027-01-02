package com.denser.hyphen.markdown

import com.denser.hyphen.model.AlertRange
import com.denser.hyphen.model.AlertType
import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.testing.EditScript
import com.denser.hyphen.testing.EditorDriver
import com.denser.hyphen.testing.EditorRules
import com.denser.hyphen.ui.internal.VisualEditCache
import com.denser.hyphen.ui.internal.VisualTransform
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A GitHub alert is a quote whose first line is `[!NOTE]` or one of four other markers.
 * The editor keeps nothing for it: it reads it off the text and the quote lines.
 */
class AlertsTest {

    private fun alerts(source: String): List<AlertRange> = HyphenTextState(source).alerts

    /** The alerts of [source] as `TYPE "the lines it covers"`. */
    private fun shown(source: String): List<String> {
        val state = HyphenTextState(source)
        return state.alerts.map { "${it.type.marker} ${EditScript.quote(state.text.substring(it.start, it.end))}" }
    }

    /** Opens [source], runs [script] with every rule checked on the way, and returns the editor. */
    private fun edited(source: String, vararg script: String): HyphenTextState {
        val edits = script.map(EditScript::decode)
        assertNull(EditorRules.checkScript(source, edits), "$source ${script.toList()}")
        val state = HyphenTextState(source)
        val driver = EditorDriver(state)
        edits.forEach(driver::apply)
        return state
    }

    // ---- what is an alert ------------------------------------------------------------------

    @Test
    fun eachOfTheFiveKindsIsFound() {
        for (type in AlertType.entries) {
            val source = "> [!${type.marker}]\n> Some text.\n"
            val found = alerts(source).single()
            assertEquals(type, found.type)
            assertEquals(0, found.start)
            assertEquals(source.length - 1, found.end, "the alert ends with its last line")
            assertEquals("[!${type.marker}]", source.substring(found.markerStart, found.markerEnd))
        }
    }

    @Test
    fun theNameMayBeInAnyCase() {
        assertEquals(AlertType.Note, alerts("> [!note]\n> text").single().type)
        assertEquals(AlertType.Caution, alerts("> [!Caution]\n> text").single().type)
        assertEquals(AlertType.Important, AlertType.of("iMpOrTaNt"))
        assertNull(AlertType.of("NOTES"))
        assertNull(AlertType.of("NOT"))
        assertNull(AlertType.of(""))
    }

    @Test
    fun theMarkerStaysInTheTextAndTheQuoteKeepsItsLines() {
        val state = HyphenTextState("> [!TIP]\n> Helpful *advice*.\n")
        assertEquals("> [!TIP]\n> Helpful advice.\n", state.text)
        assertEquals(2, state.spans.count { it.style is MarkupStyle.Blockquote })
        assertTrue(state.spans.any { it.style is MarkupStyle.Italic }, "the text of an alert is styled as any quote is")
        assertEquals(listOf(AlertRange(AlertType.Tip, 0, 26, 2, 8)), state.alerts)
    }

    @Test
    fun aMarkerWithNothingUnderItIsAnAlertAlready() {
        assertEquals(listOf("NOTE \"> [!NOTE]\""), shown("> [!NOTE]"))
        assertEquals(listOf("NOTE \"> [!NOTE]\""), shown("> [!NOTE]\n\nafter"))
    }

    @Test
    fun spacesAfterTheMarkerAndAFewBeforeItAreAllowed() {
        assertEquals(1, alerts("> [!NOTE]  \n> text").size)
        assertEquals(1, alerts("> [!NOTE]\t\n> text").size)
        assertEquals(1, alerts(">    [!NOTE]\n> text").size, "three more spaces are still a paragraph")
        assertEquals(1, alerts(">\t[!NOTE]\n> text").size)
    }

    @Test
    fun anAlertCoversEveryLineOfItsQuote() {
        val source = "> [!WARNING]\n>\n> Text.\n> - item\n> ## Head\n\nafter\n"
        assertEquals(listOf("WARNING \"> [!WARNING]\\n>\\n> Text.\\n> - item\\n> Head\""), shown(source))
    }

    @Test
    fun anEmptyLineEndsAnAlert() {
        assertEquals(
            listOf("NOTE \"> [!NOTE]\\n> one\"", "TIP \"> [!TIP]\\n> three\""),
            shown("> [!NOTE]\n> one\n\n> two\n\n> [!TIP]\n> three\n"),
        )
    }

    // ---- what is none ----------------------------------------------------------------------

    @Test
    fun anUnknownNameOrTextAfterTheMarkerIsAPlainQuote() {
        assertEquals(emptyList(), alerts("> [!BOGUS]\n> not an alert"))
        assertEquals(emptyList(), alerts("> [!NOTE] with a title\n> not an alert"))
        assertEquals(emptyList(), alerts("> [!NOTE]x\n> text"))
        assertEquals(emptyList(), alerts("> [!]\n> text"))
        assertEquals(emptyList(), alerts("> [!NOTE\n> text"))
        assertEquals(emptyList(), alerts("> [NOTE]\n> text"))
        assertEquals(emptyList(), alerts("> [!NO TE]\n> text"))
    }

    @Test
    fun theMarkerHasToBeOnTheFirstLineOfTheQuote() {
        assertEquals(emptyList(), alerts("> text\n> [!NOTE]\n> more"))
        assertEquals(emptyList(), alerts(">\n> [!NOTE]\n> more"))
    }

    @Test
    fun aLineAboveThatBelongsToTheSameQuoteCounts() {
        assertEquals(emptyList(), alerts(">no space\n> [!NOTE]\n> text"), "a quote line the editor does not draw")
        assertEquals(emptyList(), alerts(" > indented\n> [!NOTE]\n> text"))
        assertEquals(emptyList(), alerts("> one\ngoes on\n> [!NOTE]\n> text"), "a paragraph that goes on without its >")
    }

    @Test
    fun aQuoteRightUnderAParagraphStartsThere() {
        assertEquals(listOf("NOTE \"> [!NOTE]\\n> text\""), shown("a paragraph\n> [!NOTE]\n> text"))
        assertEquals(listOf("NOTE \"> [!NOTE]\\n> text\""), shown("> one\n\nanother\n> [!NOTE]\n> text"))
    }

    @Test
    fun aQuoteInAQuoteOrInAListIsNoAlert() {
        assertEquals(emptyList(), alerts("> > [!NOTE]\n> > nested"))
        assertEquals(emptyList(), alerts("- > [!TIP]\n  > in a list"))
        assertEquals(emptyList(), alerts("> - [!NOTE]\n> text"))
    }

    @Test
    fun aQuoteTheEditorDoesNotDrawIsNoAlert() {
        assertEquals(emptyList(), alerts(">[!WARNING]\n>no space"))
        assertEquals(emptyList(), alerts(">     [!NOTE]\n> text"), "four more spaces are code")
    }

    @Test
    fun aMarkerThatTheFileWritesOtherwiseIsNoAlert() {
        assertEquals(emptyList(), alerts("> [!NOTE\\]\n> text"), "an escaped bracket")
        assertEquals(emptyList(), alerts("> \\[!NOTE]\n> text"))
        assertEquals(emptyList(), alerts("> **[!NOTE]**\n> text"), "bold")
        assertEquals(emptyList(), alerts("> [!NO*TE*]\n> text"), "partly italic")
        assertEquals(emptyList(), alerts("> # [!NOTE]\n> text"), "a heading")
        assertEquals(emptyList(), alerts("```\n> [!NOTE]\n> text\n```\n"), "code")
        assertEquals(emptyList(), alerts("%%\n> [!NOTE]\n> text\n%%\n"), "a comment")
    }

    @Test
    fun textWithNoMarkerCostsOneLook() {
        assertTrue(Alerts.mayHoldOne("> [!NOTE]"))
        assertEquals(false, Alerts.mayHoldOne("> a quote\n> [NOTE] !"))
        assertEquals(emptyList(), alerts("> a quote\n> of two lines\n"))
        assertEquals(emptyList(), alerts("no quote but [!NOTE]\n"))
        assertEquals(emptyList(), alerts(""))
    }

    // ---- saving ----------------------------------------------------------------------------

    @Test
    fun alertsAreSavedAsTheyAre() {
        val sources = listOf(
            "> [!NOTE]\n> Useful information.\n",
            "> [!tip]  \n> lower case, spaces after\n",
            "> [!IMPORTANT]\n>\n> A paragraph.\n>\n> - an item\n> - [ ] a task\n> ## A heading\n",
            "> [!WARNING]\n> one\n\n> [!CAUTION]\n> two\n\n> plain\n",
            "> [!NOTE]",
            "text\n> [!NOTE]\n> right under a paragraph\n",
            "> [!BOGUS]\n> not an alert\n",
            "> [!NOTE] title\n> not an alert\n",
            "> > [!NOTE]\n> > nested\n",
            "- > [!NOTE]\n  > in a list\n",
        )
        for (source in sources) {
            assertNull(EditorRules.checkScript(source, emptyList()), source)
            assertEquals(source, HyphenTextState(source).toMarkdown(), source)
        }
    }

    // ---- editing ---------------------------------------------------------------------------

    @Test
    fun typingTheMarkerMakesAnAlert() {
        val keys = "> [!NOTE]".mapIndexed { at, key -> "insert $at ${EditScript.quote(key.toString())}" }
        val state = edited("", *keys.toTypedArray())
        assertEquals("> [!NOTE]", state.toMarkdown())
        assertEquals(listOf(AlertRange(AlertType.Note, 0, 9, 2, 9)), state.alerts)

        val unfinished = edited("", *keys.dropLast(1).toTypedArray())
        assertEquals(emptyList(), unfinished.alerts, "not before the bracket closes")
    }

    @Test
    fun enterAfterTheMarkerGoesOnInTheAlert() {
        val state = edited("> [!TIP]", "enter 8", "insert 11 \"a\"", "insert 12 \"b\"")
        assertEquals("> [!TIP]\n> ab", state.toMarkdown())
        assertEquals(listOf(AlertRange(AlertType.Tip, 0, 13, 2, 8)), state.alerts)
    }

    @Test
    fun textTypedInAnAlertGrowsIt() {
        val state = edited("> [!NOTE]\n> text\n\nafter\n", "insert 16 \"s\"", "insert 17 \"!\"")
        assertEquals("> [!NOTE]\n> texts!\n\nafter\n", state.toMarkdown())
        assertEquals(18, state.alerts.single().end)
    }

    @Test
    fun changingTheMarkerEndsTheAlert() {
        assertEquals(emptyList(), edited("> [!NOTE]\n> text\n", "backspace 9").alerts, "the bracket deleted")
        assertEquals(emptyList(), edited("> [!NOTE]\n> text\n", "insert 9 \"x\"").alerts, "text after it")
        assertEquals(emptyList(), edited("> [!NOTE]\n> text\n", "insert 6 \"X\"").alerts, "no name of an alert")
        assertEquals(AlertType.Tip, edited("> [!NOTE]\n> text\n", "replace 4 8 \"TIP\"").alerts.single().type)
    }

    @Test
    fun aLineTypedAboveTheMarkerEndsTheAlert() {
        val state = edited("> [!NOTE]\n> text\n", "insert 0 \"> first\\n\"")
        assertEquals("> first\n> [!NOTE]\n> text\n", state.toMarkdown())
        assertEquals(emptyList(), state.alerts)
    }

    @Test
    fun takingTheQuoteOffTheMarkerLineEndsTheAlert() {
        val state = edited("> [!NOTE]\n> text\n", "style 0 0 Blockquote")
        assertEquals("[!NOTE]\n> text\n", state.toMarkdown())
        assertEquals(emptyList(), state.alerts)
    }

    @Test
    fun aStyleOnTheMarkerIsRefusedAndTheAlertStays() {
        val state = edited("> [!NOTE]\n> text\n", "style 3 7 Bold")
        assertEquals("> [!NOTE]\n> text\n", state.toMarkdown())
        assertEquals(1, state.alerts.size)
    }

    @Test
    fun undoBringsAnAlertBack() {
        val state = edited("> [!NOTE]\n> text\n", "backspace 9", "undo")
        assertEquals("> [!NOTE]\n> text\n", state.toMarkdown())
        assertEquals(listOf(AlertRange(AlertType.Note, 0, 16, 2, 9)), state.alerts)
    }

    // ---- room for the icon -----------------------------------------------------------------

    @Test
    fun theFirstLineOfAnAlertKeepsRoomForItsIcon() {
        val state = HyphenTextState("> [!NOTE]\n> text\n\n> plain\n")
        val plain = VisualTransform.buildEdits(state.text, state.spans)
        val withIcons = VisualTransform.buildEdits(state.text, state.spans, iconAlerts = state.alerts)
        assertEquals(listOf("\u200B", "\u200B", "\u200B"), plain.map { it.replacement })
        assertEquals(listOf(VisualTransform.ALERT_ICON_SLOT, "\u200B", "\u200B"), withIcons.map { it.replacement })
        assertEquals(plain.map { it.start to it.end }, withIcons.map { it.start to it.end })

        // A place in the text is the same place on screen either way.
        val plainIndex = VisualTransform.VisualOffsetIndex(plain)
        val iconIndex = VisualTransform.VisualOffsetIndex(withIcons)
        for (offset in 0..state.text.length) assertEquals(plainIndex.toVisual(offset), iconIndex.toVisual(offset))
    }

    @Test
    fun theCacheKeepsTheAlertsAndWorksThemOutOnce() {
        val state = HyphenTextState("> [!CAUTION]\n> text\n")
        val cache = VisualEditCache()
        cache.update(state.text, state.spans, state.spansVersion, null, alertIcons = true)
        assertEquals(state.alerts, cache.alerts)
        assertEquals(VisualTransform.ALERT_ICON_SLOT, cache.edits.first().replacement)
        cache.update(state.text, state.spans, state.spansVersion, null, alertIcons = true)
        assertEquals(1, cache.builds)

        cache.update(state.text, state.spans, state.spansVersion, null, alertIcons = false)
        assertEquals(2, cache.builds, "with icons switched off the first line is shown as any quote line")
        assertEquals("\u200B", cache.edits.first().replacement)
        assertEquals(state.alerts, cache.alerts)
    }
}
