package com.denser.hyphen.state

import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.testing.EditScript
import com.denser.hyphen.testing.EditorDriver
import com.denser.hyphen.testing.SectionModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * One kind of list item turned into another: a task item into a bullet, a number into a
 * bullet, a bullet into a task item. The marker changes, the text of the item and its
 * styles do not, and it makes no difference where in the note the item stands.
 */
class ListToggleTest {

    private class Result(val text: String, val saved: String, val styles: List<String>)

    /** Opens [source], runs [script], and returns what is shown and what would be saved. */
    private fun after(source: String, vararg script: String): Result {
        val state = HyphenTextState(source)
        val driver = EditorDriver(state)
        for (line in script) driver.apply(EditScript.decode(line))
        assertEquals(SaveCheck.Matches, state.checkSave(), "the note reads back as it is shown")
        val styles = state.spans
            .filter { it.style !is MarkupStyle.Escaped }
            .sortedWith(compareBy({ it.start }, { it.end }, { it.style.toString() }))
            .map { "${it.style}@${it.start}..${it.end}" }
        return Result(state.text, state.toMarkdown(), styles)
    }

    /** The same item on the first line of a note and below other text: [above] is put before it. */
    private fun everywhere(check: (above: String, at: Int) -> Unit) {
        check("", 0)
        check("x\n\n", 3)
        check("~~~\ncode\n~~~\n\n", 14)
    }

    // ---- a task item becomes a bullet -----------------------------------------------

    @Test
    fun aTaskItemTurnedIntoABulletKeepsItsTextAndStyles() = everywhere { above, at ->
        val result = after("$above- [x] **done** now", "style ${at + 8} ${at + 8} BulletList")
        assertEquals("$above- done now", result.text)
        assertEquals("$above- **done** now", result.saved)
        assertEquals(true, "BulletList@$at..${at + 10}" in result.styles, result.styles.toString())
        assertEquals(true, "Bold@${at + 2}..${at + 6}" in result.styles, result.styles.toString())
    }

    @Test
    fun aTaskItemWhoseTextIsStyledFromItsFirstCharacterKeepsThatStyleOffTheMarker() = everywhere { above, at ->
        val result = after("$above+ [ ] **all bold**", "style ${at + 8} ${at + 8} BulletList")
        assertEquals("$above+ all bold", result.text)
        assertEquals("$above+ **all bold**", result.saved)
        assertEquals(true, "Bold@${at + 2}..${at + 10}" in result.styles, result.styles.toString())
        assertEquals(true, "BulletList@$at..${at + 10}" in result.styles, result.styles.toString())
    }

    @Test
    fun aTaskItemTurnedIntoANumberKeepsItsTextAndStyles() = everywhere { above, at ->
        val result = after("$above- [ ] **b** c", "style ${at + 7} ${at + 7} OrderedList")
        assertEquals("${above}1. b c", result.text)
        assertEquals("${above}1. **b** c", result.saved)
        assertEquals(true, "Bold@${at + 3}..${at + 4}" in result.styles, result.styles.toString())
    }

    // ---- a number becomes a bullet --------------------------------------------------

    @Test
    fun aNumberTurnedIntoABulletKeepsItsTextAndStyles() = everywhere { above, at ->
        val result = after("${above}10. **b** c", "style ${at + 5} ${at + 5} BulletList")
        assertEquals("$above- b c", result.text)
        assertEquals("$above- **b** c", result.saved)
        assertEquals(true, "BulletList@$at..${at + 5}" in result.styles, result.styles.toString())
        assertEquals(true, "Bold@${at + 2}..${at + 3}" in result.styles, result.styles.toString())
    }

    // ---- text that reads like a checkbox and is none --------------------------------

    @Test
    fun bracketsInsideAStyleAreTextAndStayWhenTheBulletIsTakenOff() = everywhere { above, at ->
        // `+ **[x] alpha**` is a bullet whose bold text starts with "[x]": no task item.
        val result = after("$above+ **[x] _alpha_ alpha**", "style ${at + 10} ${at + 10} BulletList")
        assertEquals("$above[x] alpha alpha", result.text)
        assertEquals("$above**[x] _alpha_ alpha**", result.saved)
        assertEquals(true, result.styles.none { it.startsWith("BulletList") }, result.styles.toString())
    }

    @Test
    fun bracketsInsideAStyleStayWhenTheItemGetsACheckbox() = everywhere { above, at ->
        val result = after("$above+ **[x] alpha**", "style ${at + 10} ${at + 10} Checkbox")
        assertEquals("$above+ [ ] [x] alpha", result.text)
        assertEquals("$above+ [ ] **[x] alpha**", result.saved)
        assertEquals(true, "CheckboxUnchecked@$at..${at + 15}" in result.styles, result.styles.toString())
    }

    @Test
    fun bracketsInsideAStyleStayWhenTheItemGetsANumber() = everywhere { above, at ->
        val result = after("$above+ **[x] alpha**", "style ${at + 10} ${at + 10} OrderedList")
        assertEquals("${above}1. [x] alpha", result.text)
        assertEquals("${above}1. **[x] alpha**", result.saved)
    }

    // ---- the note in sections -------------------------------------------------------

    @Test
    fun theItemChangesTheSameWayInANoteHeldInSections() {
        // Found by the fuzz target for notes in sections: the item lost its list below
        // other text and kept it as the first line of a section.
        val source = "~~~\n~ ~\n~~~\n\n\ud83d\ude00 alpha\n---\n\n+ **[x] _alpha_ alpha**\n\n~~~\nhttps://example.com/a_b\n~~~"
        val script = listOf("enter 55", "style 353 288 BulletList").map(EditScript::decode)
        assertNull(SectionModel.firstDifference(source, script, sectionSize = 1))
        for (task in listOf("- [x] **done** now", "+ [ ] **all bold**", "10. **b** c")) {
            val note = "x\n\n$task\n\ny"
            assertNull(SectionModel.firstDifference(note, listOf(EditScript.decode("style 8 8 BulletList")), sectionSize = 1), task)
        }
    }
}
