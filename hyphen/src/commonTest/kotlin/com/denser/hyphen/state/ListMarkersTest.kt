package com.denser.hyphen.state

import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.testing.Edit
import com.denser.hyphen.testing.EditScript
import com.denser.hyphen.testing.EditorDriver
import com.denser.hyphen.testing.StyleName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The list markers of GitHub Markdown: `-`, `*` and `+` bullets, numbers with `.` or `)`,
 * and a checkbox after any of them with one to four spaces in between. An item keeps the
 * marker it was written with through every key that does not ask for another one.
 */
class ListMarkersTest {

    private fun prefix(line: String) = BlockStyleManager.listPrefix(line)

    /** Opens [source], runs [script], and returns what would be saved. */
    private fun saved(source: String, vararg script: String): String {
        val state = HyphenTextState(source)
        val driver = EditorDriver(state)
        for (line in script) driver.apply(EditScript.decode(line))
        return state.toMarkdown()
    }

    private fun styles(source: String): List<String> =
        HyphenTextState(source).spans
            .filter { it.style !is MarkupStyle.Escaped }
            .sortedBy { it.start }
            .map { "${it.style}@${it.start}..${it.end}" }

    // ---- reading a prefix -----------------------------------------------------------

    @Test
    fun everyBulletIsABullet() {
        for (bullet in listOf("-", "*", "+", "•")) {
            val item = assertNotNull(prefix("$bullet one"), bullet)
            assertFalse(item.ordered, bullet)
            assertFalse(item.hasCheckbox, bullet)
            assertEquals(1, item.markerLength, bullet)
            assertEquals(2, item.length, bullet)
            assertEquals(2, item.markerPrefixLength, bullet)
        }
    }

    @Test
    fun aNumberEndsInADotOrABracket() {
        for (marker in listOf("1.", "1)", "12.", "007)")) {
            val item = assertNotNull(prefix("$marker one"), marker)
            assertTrue(item.ordered, marker)
            assertEquals(marker.length, item.markerLength, marker)
            assertEquals(marker.length + 1, item.length, marker)
        }
    }

    @Test
    fun aMarkerNeedsASpaceAfterIt() {
        for (line in listOf("-one", "+", "1.one", "1)", "1", "1 one", ".", ") one", "", "one", "-\u00A0one", "1.\tone")) {
            assertNull(prefix(line), "\"$line\"")
        }
    }

    @Test
    fun aCheckboxFollowsAnyMarker() {
        for (marker in listOf("-", "*", "+", "1.", "23)")) {
            val open = assertNotNull(prefix("$marker [ ] one"), marker)
            assertTrue(open.hasCheckbox, marker)
            assertFalse(open.checked, marker)
            assertEquals(marker.length + 1, open.boxStart, marker)
            assertEquals(marker.length + 5, open.length, marker)
            assertEquals(marker.length + 1, open.markerPrefixLength, marker)

            assertTrue(assertNotNull(prefix("$marker [x] one")).checked, marker)
            assertTrue(assertNotNull(prefix("$marker [X] one")).checked, marker)
        }
    }

    @Test
    fun aCheckboxMayStandUpToFourSpacesAfterTheMarker() {
        for (spaces in 1..4) {
            val item = assertNotNull(prefix("-" + " ".repeat(spaces) + "[x] one"))
            assertTrue(item.hasCheckbox, "$spaces spaces")
            assertEquals(1 + spaces, item.boxStart)
            assertEquals(1 + spaces + 4, item.length)
        }
        // Five spaces after the marker start an indented code block inside the item.
        assertFalse(assertNotNull(prefix("-     [x] one")).hasCheckbox)
    }

    @Test
    fun bracketsThatAreNoCheckboxLeaveAPlainItem() {
        for (line in listOf("- [] one", "- [y] one", "- [x]one", "- [x]", "- [ x] one", "- [xx] one", "- (x) one", "- x] one", "• [ ] one")) {
            val item = assertNotNull(prefix(line), line)
            assertFalse(item.hasCheckbox, line)
            assertEquals(2, item.length, line)
        }
    }

    @Test
    fun aPrefixIsReadInsideALongerText() {
        val text = "intro\n  3) [x] three\nmore"
        val item = assertNotNull(BlockStyleManager.listPrefix(text, 8, 20))
        assertTrue(item.ordered)
        assertTrue(item.checked)
        assertEquals(2, item.markerLength)
        assertEquals(3, item.boxStart)
        assertEquals(7, item.length)
        // The end given is a limit: a prefix cut short by it is not read past it.
        assertFalse(assertNotNull(BlockStyleManager.listPrefix(text, 8, 13)).hasCheckbox)
        assertNull(BlockStyleManager.listPrefix(text, 8, 10))
        assertNull(BlockStyleManager.listPrefix(text, 8, 8))
    }

    @Test
    fun theMatchersAnswerForEachKindOfItem() {
        assertEquals(2, BlockStyleManager.matchBulletPrefixLength("+ one"))
        assertEquals(0, BlockStyleManager.matchBulletPrefixLength("1) one"))
        assertEquals(3, BlockStyleManager.matchOrderedPrefixLength("1) one"))
        assertEquals(4, BlockStyleManager.matchOrderedPrefixLength("12. one"))
        assertEquals(0, BlockStyleManager.matchOrderedPrefixLength("+ one"))
        assertEquals(6, BlockStyleManager.matchCheckboxUncheckedPrefixLength("+ [ ] one"))
        assertEquals(0, BlockStyleManager.matchCheckboxCheckedPrefixLength("+ [ ] one"))
        assertEquals(7, BlockStyleManager.matchCheckboxCheckedPrefixLength("1. [x] one"))
        assertEquals(0, BlockStyleManager.matchCheckboxUncheckedPrefixLength("1. [x] one"))
        assertEquals(8, BlockStyleManager.matchCheckboxCheckedPrefixLength("-   [X] one"))
        // A task item is also an item of its list: the marker is found without its box.
        assertEquals(2, BlockStyleManager.matchBulletPrefixLength("+ [ ] one"))
        assertEquals(3, BlockStyleManager.matchOrderedPrefixLength("1. [x] one"))
    }

    @Test
    fun theCheckboxIsDrawnAfterANumberAndInPlaceOfABullet() {
        val text = "- [ ] a\n1. [x] b\n  12) [ ] c\nplain"
        // A bullet is hidden with its checkbox.
        assertEquals(0, BlockStyleManager.checkboxSlotStart(text, 0, 7))
        assertEquals(6, BlockStyleManager.checkboxPrefixEnd(text, 0, 7))
        // A number stays, and the checkbox stands after it.
        assertEquals(11, BlockStyleManager.checkboxSlotStart(text, 8, 16))
        assertEquals(15, BlockStyleManager.checkboxPrefixEnd(text, 8, 16))
        assertEquals(23, BlockStyleManager.checkboxSlotStart(text, 19, 28))
        assertEquals(27, BlockStyleManager.checkboxPrefixEnd(text, 19, 28))
        // A span that runs past its line is read to the end of the line only.
        assertEquals(6, BlockStyleManager.checkboxPrefixEnd(text, 0, text.length))
        // No task item: nothing to hide.
        assertEquals(29, BlockStyleManager.checkboxSlotStart(text, 29, 34))
        assertEquals(29, BlockStyleManager.checkboxPrefixEnd(text, 29, 34))
        assertEquals(34, BlockStyleManager.checkboxPrefixEnd(text, 34, 34))
    }

    // ---- opening a file -------------------------------------------------------------

    @Test
    fun plusBulletsAndBracketNumbersAreLists() {
        assertEquals(listOf("BulletList@0..5", "BulletList@6..11"), styles("+ one\n+ two\n"))
        assertEquals(listOf("OrderedList@0..6", "OrderedList@7..13"), styles("1) one\n2) two\n"))
    }

    @Test
    fun taskItemsAreReadOnAnyMarkerAndSpacing() {
        assertEquals(
            listOf("CheckboxUnchecked@0..9", "CheckboxChecked@10..19"),
            styles("+ [ ] one\n+ [x] two\n"),
        )
        assertEquals(
            listOf("CheckboxUnchecked@0..10", "CheckboxChecked@11..21"),
            styles("1. [ ] one\n2) [x] two\n"),
        )
        assertEquals(
            listOf("CheckboxChecked@0..10", "CheckboxUnchecked@11..24"),
            styles("-  [x] two\n-   [ ] three\n"),
        )
    }

    // ---- the checkbox key -----------------------------------------------------------

    @Test
    fun aCheckboxIsTickedWithoutTouchingItsMarkerOrSpacing() {
        assertEquals("+ [x] one\n", saved("+ [ ] one\n", "checkbox 3"))
        assertEquals("1. [ ] one\n2. [x] two\n", saved("1. [x] one\n2. [x] two\n", "checkbox 0"))
        assertEquals("7) [x] one\n", saved("7) [ ] one\n", "checkbox 9"))
        assertEquals("-   [ ] one\n", saved("-   [x] one\n", "checkbox 2"))
        assertEquals("  * [x] one\n", saved("  * [ ] one\n", "checkbox 1"))
    }

    @Test
    fun theCheckboxKeyLeavesTextThatOnlyReadsLikeATaskItem() {
        // The bracket is inside an italic run: the file has `_[x]`, which is no checkbox.
        assertEquals("9. _[x] one_\n", saved("9. _[x] one_\n", "checkbox 4"))
        assertEquals("- _[x] one_\n", saved("- _[x] one_\n", "checkbox 3"))
        // A line of code.
        assertEquals("```\n- [x] code\n```\n", saved("```\n- [x] code\n```\n", "checkbox 6"))
        // A plain item and a paragraph.
        assertEquals("- one\n", saved("- one\n", "checkbox 2"))
        assertEquals("[x] one\n", saved("[x] one\n", "checkbox 2"))
    }

    @Test
    fun theCheckboxKeyTicksEveryTaskItemInTheSelectionAndOnlyThose() {
        val state = HyphenTextState("- [ ] one\ntext\n1. [ ] two\n")
        val driver = EditorDriver(state)
        driver.apply(Edit.Select(0, state.textFieldState.text.length))
        state.toggleCheckbox()
        assertEquals("- [x] one\ntext\n1. [x] two\n", state.toMarkdown())
    }

    // ---- Enter and Backspace --------------------------------------------------------

    @Test
    fun enterContinuesAListWithItsOwnMarker() {
        assertEquals("+ one\n+ x\n", saved("+ one\n", "enter 5", "insert 8 \"x\""))
        assertEquals("* one\n* x\n", saved("* one\n", "enter 5", "insert 8 \"x\""))
        assertEquals("3) one\n4) x\n", saved("3) one\n", "enter 6", "insert 10 \"x\""))
        assertEquals("9. one\n10. x\n", saved("9. one\n", "enter 6", "insert 11 \"x\""))
    }

    @Test
    fun enterAfterATaskItemStartsAnOpenOneOnTheSameMarker() {
        assertEquals("+ [x] one\n+ [ ] x\n", saved("+ [x] one\n", "enter 9", "insert 16 \"x\""))
        assertEquals("* [ ] one\n* [ ] x\n", saved("* [ ] one\n", "enter 9", "insert 16 \"x\""))
        assertEquals("- [x] one\n- [ ] x\n", saved("- [x] one\n", "enter 9", "insert 16 \"x\""))
        assertEquals("1. [x] one\n2. [ ] x\n", saved("1. [x] one\n", "enter 10", "insert 18 \"x\""))
        assertEquals("4) [ ] one\n5) [ ] x\n", saved("4) [ ] one\n", "enter 10", "insert 18 \"x\""))
    }

    @Test
    fun enterOnAnEmptyItemEndsTheList() {
        assertEquals("+ one\n\n", saved("+ one\n+ \n", "enter 8"))
        assertEquals("1) one\n\n", saved("1) one\n2) \n", "enter 10"))
        assertEquals("1. [ ] one\n\n", saved("1. [ ] one\n2. [ ] \n", "enter 18"))
        assertEquals("+ [ ] one\n\n", saved("+ [ ] one\n+ [ ] \n", "enter 16"))
    }

    @Test
    fun backspaceAfterACheckboxTakesTheCheckbox() {
        // With a bullet the item becomes a paragraph, as it always did.
        assertEquals("one\n", saved("- [ ] one\n", "backspace 6"))
        assertEquals("one\n", saved("+ [x] one\n", "backspace 6"))
        assertEquals("one\n", saved("-   [ ] one\n", "backspace 8"))
        // With a number the item stays a numbered item.
        assertEquals("1. one\n", saved("1. [ ] one\n", "backspace 7"))
        assertEquals("12) one\n", saved("12) [x] one\n", "backspace 8"))
    }

    @Test
    fun backspaceElsewhereInATaskItemDeletesOneCharacter() {
        assertEquals("- [ ] ne\n", saved("- [ ] one\n", "backspace 7"))
        assertEquals("1. [ ] oe\n", saved("1. [ ] one\n", "backspace 9"))
    }

    // ---- changing the kind of an item -----------------------------------------------

    @Test
    fun anItemKeepsTheBulletOfItsListWhenItsKindChanges() {
        // Another bullet would start a second list in the file.
        assertEquals("* one\n* two\n* three\n", saved("* one\n* [ ] two\n* three\n", "style 8 8 BulletList"))
        assertEquals("+ one\n+ [ ] two\n", saved("+ one\n+ two\n", "style 8 8 Checkbox"))
        assertEquals("* [ ] one\n", saved("* one\n", "style 2 2 Checkbox"))
        // A dash is what the editor writes itself.
        assertEquals("- [ ] one\n", saved("- one\n", "style 2 2 Checkbox"))
        assertEquals("- one\n", saved("- [x] one\n", "style 2 2 BulletList"))
        assertEquals("- [ ] one\n", saved("one\n", "style 1 1 Checkbox"))
    }

    @Test
    fun takingTheCheckboxOffANumberedItemLeavesItsNumber() {
        assertEquals("1. one\n", saved("1. [ ] one\n", "style 0 0 Checkbox"))
        assertEquals("3) one\n", saved("3) [x] one\n", "style 0 0 Checkbox"))
        // Off a bullet it goes with the bullet, as it always did.
        assertEquals("one\n", saved("- [ ] one\n", "style 0 0 Checkbox"))
    }

    @Test
    fun aNumberedTaskItemBecomesAParagraphOrABullet() {
        assertEquals("one\n", saved("1. [ ] one\n", "style 0 0 OrderedList"))
        assertEquals("- one\n", saved("1. [ ] one\n", "style 0 0 BulletList"))
        // A quote goes around the item, which keeps its number and its checkbox.
        assertEquals("> 1. [ ] one\n", saved("1. [ ] one\n", "style 0 0 Blockquote"))
    }

    @Test
    fun aLineThatJoinsANumberedListIsWrittenLikeItsNeighbours() {
        assertEquals("1) one\n2) two\n3) three\n", saved("1) one\ntwo\n3) three\n", "style 7 7 OrderedList"))
        assertEquals("1) one\n2) two\n", saved("1) one\ntwo\n", "style 7 7 OrderedList"))
        // A list keeps the number it started with when a line joins it at the top.
        assertEquals("2) one\n3) two\n", saved("one\n2) two\n", "style 0 0 OrderedList"))
        assertEquals("1. one\n2. two\n", saved("1. one\ntwo\n", "style 7 7 OrderedList"))
        // No neighbour, or one that is no numbered item: a dot.
        assertEquals("1. one\n", saved("one\n", "style 0 0 OrderedList"))
        assertEquals("- one\n1. two\n", saved("- one\ntwo\n", "style 6 6 OrderedList"))
        // A neighbour of another indent is another list.
        assertEquals("1. one\n   2) deep\n", saved("one\n   2) deep\n", "style 0 0 OrderedList"))
    }

    @Test
    fun numbersWithAnotherDelimiterAreAListOfTheirOwn() {
        // `1.` and `5)` are two lists in the file: numbering the first leaves the second.
        assertEquals("1. one\n2. two\n5) five\n6) six\n", saved("1. one\ntwo\n5) five\n6) six\n", "style 7 7 OrderedList"))
        assertEquals("4) four\n5) five\n6) six\n", saved("4) four\n5) five\nsix\n", "style 16 16 OrderedList"))
    }

    @Test
    fun takingTheNumberOffTheFirstItemLeavesTheRestOfABracketList() {
        assertEquals("one\n2) two\n", saved("1) one\n2) two\n", "style 0 0 OrderedList"))
    }

    @Test
    fun theStyleNamesUsedAboveAreTheOnesTheDriverKnows() {
        assertEquals(MarkupStyle.CheckboxUnchecked, StyleName.Checkbox.style)
    }
}
