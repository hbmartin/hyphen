package com.denser.hyphen.state

import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.testing.Edit
import com.denser.hyphen.testing.EditorDriver
import com.denser.hyphen.testing.StyleName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The ledger: a block nobody touched is saved from the file's own characters, and an edit
 * changes only the block it is in.
 */
class BlockLedgerTest {

    private fun plainLedger(vararg blocks: String): BlockLedger {
        val text = blocks.joinToString("")
        return BlockLedger.load(text, text, blockStarts = null, deletions = emptyList(), cleanText = text, spans = emptyList())
    }

    private fun shape(ledger: BlockLedger): String = ledger.blocks.joinToString(" ") { block ->
        when (block) {
            is KeptBlock -> "kept:${block.length}"
            is EditedBlock -> "edited:${block.length}"
        }
    }

    /** Writes with edited runs shown in brackets, so a test can see which parts were rewritten. */
    private fun write(ledger: BlockLedger, text: String, spans: List<MarkupStyleRange> = emptyList(), rewriteAll: Boolean = false) =
        ledger.write(text, spans, rewriteAll) { start, end -> "[" + text.substring(start, end) + "]" }

    // ---- reading a file ------------------------------------------------------------

    @Test
    fun aFileIsDividedAtItsTopLevelBlocks() {
        val state = HyphenTextState("# Title\n\npara one\nstill one\n\n- a\n- b\n\n```\ncode\n\nmore\n```\n\nlast")
        val ledger = BlockLedger.load(
            source = "ignored", normalized = "x", blockStarts = null, deletions = emptyList(), cleanText = "x", spans = emptyList(),
        )
        assertEquals("kept:1", shape(ledger))

        // Heading, paragraph, the whole list, the whole fence with its blank line, last line.
        val blocks = state.ledgerForTest().blocks
        assertEquals(
            listOf("Title\n\n", "para one\nstill one\n\n", "- a\n- b\n\n", "```\ncode\n\nmore\n```\n\n", "last"),
            blocks.map { (it as KeptBlock).clean },
        )
        assertEquals("# Title\n\n", (blocks[0] as KeptBlock).source)
    }

    @Test
    fun textWithoutMarkdownIsDividedAtBlankLines() {
        val ledger = plainLedger("one\n\n", "two\nstill two\n  \n", "three")
        assertEquals("kept:5 kept:17 kept:5", shape(ledger))
    }

    @Test
    fun aBlockKeepsTheStylesInsideItCountedFromItsStart() {
        val state = HyphenTextState("first\n\nsome **bold** here")
        val second = state.ledgerForTest().blocks[1] as KeptBlock
        assertEquals(listOf(MarkupStyleRange(MarkupStyle.Bold, 5, 9)), second.spans)
    }

    @Test
    fun emptyTextHasNoBlocks() {
        assertEquals("", shape(HyphenTextState("").ledgerForTest()))
        assertEquals("", HyphenTextState("").toMarkdown())
    }

    // ---- following the text --------------------------------------------------------

    @Test
    fun unchangedTextGivesTheSameLedger() {
        val ledger = plainLedger("one\n\n", "two")
        assertSame(ledger, ledger.synced("one\n\ntwo"))
    }

    @Test
    fun anEditMarksOnlyTheBlockItIsIn() {
        val ledger = plainLedger("one\n\n", "two\n\n", "three")
        assertEquals("kept:5 edited:6 kept:5", shape(ledger.synced("one\n\ntwoX\n\nthree")))
        assertEquals("edited:6 kept:5 kept:5", shape(ledger.synced("oneX\n\ntwo\n\nthree")))
        assertEquals("kept:5 kept:5 edited:6", shape(ledger.synced("one\n\ntwo\n\nthreeX")))
        assertEquals("kept:5 edited:4 kept:5", shape(ledger.synced("one\n\nto\n\nthree")))
    }

    @Test
    fun textAddedAtASeamBelongsToTheBlockThatFollows() {
        val ledger = plainLedger("one\n\n", "two\n\n", "three")
        assertEquals("kept:5 edited:6 kept:5", shape(ledger.synced("one\n\nXtwo\n\nthree")))
        assertEquals("edited:6 kept:5 kept:5", shape(ledger.synced("Xone\n\ntwo\n\nthree")))
    }

    @Test
    fun textAddedAtTheVeryEndBelongsToTheLastBlock() {
        val ledger = plainLedger("one\n\n", "two\n")
        assertEquals("kept:5 edited:5", shape(ledger.synced("one\n\ntwo\nX")))
    }

    @Test
    fun aChangeAcrossBlocksMarksThemAsOne() {
        val ledger = plainLedger("one\n\n", "two\n\n", "three\n\n", "four")
        // "e\n\ntwo\n\nth" replaced by "-".
        assertEquals("edited:8 kept:4", shape(ledger.synced("on-ree\n\nfour")))
    }

    @Test
    fun aDeletedBlockLeavesNoBlock() {
        val ledger = plainLedger("one\n\n", "two\n\n", "three")
        assertEquals("kept:5 kept:5", shape(ledger.synced("one\n\nthree")))
        assertEquals("", shape(ledger.synced("")))
    }

    @Test
    fun editedBlocksStayApart() {
        val ledger = plainLedger("one\n\n", "two\n\n", "three")
        val twice = ledger.synced("oneX\n\ntwo\n\nthree").synced("oneX\n\ntwoY\n\nthree")
        assertEquals("edited:6 edited:6 kept:5", shape(twice))
        // And an edited block stays edited when its text goes back.
        assertEquals("edited:5 edited:6 kept:5", shape(twice.synced("one\n\ntwoY\n\nthree")))
    }

    @Test
    fun textInAnEmptyLedgerIsEdited() {
        val ledger = BlockLedger.edited("")
        assertEquals("edited:3", shape(ledger.synced("abc")))
        assertEquals("edited:5", shape(BlockLedger.edited("ab").synced("abcde")))
    }

    // ---- writing -------------------------------------------------------------------

    @Test
    fun untouchedBlocksAreWrittenFromTheFile() {
        val ledger = plainLedger("one\n\n", "two\n\n", "three")
        assertEquals("one\n\ntwo\n\nthree", write(ledger, "one\n\ntwo\n\nthree"))
        val edited = ledger.synced("one\n\ntwoX\n\nthree")
        assertEquals("one\n\n[twoX\n\n]three", write(edited, "one\n\ntwoX\n\nthree"))
    }

    @Test
    fun everyBlockCanBeRewritten() {
        val ledger = plainLedger("one\n\n", "two\n\n", "three")
        assertEquals("[one\n\n][two\n\n][three]", write(ledger, "one\n\ntwo\n\nthree", rewriteAll = true))
    }

    @Test
    fun aBlockWhoseStylesChangedIsRewritten() {
        val ledger = plainLedger("one\n\n", "two\n\n", "three")
        val text = "one\n\ntwo\n\nthree"
        assertEquals(
            "one\n\n[two\n\n]three",
            write(ledger, text, listOf(MarkupStyleRange(MarkupStyle.Bold, 5, 8))),
        )
    }

    @Test
    fun blocksThatAStyleRunsAcrossAreWrittenAsOne() {
        val ledger = plainLedger("one\n\n", "two\n\n", "three")
        val text = "one\n\ntwo\n\nthree"
        assertEquals(
            "[one\n\ntwo\n\n]three",
            write(ledger, text, listOf(MarkupStyleRange(MarkupStyle.Bold, 1, 7))),
        )
        assertEquals(
            "[one\n\ntwo\n\nthree]",
            write(ledger, text, listOf(MarkupStyleRange(MarkupStyle.Bold, 1, 12)), rewriteAll = true),
        )
    }

    @Test
    fun aBlockIsKeptOnlyWithExactlyTheStylesItWasReadWith() {
        val state = HyphenTextState("a **b** c\n\nd __e__ f")
        val ledger = state.ledgerForTest()
        val text = state.text
        val spans = state.spans.toList()
        assertEquals("a **b** c\n\nd __e__ f", write(ledger, text, spans))
        // One style less, one more, one moved, one without its markers.
        assertEquals("[a b c\n\n]d __e__ f", write(ledger, text, spans.drop(1)))
        assertEquals("a **b** c\n\n[d e f]", write(ledger, text, spans + MarkupStyleRange(MarkupStyle.Italic, 7, 8)))
        assertEquals("a **b** c\n\n[d e f]", write(ledger, text, listOf(spans[0], spans[1].copy(end = spans[1].end + 1))))
        assertEquals("a **b** c\n\n[d e f]", write(ledger, text, listOf(spans[0], spans[1].copy(origin = null))))
    }

    @Test
    fun aLedgerForOtherTextRewritesEverything() {
        val ledger = plainLedger("one\n\n", "two")
        assertEquals("[other]", write(ledger, "other"))
    }

    // ---- in the editor -------------------------------------------------------------

    @Test
    fun anEditRewritesOnlyItsOwnBlock() {
        // Every block here is written in a way the editor would not write it itself.
        val source = "Title\n=====\n\n*   item\n*   item\n\n__bold__ text\n\n    indented code\n"
        val driver = EditorDriver(source)
        assertEquals(source, driver.state.toMarkdown())
        val at = driver.state.text.indexOf("text") + 4
        driver.apply(Edit.Insert(at, "s"))
        assertEquals(source.replace("text", "texts"), driver.state.toMarkdown())
    }

    @Test
    fun undoBringsBackTheFilesOwnCharacters() {
        // Saved from its styles, the heading would come out with one space and no tab.
        val source = "#\tTitle\n\npara\n"
        val driver = EditorDriver(source)
        driver.apply(Edit.Insert(2, "X"))
        driver.apply(Edit.Undo)
        assertEquals(source, driver.state.toMarkdown())
        assertEquals("kept:7 kept:5", shape(driver.state.ledgerForTest()))
        driver.apply(Edit.Redo)
        assertEquals("#\tTiXtle\n\npara\n", driver.state.toMarkdown())
    }

    @Test
    fun aStyleToggleRewritesOnlyItsBlock() {
        val source = "#\tTitle\n\none two\n\n*   item\n"
        val driver = EditorDriver(source)
        driver.apply(Edit.ToggleStyle(7, 10, StyleName.Bold))
        assertEquals("#\tTitle\n\n**one** two\n\n*   item\n", driver.state.toMarkdown())
        driver.apply(Edit.ToggleStyle(7, 10, StyleName.Bold))
        assertEquals(source, driver.state.toMarkdown())
    }

    @Test
    fun loadingAgainStartsANewLedger() {
        val state = HyphenTextState("#\tOne\n")
        state.setMarkdown("#\tTwo\n\n__b__\n")
        assertEquals("#\tTwo\n\n__b__\n", state.toMarkdown())
        assertEquals(2, state.ledgerForTest().keptCount)
    }

    @Test
    fun anEditedBlockIsReadBackBeforeItIsWritten() {
        // This parser reads the whole line as one code span; its markers are kept as written
        // because written that way the line reads back as the same thing.
        val odd = "`<a href=\"`\">`\n"
        assertEquals(odd, HyphenTextState(odd).toMarkdownRewritingEveryBlock())
    }

    // ---- line endings and the byte order mark --------------------------------------

    @Test
    fun windowsLineEndingsAreKept() {
        val source = "first\r\nsecond\r\n\r\n# Title\r\n"
        val driver = EditorDriver(source)
        assertEquals("first\nsecond\n\nTitle\n", driver.state.text)
        assertEquals(source, driver.state.toMarkdown())
        driver.apply(Edit.Insert(5, "!"))
        assertEquals("first!\r\nsecond\r\n\r\n# Title\r\n", driver.state.toMarkdown())
        assertEquals("first!\r\nsecond\r\n\r\n# Title\r\n", driver.state.toMarkdownRewritingEveryBlock())
    }

    @Test
    fun anUntouchedBlockKeepsItsOwnLineEndingsInAMixedFile() {
        val source = "one\r\n\r\ntwo\n\nthree\r\n\r\nfour\r\n"
        val driver = EditorDriver(source)
        assertEquals(source, driver.state.toMarkdown())
        // The edited block gets the ending the file uses most.
        driver.apply(Edit.Insert(driver.state.text.indexOf("two") + 3, "!"))
        assertEquals("one\r\n\r\ntwo!\r\n\r\nthree\r\n\r\nfour\r\n", driver.state.toMarkdown())
    }

    @Test
    fun oldMacLineEndingsAreKept() {
        val source = "one\rtwo\r\rthree\r"
        assertEquals(source, HyphenTextState(source).toMarkdown())
        assertEquals(FileFormat(false, "\r"), FileFormat.of(source))
    }

    @Test
    fun theLineEndingUsedMostIsTheFilesLineEnding() {
        assertEquals("\n", FileFormat.of("a\nb\n").lineEnding)
        assertEquals("\r\n", FileFormat.of("a\r\nb\r\nc\n").lineEnding)
        assertEquals("\n", FileFormat.of("a\r\nb\n").lineEnding, "a tie goes to the plain one")
        assertEquals("\n", FileFormat.of("no line end").lineEnding)
        assertEquals("\n", FileFormat.of("a\rb\n").lineEnding)
        assertEquals("\r\n", FileFormat.of("a\rb\r\n").lineEnding)
    }

    @Test
    fun aByteOrderMarkIsKeptOutOfTheTextAndPutBack() {
        val source = "\uFEFF# Title\n\ntext\n"
        val driver = EditorDriver(source)
        assertEquals("Title\n\ntext\n", driver.state.text)
        assertTrue(driver.state.spans.any { it.style == MarkupStyle.H1 }, "the heading is read as one")
        assertEquals(source, driver.state.toMarkdown())
        driver.apply(Edit.Insert(5, "s"))
        assertEquals("\uFEFF# Titles\n\ntext\n", driver.state.toMarkdown())
        assertEquals("\uFEFF# Titles\n\ntext\n", driver.state.toMarkdownRewritingEveryBlock())
    }

    @Test
    fun aByteOrderMarkOnItsOwnIsKept() {
        assertEquals("\uFEFF", HyphenTextState("\uFEFF").toMarkdown())
        val driver = EditorDriver("\uFEFF")
        driver.apply(Edit.Insert(0, "a"))
        assertEquals("\uFEFFa", driver.state.toMarkdown())
    }

    @Test
    fun onlyALeadingMarkIsAByteOrderMark() {
        val source = "a\uFEFFb\n"
        val state = HyphenTextState(source)
        assertEquals(source, state.text)
        assertEquals(source, state.toMarkdown())
    }

    @Test
    fun partOfTheTextIsSavedWithoutTheFilesFormat() {
        val state = HyphenTextState("\uFEFFone\r\ntwo\r\n")
        assertEquals("one\ntwo", state.toMarkdown(0, 7))
    }

    @Test
    fun theFormatSurvivesWhenEverythingIsReplaced() {
        val driver = EditorDriver("\uFEFFone\r\ntwo\r\n")
        driver.apply(Edit.Replace(0, driver.state.text.length, "new\ntext\n"))
        assertEquals("\uFEFFnew\r\ntext\r\n", driver.state.toMarkdown())
        assertIs<EditedBlock>(driver.state.ledgerForTest().blocks.single())
    }
}
