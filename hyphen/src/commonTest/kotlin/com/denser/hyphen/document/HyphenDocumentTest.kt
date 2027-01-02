package com.denser.hyphen.document

import androidx.compose.ui.text.TextRange
import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.state.SaveCheck
import com.denser.hyphen.testing.Edit
import com.denser.hyphen.testing.EditScript
import com.denser.hyphen.testing.EditorDriver
import com.denser.hyphen.testing.SectionModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A note held as sections: what is read when, what an edit touches, and how sections join and part. */
class HyphenDocumentTest {

    /** Four paragraphs, cut after every empty line with a section size of one. */
    private val note = "# One\n\nsecond **bold** paragraph\n\n- a\n- b\n\nlast\n"

    private fun document(source: String = note, size: Int = 1) = HyphenDocument(source, sectionSize = size)

    private fun HyphenDocument.sectionsAsSaved(): List<String> = (0 until sectionCount).map { sectionMarkdown(it) }

    private fun HyphenDocument.edit(index: Int, joinPrevious: Boolean = false, edit: (shift: Int) -> Edit): SectionCaret =
        apply(index, joinPrevious) { state, shift -> EditorDriver(state).apply(edit(shift)) }

    /** What typing [text] over [start] to [end] in a section's own text field does. */
    private fun HyphenTextState.typeOver(start: Int, end: Int, text: String) {
        textFieldState.edit {
            replace(start, end, text)
            selection = TextRange(start + text.length)
            processInput(this)
        }
    }

    private fun assertValid(document: HyphenDocument) {
        assertNull(document.brokenInvariant())
    }

    // ---- front matter and comments ------------------------------------------------------

    private fun HyphenDocument.rawOf(index: Int): List<String> =
        section(index).spans.sortedBy { it.start }.mapNotNull { (it.style as? MarkupStyle.Passthrough)?.rawMarkdown }

    @Test
    fun frontMatterIsReadOnlyInTheFirstSection() {
        val source = "---\ntitle: x\n---\n\npara\n\n---\nname: v\n---\n\nlast\n"
        val document = document(source)

        assertEquals(listOf("---\ntitle: x\n---\n\n", "para\n\n", "---\nname: v\n---\n\n", "last\n"), document.sectionsAsSaved())
        assertEquals(listOf("---\ntitle: x\n---"), document.rawOf(0))
        // Further down, `---` is a rule, and a line above one is a heading.
        assertEquals(listOf("---", "---"), document.rawOf(2))
        assertEquals(source, document.toMarkdown())
        assertValid(document)
    }

    @Test
    fun aSectionThatComesToStandFirstReadsItsFrontMatter() {
        val document = document("a\n\n---\ntitle: x\n---\n\nlast\n")
        assertEquals(listOf("a\n\n", "---\ntitle: x\n---\n\n", "last\n"), document.sectionsAsSaved())
        assertEquals(listOf("---", "---"), document.rawOf(1))

        // The first paragraph and its empty line are deleted: the note starts with `---` now.
        document.edit(0) { Edit.Delete(0, 3) }

        assertEquals("---\ntitle: x\n---\n\nlast\n", document.toMarkdown())
        assertEquals(listOf("---\ntitle: x\n---"), document.rawOf(0))
        assertValid(document)
        val whole = HyphenTextState("a\n\n---\ntitle: x\n---\n\nlast\n")
        EditorDriver(whole).apply(Edit.Delete(0, 3))
        assertEquals(whole.toMarkdown(), document.toMarkdown())
    }

    @Test
    fun aCommentIsNeverCutInTwo() {
        val source = "one\n\n%%two\n\nthree\n\nfour%%\n\nfive\n"
        val document = document(source)
        assertEquals(listOf("one\n\n", "%%two\n\nthree\n\nfour%%\n\n", "five\n"), document.sectionsAsSaved())
        assertEquals(listOf("%%two\n\nthree\n\nfour%%"), document.rawOf(1))
        assertEquals(source, document.toMarkdown())
        assertValid(document)
    }

    @Test
    fun aCommentOpenedInOneSectionTakesInTheSectionsUpToTheOneThatClosesIt() {
        val source = "one *a*\n\ntwo **b**\n\nthree %%c%% d\n\nfour\n"
        val document = document(source)
        assertEquals(4, document.sectionCount)

        document.edit(0) { Edit.Insert(0, "%%") }

        assertEquals(listOf("%%one *a*\n\ntwo **b**\n\nthree %%c%% d\n\n", "four\n"), document.sectionsAsSaved())
        assertEquals(listOf("%%one *a*\n\ntwo **b**\n\nthree %%"), document.rawOf(0))
        assertValid(document)
        val whole = HyphenTextState(source)
        EditorDriver(whole).apply(Edit.Insert(0, "%%"))
        assertEquals(whole.toMarkdown(), document.toMarkdown())

        // Taken back, the note is in its four sections again.
        document.undo()
        assertEquals(source, document.toMarkdown())
        assertEquals(4, document.sectionCount)
        assertValid(document)
    }

    @Test
    fun percentSignsTypedFurtherDownCloseACommentLeftOpenAbove() {
        val source = "one %% *a*\n\ntwo **b**\n\nthree\n\nfour\n"
        val document = document(source)
        assertEquals(4, document.sectionCount)
        assertEquals(emptyList(), document.rawOf(0))

        document.edit(2) { Edit.Insert(it + 5, "%%") }

        assertEquals(listOf("one %% *a*\n\ntwo **b**\n\nthree%%\n\n", "four\n"), document.sectionsAsSaved())
        assertEquals(listOf("%% *a*\n\ntwo **b**\n\nthree%%"), document.rawOf(0))
        assertValid(document)
        val whole = HyphenTextState(source)
        EditorDriver(whole).apply(Edit.Insert(22, "%%"))
        assertEquals(whole.toMarkdown(), document.toMarkdown())
    }

    @Test
    fun aCommentThatLosesItsEndTakesInEverySectionAfterItThatHasPercentSigns() {
        // Each section has a closed comment. With the first one's end broken, its `%%`
        // pairs with the next one, and so on down the note: every section is part of it.
        val source = "%%a%%\n\nb %%c%% d\n\ne %%f%% g\n\nh %%i%% j\n\nk %%l%% m\n\nn %%o%% p\n\nlast\n"
        val document = document(source)
        assertEquals(7, document.sectionCount)

        document.edit(0) { Edit.Insert(4, "x") }

        val whole = HyphenTextState(source)
        EditorDriver(whole).apply(Edit.Insert(4, "x"))
        assertEquals(whole.toMarkdown(), document.toMarkdown())
        assertEquals(
            listOf("%%a%x%\n\nb %%c%% d\n\ne %%f%% g\n\nh %%i%% j\n\nk %%l%% m\n\nn %%o%% p\n\n", "last\n"),
            document.sectionsAsSaved(),
        )
        assertEquals(whole.spans.map { it.toString() }.sorted(), document.section(0).spans.map { it.toString() }.sorted())
        assertValid(document)
        assertNull(SectionModel.firstDifference(source, listOf(Edit.Insert(4, "x")), sectionSize = 1))

        document.undo()
        assertEquals(source, document.toMarkdown())
        assertEquals(7, document.sectionCount)
        assertValid(document)
    }

    @Test
    fun aCommentThatLosesItsEndInAFieldOfItsOwnTakesInEverySectionToo() {
        val source = "%%a%%\n\n" + (1..11).joinToString("") { "b$it %%c%% d\n\n" } + "last\n"
        val document = document(source)
        assertEquals(13, document.sectionCount)
        val whole = HyphenTextState(source)

        document.section(0).typeOver(4, 4, "x")
        whole.typeOver(4, 4, "x")
        assertEquals(0, document.settle(0))

        assertEquals(whole.toMarkdown(), document.toMarkdown())
        assertEquals(2, document.sectionCount)
        assertEquals(whole.spans.map { it.toString() }.sorted(), document.section(0).spans.map { it.toString() }.sorted())
        assertValid(document)
    }

    @Test
    fun commentsAroundCodeBlocksAreTheSameInSections() {
        // Found by the fuzz target for notes in sections, 13 minutes into a run.
        val source = "%%x%%\n\n> %%x%%\n> %%x%%\n\n> %%x%%\n> %%x%%\n\n> %%x%%\n> %%x%%\n\n> %%x%%\n> %%x%%\n"
        val script = listOf("codeblock 4095 4095", "codeblock 4095 4095", "codeblock 4083 813", "insert 202 \"a\"")
            .map(EditScript::decode)
        assertNull(SectionModel.firstDifference(source, script, sectionSize = 1))
    }

    @Test
    fun percentSignsWithNoneAfterThemLeaveTheSectionsAsTheyAre() {
        val document = document("one\n\ntwo\n\nthree\n")
        document.edit(1) { Edit.Insert(it, "%%") }
        assertEquals(listOf("one\n\n", "%%two\n\n", "three\n"), document.sectionsAsSaved())
        assertValid(document)
    }

    // ---- reading ------------------------------------------------------------------------

    @Test
    fun aNoteIsCutAtTheEmptyLinesBetweenItsBlocks() {
        val document = document()

        assertEquals(
            listOf("# One\n\n", "second **bold** paragraph\n\n", "- a\n- b\n\n", "last\n"),
            document.sectionsAsSaved(),
        )
        assertEquals(note, document.toMarkdown())
        assertValid(document)
    }

    @Test
    fun aShortNoteIsOneSection() {
        val document = HyphenDocument(note)
        assertEquals(1, document.sectionCount)
        assertEquals(note, document.toMarkdown())
    }

    @Test
    fun sectionsAreAtLeastTheAskedSizeWhereTheNoteAllowsACut() {
        val document = document(size = 10)
        assertEquals(listOf("# One\n\nsecond **bold** paragraph\n\n", "- a\n- b\n\nlast\n"), document.sectionsAsSaved())
    }

    @Test
    fun nothingIsReadUntilItIsAskedFor() {
        val document = document()

        assertEquals(note, document.toMarkdown())
        assertEquals("- a\n- b\n\n", document.sectionMarkdown(2))
        assertEquals(SaveCheck.Matches, document.checkSave())
        assertTrue((0 until document.sectionCount).none { document.isLoaded(it) })

        assertEquals("second bold paragraph\n\n", document.section(1).text)
        assertEquals(listOf(false, true, false, false), (0 until document.sectionCount).map { document.isLoaded(it) })
        assertEquals(document.section(1), document.section(1))
    }

    @Test
    fun aSectionReadsAsTheSamePartOfTheWholeNoteDoes() {
        val document = document()
        val whole = HyphenTextState(note)

        assertEquals(whole.text, document.plainText())
        val bold = document.section(1).spans.single { it.style == MarkupStyle.Bold }
        assertEquals("bold", document.section(1).text.substring(bold.start, bold.end))
        assertTrue(document.section(2).spans.any { it.style == MarkupStyle.BulletList })
    }

    @Test
    fun theFilesLineEndsAndByteOrderMarkAreKept() {
        val source = "\uFEFF# One\r\n\r\nsecond\r\n\r\nthird\r\n"
        val document = document(source)

        assertEquals(3, document.sectionCount)
        assertEquals("second\n\n", document.section(1).text)
        assertEquals(source, document.toMarkdown())

        document.edit(1) { Edit.Insert(6 + it, "!") }

        assertEquals("\uFEFF# One\r\n\r\nsecond!\r\n\r\nthird\r\n", document.toMarkdown())
        assertFalse(document.isLoaded(2))
    }

    // ---- editing ------------------------------------------------------------------------

    @Test
    fun anEditChangesOnlyItsSection() {
        val document = document()

        val caret = document.edit(1) { Edit.Insert(6 + it, "!") }

        assertEquals(SectionCaret(1, 7), caret)
        assertEquals("# One\n\nsecond! **bold** paragraph\n\n- a\n- b\n\nlast\n", document.toMarkdown())
        assertEquals(listOf(false, true, false, false), (0 until document.sectionCount).map { document.isLoaded(it) })
        assertEquals(4, document.sectionCount)
        assertValid(document)
    }

    @Test
    fun backspaceAtTheStartOfASectionJoinsItToTheOneBefore() {
        val document = document()
        val before = document.structureVersion

        // The section before ends with an empty line: the first Backspace takes that line.
        val caret = document.edit(3, joinPrevious = true) { Edit.Backspace(it) }

        assertEquals("# One\n\nsecond **bold** paragraph\n\n- a\n- b\nlast\n", document.toMarkdown())
        assertEquals(3, document.sectionCount)
        assertEquals(SectionCaret(2, 8), caret)
        assertEquals("- a\n- b\nlast\n", document.section(2).text)
        assertTrue(document.structureVersion > before)
        assertValid(document)
    }

    @Test
    fun undoOfAJoinPutsTheCaretBackInTheSectionItWasIn() {
        val document = document()
        // As the field leaves it before Backspace at the start of the last section.
        document.section(3).textFieldState.edit { selection = TextRange(0) }
        document.section(2).textFieldState.edit { selection = TextRange(2) }

        document.edit(3, joinPrevious = true) { Edit.Backspace(it) }
        assertEquals(3, document.sectionCount)

        // The caret was at the start of "last", not in the list above it.
        assertEquals(SectionCaret(3, 0), document.undo())
        assertEquals(4, document.sectionCount)
        assertEquals(note, document.toMarkdown())

        // Made again, it is where the Backspace left it: after "- b", in the joined section.
        assertEquals(SectionCaret(2, 8), document.redo())
        assertEquals("- a\n- b\nlast\n", document.section(2).text)
    }

    @Test
    fun undoAndRedoOfACutPutTheCaretInThePieceThatHoldsIt() {
        val document = document("one\n\ntwo\n", size = 6)

        assertEquals(SectionCaret(1, 13), document.edit(0) { Edit.Insert(3, " and more\n\nnew paragraph") })
        assertEquals(3, document.sectionCount)

        assertEquals(SectionCaret(0, 3), document.undo())
        assertEquals(1, document.sectionCount)

        // Made again the note is cut again, and the caret is after "new paragraph".
        assertEquals(SectionCaret(1, 13), document.redo())
        assertEquals(listOf("one and more\n\n", "new paragraph\n\n", "two\n"), document.sectionsAsSaved())
    }

    @Test
    fun aSelectionMadeBackwardsIsKeptWhenItsSectionIsCut() {
        for ((selection, expected) in listOf(
            TextRange(3, 1) to TextRange(3, 1),
            TextRange(1, 3) to TextRange(1, 3),
            // The other end is past the piece: it stops at the end of the piece.
            TextRange(2, 30) to TextRange(2, 14),
        )) {
            val document = document("one\n\ntwo\n", size = 6)

            val caret = document.apply(0) { state, _ ->
                state.textFieldState.edit {
                    replace(3, 3, " and more\n\nnew paragraph")
                    this.selection = selection
                }
            }

            assertEquals(3, document.sectionCount, "$selection")
            assertEquals(0, caret.section, "$selection")
            assertEquals(expected, document.section(0).selection, "$selection")
        }
    }

    @Test
    fun anEditThatTakesAwayTheEmptyLineJoinsTheTwoSections() {
        val document = document()

        // "second bold paragraph\n\n": the last character is the empty line.
        document.edit(1) { Edit.Delete(22 + it, 23 + it) }

        assertEquals("# One\n\nsecond **bold** paragraph\n- a\n- b\n\nlast\n", document.toMarkdown())
        assertEquals(listOf("# One\n\n", "second **bold** paragraph\n- a\n- b\n\n", "last\n"), document.sectionsAsSaved())
        assertValid(document)
    }

    @Test
    fun aJoinedNoteSavesWhatOneLongTextSaves() {
        val document = document()
        val whole = EditorDriver(note)

        document.edit(1) { Edit.Delete(22 + it, 23 + it) }
        // The first section shows "One" and two line ends: five characters.
        whole.apply(Edit.Delete(5 + 22, 5 + 23))

        assertEquals(whole.state.toMarkdown(), document.toMarkdown())
        assertEquals(whole.state.text, document.plainText())
    }

    @Test
    fun aTypedFenceTakesTheRestOfTheNoteAndClosingItPartsTheNoteAgain() {
        val document = document()

        document.edit(1) { Edit.Insert(it, "```\n") }

        assertEquals("# One\n\n```\nsecond **bold** paragraph\n\n- a\n- b\n\nlast\n", document.toMarkdown())
        assertEquals(2, document.sectionCount)
        // Inside the fence the text is source, markers and all.
        assertTrue(document.section(1).text.contains("**bold**"))
        assertValid(document)

        val end = document.section(1).text.length
        document.edit(1) { Edit.Insert(end, "```\n\nafter\n") }

        assertEquals("# One\n\n```\nsecond **bold** paragraph\n\n- a\n- b\n\nlast\n```\n\nafter\n", document.toMarkdown())
        assertEquals(3, document.sectionCount)
        assertEquals("after\n", document.sectionMarkdown(2))
        assertValid(document)
    }

    @Test
    fun aSectionThatGrowsPastTwiceTheSizeIsCut() {
        val document = document("one\n\ntwo\n", size = 6)
        assertEquals(1, document.sectionCount)

        val caret = document.edit(0) { Edit.Insert(3, " and more\n\nnew paragraph") }

        assertEquals("one and more\n\nnew paragraph\n\ntwo\n", document.toMarkdown())
        assertEquals(listOf("one and more\n\n", "new paragraph\n\n", "two\n"), document.sectionsAsSaved())
        assertEquals(SectionCaret(1, 13), caret)
        assertValid(document)
    }

    // ---- edits that come through a section's own text field ----------------------------------

    @Test
    fun settleLeavesASectionAloneWhoseCutsStillHold() {
        val document = document()
        document.section(1).typeOver(6, 6, "!")

        assertEquals(1, document.settle(1))

        assertEquals(4, document.sectionCount)
        assertEquals("# One\n\nsecond! **bold** paragraph\n\n- a\n- b\n\nlast\n", document.toMarkdown())
    }

    @Test
    fun settleJoinsASectionWhoseEmptyLineWasDeleted() {
        val document = document()
        document.section(1).typeOver(22, 23, "")

        assertEquals(1, document.settle(1))

        assertEquals("# One\n\nsecond **bold** paragraph\n- a\n- b\n\nlast\n", document.toMarkdown())
        assertEquals(3, document.sectionCount)
        assertValid(document)
    }

    @Test
    fun aFenceTypedInOneFieldKeepsTheMarkersOfTheSectionsItTakesIn() {
        val source = "Intro\n\n**bold** and [link](https://example.com)\n\n# Head\n"
        val document = document(source)
        assertEquals(3, document.sectionCount)
        val whole = HyphenTextState(source)

        // The first section is replaced by an opening fence and one line end.
        document.section(0).typeOver(0, 7, "```\n")
        whole.typeOver(0, 7, "```\n")
        assertEquals(0, document.settle(0))

        assertEquals("```\n**bold** and [link](https://example.com)\n\n# Head\n", whole.toMarkdown())
        assertEquals(whole.toMarkdown(), document.toMarkdown())
        assertEquals(whole.text, document.plainText())
        assertEquals(1, document.sectionCount)
        assertEquals(SaveCheck.Matches, document.checkSave())
    }

    @Test
    fun aLinkTitleThatEndsACommentEndsItWhenSectionsAreJoined() {
        val source = "Intro\n\n[docs](https://example.com \"About -->\")\n**bold**\n"
        val document = document(source)
        assertEquals(2, document.sectionCount)
        val whole = HyphenTextState(source)

        // The first section becomes the start of a comment, which takes in the next one.
        document.section(0).typeOver(0, 7, "<!--\n")
        whole.typeOver(0, 7, "<!--\n")
        document.settle(0)

        val saved = "<!--\n[docs](https://example.com \"About -->\")\n**bold**\n"
        assertEquals(saved, whole.toMarkdown())
        assertEquals(saved, document.toMarkdown())
        // The title is not on screen, and written back it ends the comment: the last line
        // is bold text again, in the joined sections as in one long text.
        assertEquals(HyphenTextState(saved).text, whole.text)
        assertEquals(whole.text, document.plainText())
        assertEquals(SaveCheck.Matches, whole.checkSave())
        assertEquals(SaveCheck.Matches, document.checkSave())
        assertValid(document)
    }

    @Test
    fun settleCutsASectionThatGrewLong() {
        val document = document("one\n\ntwo\n", size = 6)
        document.section(0).typeOver(3, 3, " and more\n\nnew paragraph")

        val at = document.settle(0)

        assertEquals(listOf("one and more\n\n", "new paragraph\n\n", "two\n"), document.sectionsAsSaved())
        assertEquals(1, at)
    }

    // ---- undo ---------------------------------------------------------------------------

    @Test
    fun undoTakesBackEditsInTheOrderTheyWereMadeWhicheverSectionTheyWereIn() {
        val document = document()
        assertFalse(document.canUndo)

        document.edit(3) { Edit.Insert(4 + it, "!") }
        document.edit(0) { Edit.Insert(3 + it, "?") }
        assertEquals("# One?\n\nsecond **bold** paragraph\n\n- a\n- b\n\nlast!\n", document.toMarkdown())
        assertTrue(document.canUndo)

        assertEquals(0, document.undo()?.section)
        assertEquals("# One\n\nsecond **bold** paragraph\n\n- a\n- b\n\nlast!\n", document.toMarkdown())
        assertEquals(3, document.undo()?.section)
        assertEquals(note, document.toMarkdown())
        assertNull(document.undo())
        assertFalse(document.canUndo)

        assertTrue(document.canRedo)
        document.redo()
        document.redo()
        assertEquals("# One?\n\nsecond **bold** paragraph\n\n- a\n- b\n\nlast!\n", document.toMarkdown())
        assertNull(document.redo())
    }

    @Test
    fun undoPartsSectionsThatAnEditJoinedAndRedoJoinsThemAgain() {
        val document = document()
        document.edit(1) { Edit.Delete(22 + it, 23 + it) }
        assertEquals(3, document.sectionCount)
        val joined = document.toMarkdown()

        val caret = document.undo()

        assertEquals(note, document.toMarkdown())
        assertEquals(4, document.sectionCount)
        assertEquals(1, caret?.section)
        assertValid(document)

        document.redo()

        assertEquals(joined, document.toMarkdown())
        assertEquals(3, document.sectionCount)
        assertValid(document)
    }

    @Test
    fun undoJoinsSectionsThatAnEditCut() {
        val document = document("one\n\ntwo\n", size = 6)
        document.edit(0) { Edit.Insert(3, " and more\n\nnew paragraph") }
        assertEquals(3, document.sectionCount)

        document.undo()

        assertEquals("one\n\ntwo\n", document.toMarkdown())
        assertEquals(1, document.sectionCount)

        document.redo()

        assertEquals(listOf("one and more\n\n", "new paragraph\n\n", "two\n"), document.sectionsAsSaved())
    }

    @Test
    fun aNewEditForgetsWhatCouldBeRedone() {
        val document = document()
        document.edit(0) { Edit.Insert(3, "?") }
        document.undo()
        assertTrue(document.canRedo)

        document.edit(3) { Edit.Insert(4 + it, "!") }

        assertFalse(document.canRedo)
        assertNull(document.redo())
    }

    @Test
    fun clearHistoryForgetsEveryStep() {
        val document = document()
        document.edit(0) { Edit.Insert(3, "?") }
        document.edit(3) { Edit.Insert(4 + it, "!") }
        document.undo()

        document.clearHistory()

        assertFalse(document.canUndo)
        assertFalse(document.canRedo)
        assertNull(document.undo())
        assertEquals("# One?\n\nsecond **bold** paragraph\n\n- a\n- b\n\nlast\n", document.toMarkdown())
    }

    @Test
    fun aSectionsOwnUndoKeyUndoesTheLatestEditOfTheNote() {
        val document = document()
        document.edit(3) { Edit.Insert(4 + it, "!") }

        // Undo asked of another section than the one edited.
        document.section(0).undo()

        assertEquals(note, document.toMarkdown())

        document.section(1).redo()

        assertEquals("# One\n\nsecond **bold** paragraph\n\n- a\n- b\n\nlast!\n", document.toMarkdown())
    }

    // ---- the whole note -----------------------------------------------------------------

    @Test
    fun findGivesEveryMatchSectionBySection() {
        val document = document("a cat\n\nCat and cat\n\ndog\n")

        assertEquals(
            listOf(DocumentMatch(0, 2, 5), DocumentMatch(1, 8, 11)),
            document.find("cat").toList(),
        )
        assertEquals(
            listOf(DocumentMatch(0, 2, 5), DocumentMatch(1, 0, 3), DocumentMatch(1, 8, 11)),
            document.find("cat", ignoreCase = true).toList(),
        )
        assertEquals(emptyList(), document.find("").toList())
        assertEquals(emptyList(), document.find("bird").toList())
    }

    @Test
    fun findReadsSectionsOnlyAsFarAsItIsAsked() {
        val document = document("a cat\n\nCat and cat\n\ndog\n")

        assertEquals(DocumentMatch(0, 2, 5), document.find("cat").first())

        assertEquals(listOf(true, false, false), (0 until document.sectionCount).map { document.isLoaded(it) })
    }

    @Test
    fun findLooksAtTheTextAsShownNotAtTheMarkers() {
        val document = document()
        assertEquals(listOf(DocumentMatch(1, 7, 11)), document.find("bold").toList())
        assertEquals(emptyList(), document.find("**").toList())
        assertEquals(listOf(DocumentMatch(1, 0, 11)), document.find("second bold").toList())
    }

    @Test
    fun aPlaceInTheWholeTextIsFoundInItsSection() {
        val document = document()
        // Shown: "One\n\n" (5), "second bold paragraph\n\n" (23), "a\nb\n\n", "last\n".
        assertEquals(0, document.startOf(0))
        assertEquals(5, document.startOf(1))
        assertEquals(28, document.startOf(2))

        assertEquals(SectionCaret(0, 0), document.locate(0))
        assertEquals(SectionCaret(0, 4), document.locate(4))
        // A place between two sections is the start of the second.
        assertEquals(SectionCaret(1, 0), document.locate(5))
        assertEquals(SectionCaret(1, 22), document.locate(27))
        assertEquals(SectionCaret(2, 0), document.locate(28))

        val length = document.plainText().length
        val last = document.sectionCount - 1
        assertEquals(SectionCaret(last, document.section(last).text.length), document.locate(length))
        assertEquals(SectionCaret(last, document.section(last).text.length), document.locate(length + 50))
        assertEquals(SectionCaret(0, 0), document.locate(-3))
        for (offset in 0..length) {
            val place = document.locate(offset)
            assertEquals(offset, document.startOf(place.section) + place.offset)
        }
    }

    @Test
    fun theCaretLeavesASectionForTheEdgeOfItsNeighbour() {
        val document = document()

        assertNull(document.caretAbove(0))
        assertEquals(SectionCaret(0, 5), document.caretAbove(1))
        assertEquals(SectionCaret(2, 0), document.caretBelow(1))
        assertNull(document.caretBelow(document.sectionCount - 1))
    }

    @Test
    fun checkSaveReportsASectionThatWouldNotReopenAsShown() {
        val document = document()
        assertEquals(SaveCheck.Matches, document.checkSave())

        document.edit(1) { Edit.Insert(6 + it, "!") }

        assertEquals(SaveCheck.Matches, document.checkSave())
    }

    @Test
    fun aStyleSwitchedOnIsForgottenWhenTheCaretGoesToAnotherSection() {
        val document = document()
        val first = document.section(0)
        document.caretMovedTo(0)
        first.textFieldState.edit { selection = TextRange(3) }
        first.toggleStyle(MarkupStyle.Bold)
        assertTrue(first.hasStyle(MarkupStyle.Bold))

        document.caretMovedTo(0)
        assertTrue(first.hasStyle(MarkupStyle.Bold))

        document.caretMovedTo(3)
        assertFalse(first.hasStyle(MarkupStyle.Bold))
    }

    @Test
    fun anEmptyNoteIsOneEmptySection() {
        val document = document("")

        assertEquals(1, document.sectionCount)
        assertEquals("", document.toMarkdown())
        document.edit(0) { Edit.Insert(0, "hello") }
        assertEquals("hello", document.toMarkdown())
        assertEquals(SectionCaret(0, 5), document.locate(99))
    }

    // ---- references across sections --------------------------------------------------------

    @Test
    fun aReferenceFindsADefinitionInAnotherSectionOnceTheyAreShared() {
        val document = document("See [text][ref] and a note[^n].\n\nmiddle\n\n[ref]: /address\n\n[^n]: The note.\n")
        assertEquals(4, document.sectionCount)
        assertEquals(emptyList(), document.section(0).referenceLinks, "a section alone does not see the others")
        assertEquals(emptyList(), document.section(0).footnotes)

        val shared = document.shareReferences()
        assertEquals(mapOf("ref" to "/address"), shared.linkDefinitions)
        assertEquals(setOf("n"), shared.footnoteLabels)
        assertEquals(mapOf("n" to 1), shared.footnoteNumbers)
        assertEquals(shared, document.noteReferences)
        assertEquals(listOf("/address"), document.section(0).referenceLinks.map { it.url })
        assertEquals(listOf(1), document.section(0).footnotes.map { it.number })
        assertEquals(listOf(1), document.section(3).footnotes.map { it.number }, "the definition has the number too")
        assertFalse(document.isLoaded(1), "a section with no bracket in it is not read for this")
    }

    @Test
    fun footnotesAreNumberedThroughTheNoteAndLeadAcrossSections() {
        val document = document("one[^b]\n\ntwo[^a] and[^b]\n\n[^a]: A.\n\n[^b]: B.\n")
        document.shareReferences()
        assertEquals(listOf(1), document.section(0).footnotes.map { it.number })
        assertEquals(listOf(2, 1), document.section(1).footnotes.map { it.number })
        assertEquals(SectionCaret(3, 0), document.footnoteCounterpart(0, 3), "from a reference to its definition")
        assertEquals(SectionCaret(0, 3), document.footnoteCounterpart(3, 0), "and back to the first reference")
        assertEquals(SectionCaret(2, 0), document.footnoteCounterpart(1, 4))
        assertNull(document.footnoteCounterpart(0, 0), "no footnote there")
    }

    @Test
    fun sectionsMadeByAJoinKeepWhatWasShared() {
        val document = document("See [ref].\n\nmore\n\n[ref]: /address\n")
        document.shareReferences()
        document.edit(1, joinPrevious = true) { shift -> Edit.Delete(shift - 1, shift) }
        assertEquals("See [ref].\nmore\n\n[ref]: /address\n", document.toMarkdown())
        assertEquals(listOf("/address"), document.section(0).referenceLinks.map { it.url })
        assertValid(document)
    }

    @Test
    fun sharingChangesNoTextAndNoSave() {
        val source = "See [text][ref].\n\n[ref]: /address\n\nnote[^1]\n\n[^1]: The note.\n"
        val document = document(source)
        document.shareReferences()
        assertEquals(source, document.toMarkdown())
        assertEquals(source, document.plainText())
        assertValid(document)
    }
}
