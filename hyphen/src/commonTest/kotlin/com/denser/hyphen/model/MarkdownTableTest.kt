package com.denser.hyphen.model

import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.ui.interaction.PassthroughKind
import com.denser.hyphen.ui.interaction.classifyPassthrough
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A GFM table taken apart into its cells. The editor keeps the table itself as source. */
class MarkdownTableTest {

    private fun table(source: String): MarkdownTable = assertNotNull(MarkdownTable.parse(source), source)

    private fun List<TableCell>.texts(): List<String> = map { it.source }

    @Test
    fun aTableHasAHeaderAlignmentsAndRows() {
        val table = table("| Name | Value |\n| --- | --- |\n| one | 1 |\n| two | 2 |")
        assertEquals(2, table.columnCount)
        assertEquals(listOf(TableAlignment.None, TableAlignment.None), table.alignments)
        assertEquals(listOf("Name", "Value"), table.header.texts())
        assertEquals(listOf(listOf("one", "1"), listOf("two", "2")), table.rows.map { it.texts() })
    }

    @Test
    fun colonsInTheRowOfDashesAlignTheColumns() {
        val table = table("| L | C | R | N |\n| :--- | :---: | ---: | - |\n| a | b | c | d |")
        assertEquals(
            listOf(TableAlignment.Left, TableAlignment.Center, TableAlignment.Right, TableAlignment.None),
            table.alignments,
        )
        assertEquals(listOf(TableAlignment.Left), table("a|\n:-|").alignments)
        assertEquals(listOf(TableAlignment.Right), table("a|\n-:|").alignments)
    }

    @Test
    fun theOuterPipesAreOptional() {
        val table = table("Name | Value\n--- | ---\none | 1\ntwo | 2")
        assertEquals(listOf("Name", "Value"), table.header.texts())
        assertEquals(listOf(listOf("one", "1"), listOf("two", "2")), table.rows.map { it.texts() })
        assertEquals(listOf("a", "b"), table("|a|b\n|-|-\n").header.texts(), "only the first one")
        assertEquals(listOf("a", "b"), table("a|b|\n-|-|\n").header.texts(), "only the last one")
    }

    @Test
    fun aPipeAfterABackslashIsTextOfItsCell() {
        val table = table("| Expression | Meaning |\n| --- | --- |\n| a \\| b | or |\n| `x \\| y` | in code |")
        assertEquals(listOf("a | b", "or"), table.rows[0].texts())
        assertEquals(listOf("`x | y`", "in code"), table.rows[1].texts())
        assertEquals(listOf("a \\\\", "b"), table("h|i\n-|-\na \\\\|b").rows[0].texts(), "a backslash after a backslash is text")
        assertEquals(listOf("a", "b|"), table("h|i\n-|-\na|b\\|").rows[0].texts(), "an escaped pipe closes no row")
    }

    @Test
    fun aShortRowIsFilledUpAndALongOneIsCutOff() {
        val table = table("| a | b | c |\n| --- | --- | --- |\n| only one |\n| one | two | three | four |")
        assertEquals(listOf("only one", "", ""), table.rows[0].texts())
        assertEquals(listOf("one", "two", "three"), table.rows[1].texts())
        val filled = table.rows[0][1]
        assertEquals(filled.start, filled.end, "a cell the row does not have covers nothing")
    }

    @Test
    fun cellsKnowWhereTheyStandInTheSource() {
        val source = "|  Name  | V |\n| --- | --- |\n| **bold** |   |\n"
        val table = table(source)
        for (cell in table.header + table.rows.flatten()) {
            assertEquals(cell.source, source.substring(cell.start, cell.end))
        }
        assertEquals("Name", table.header[0].source)
        assertEquals("**bold**", table.rows[0][0].source, "the Markdown of a cell is left as it is")
        assertEquals("", table.rows[0][1].source)
    }

    @Test
    fun rowsAreFoundBySourceLine() {
        val table = table("a|b\n-|-\n1|2\n3|4")
        assertEquals(listOf("a", "b"), table.cellsOfLine(0)?.texts())
        assertNull(table.cellsOfLine(1), "the row of dashes has no cells to show")
        assertEquals(listOf("1", "2"), table.cellsOfLine(2)?.texts())
        assertEquals(listOf("3", "4"), table.cellsOfLine(3)?.texts())
        assertNull(table.cellsOfLine(4))
    }

    @Test
    fun aTableMayHaveNoRowsAndMayEndWithALineEnd() {
        assertEquals(0, table("a|b\n-|-").rows.size)
        assertEquals(0, table("a|b\n-|-\n").rows.size)
        assertEquals(1, table("a|b\n-|-\n1|2\n").rows.size)
        assertEquals(1, table("a|b\r\n-|-\r\n1|2\r\n").rows.size, "Windows line ends")
        assertEquals(listOf("1", "2"), table("a|b\r\n-|-\r\n1|2\r\n").rows[0].texts())
    }

    @Test
    fun withoutAMatchingRowOfDashesItIsNoTable() {
        assertNull(MarkdownTable.parse("| not | a table |\n| just | text |"))
        assertNull(MarkdownTable.parse("| a | b |\n| --- |\n| 1 | 2 |"), "the header has more cells than dashes")
        assertNull(MarkdownTable.parse("| a |\n| --- | --- |"), "and fewer")
        assertNull(MarkdownTable.parse("| a | b |"), "one line")
        assertNull(MarkdownTable.parse("| a | b |\n| -x- | --- |"))
        assertNull(MarkdownTable.parse("| a | b |\n| : | --- |"), "a colon and no dash")
        assertNull(MarkdownTable.parse("| a | b |\n|  | --- |"))
        assertNull(MarkdownTable.parse(""))
        assertNull(MarkdownTable.parse("a|b\n-|-\n1|2\n\nmore"), "text after an empty line")
    }

    @Test
    fun aRowOfDashesWithoutAPipeMakesNoTable() {
        // A line of dashes under a line of text makes that line a heading.
        assertNull(MarkdownTable.parse("Title\n---"))
        assertNull(MarkdownTable.parse("a | b\n---"))
        assertNull(MarkdownTable.parse("a\n:-"))
        assertNull(MarkdownTable.parse("---\n---"), "empty front matter")
        assertFalse(MarkdownTable.looksLikeOne("Title\n---"))
        assertFalse(MarkdownTable.looksLikeOne("Title\n:-:"))
        assertEquals(PassthroughKind.Other, classifyPassthrough("Title\n==="))
        assertEquals(listOf("a"), table("a\n-|").header.texts(), "one pipe is enough")
    }

    @Test
    fun aTableIsToldFromOtherSourceByItsSecondLine() {
        assertTrue(MarkdownTable.looksLikeOne("Name | Value\n--- | ---\none | 1"))
        assertTrue(MarkdownTable.looksLikeOne("| a |\n|:-:|"))
        assertFalse(MarkdownTable.looksLikeOne("| a | b |"))
        assertFalse(MarkdownTable.looksLikeOne("text\nmore text"))
        assertFalse(MarkdownTable.looksLikeOne("text\n| : |"), "no dash")
        assertFalse(MarkdownTable.looksLikeOne("[a]: /url\n\"title\""))
        assertEquals(PassthroughKind.Table, classifyPassthrough("Name | Value\n--- | ---\none | 1"))
        assertEquals(PassthroughKind.Table, classifyPassthrough("| a | b |\n| - | - |"))
    }

    @Test
    fun theEditorsTablesAreAllRead() {
        val sources = listOf(
            "| Left | Centre | Right |\n| :--- | :----: | ----: |\n| a | b | c |\n",
            "Name | Value\n--- | ---\none | 1\ntwo | 2\n",
            "| a | b | c |\n| --- | --- | --- |\n| only one |\n| one | two | three | four |\n",
            "| Expression | Meaning |\n| --- | --- |\n| a \\| b | or |\n| `x \\| y` | in code |\n",
            "| **bold** | *it* | `code` | [link](/u) |\n| --- | --- | --- | --- |\n| ~~s~~ | a | b | c |\n",
            "text before\n\n| a | b |\n| - | - |\n| 1 | 2 |\n\ntext after\n",
        )
        for (source in sources) {
            val state = HyphenTextState(source)
            val tables = state.spans.mapNotNull { (it.style as? MarkupStyle.Passthrough)?.rawMarkdown }
                .filter { classifyPassthrough(it) == PassthroughKind.Table }
            assertEquals(1, tables.size, source)
            assertNotNull(MarkdownTable.parse(tables.single()), source)
            assertEquals(source, state.toMarkdown(), source)
        }
    }
}
