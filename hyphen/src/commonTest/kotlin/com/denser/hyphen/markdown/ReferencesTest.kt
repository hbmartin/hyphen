package com.denser.hyphen.markdown

import com.denser.hyphen.model.FootnoteRange
import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.NoteReferences
import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.testing.EditScript
import com.denser.hyphen.testing.EditorDriver
import com.denser.hyphen.testing.EditorRules
import com.denser.hyphen.ui.interaction.PassthroughKind
import com.denser.hyphen.ui.interaction.classifyPassthrough
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Reference links and footnotes stay in the text as they are written. The editor looks up
 * their definitions each time it is asked, and keeps nothing in step.
 */
class ReferencesTest {

    /** The reference links of [source] as `text -> address`. */
    private fun links(state: HyphenTextState): List<String> =
        state.referenceLinks.map { "${state.text.substring(it.textStart, it.textEnd)} -> ${it.url}" }

    private fun links(source: String): List<String> = links(HyphenTextState(source))

    /** The footnotes of [source] as `[^label]=number`, a definition with a colon after it. */
    private fun notes(state: HyphenTextState): List<String> = state.footnotes.map {
        "${state.text.substring(it.start, it.end)}${if (it.isDefinition) ":" else ""}=${it.number}"
    }

    private fun notes(source: String): List<String> = notes(HyphenTextState(source))

    private fun edited(source: String, vararg script: String): HyphenTextState {
        val edits = script.map(EditScript::decode)
        assertNull(EditorRules.checkScript(source, edits), "$source ${script.toList()}")
        val state = HyphenTextState(source)
        val driver = EditorDriver(state)
        edits.forEach(driver::apply)
        return state
    }

    // ---- reference links -------------------------------------------------------------------

    @Test
    fun theThreeWaysToWriteAReferenceAreFound() {
        val source = "[full][ref] and [collapsed][] and [shortcut] and [none]\n\n" +
            "[ref]: https://example.com/ref \"Ref title\"\n" +
            "[collapsed]: https://example.com/collapsed\n" +
            "[shortcut]: https://example.com/shortcut\n"
        val state = HyphenTextState(source)
        assertEquals(source, state.text, "a reference stays in the text as it is written")
        assertEquals(
            listOf(
                "full -> https://example.com/ref",
                "collapsed -> https://example.com/collapsed",
                "shortcut -> https://example.com/shortcut",
            ),
            links(state),
        )
        val full = state.referenceLinks.first()
        assertEquals(0, full.start)
        assertEquals(11, full.end)
        assertEquals("ref", full.label)
        assertEquals(0, state.spans.count { it.style is MarkupStyle.Link }, "no link style is kept for it")
    }

    @Test
    fun aLabelIsComparedWithoutCaseAndWithItsSpacesAsOne() {
        assertEquals(listOf("a -> /u"), links("[a][My  Label]\n\n[my label]: /u\n"))
        assertEquals(listOf("Foo Bar -> /u"), links("[Foo Bar]\n\n[foo   bar]: /u\n"))
        assertEquals("my label", NoteReferences.normalizedLabel("  My \n  LABEL "))
        assertEquals("", NoteReferences.normalizedLabel(" \t"))
    }

    @Test
    fun theDefinitionMayStandAboveOrBelowAndTheFirstOneCounts() {
        assertEquals(listOf("a -> /first"), links("[a]: /first\n\n[a]\n\n[a]: /second\n"))
        assertEquals(listOf("a -> /below"), links("[a]\n\n[a]: /below\n"))
    }

    @Test
    fun theAddressIsReadAsADefinitionWritesIt() {
        assertEquals(listOf("a -> /url"), links("[a]\n\n[a]:\n  /url\n  \"title\"\n"), "on the next line")
        assertEquals(listOf("a -> /url"), links("[a]\n\n[a]: </url>\n"), "in angle brackets")
        assertEquals(listOf("a -> /x_y"), links("[a]\n\n[a]: /x\\_y\n"), "a backslash before punctuation")
        assertEquals(listOf("a -> /u"), links("[a]\n\n   [a]: /u\n"), "up to three spaces before it")
    }

    @Test
    fun withNoDefinitionItIsPlainSource() {
        assertEquals(emptyList(), links("[full][ref] and [shortcut]\n"))
        assertEquals(emptyList(), links("[a][b]\n\n[a]: /u\n"), "the label is b, and b has no definition")
        assertEquals(emptyList(), links("no brackets at all\n"))
        assertEquals(emptyList(), links(""))
    }

    @Test
    fun otherThingsInBracketsAreNoReferenceLinks() {
        assertEquals(emptyList(), links("![alt][a]\n\n[a]: /u\n"), "a picture")
        assertEquals(emptyList(), links("[text](/inline)\n\n[text]: /u\n"), "a link with its own address")
        assertEquals(emptyList(), links("`[a]`\n\n[a]: /u\n"), "code")
        assertEquals(emptyList(), links("\\[a]\n\n[a]: /u\n"), "an escaped bracket")
    }

    @Test
    fun deletingTheDefinitionLeavesPlainSourceAndTypingItBringsTheLinkBack() {
        val source = "[a][ref] text\n\n[ref]: /u\n"
        assertEquals(listOf("a -> /u"), links(source))

        val without = edited(source, "delete 15 24")
        assertEquals("[a][ref] text\n\n\n", without.toMarkdown())
        assertEquals(emptyList(), links(without))

        val again = edited("[a][ref] text\n\n", "insert 15 \"[ref]: /new\"")
        assertEquals("[a][ref] text\n\n[ref]: /new", again.toMarkdown())
        assertEquals(listOf("a -> /new"), links(again))
    }

    @Test
    fun editingTheTextOfAReferenceKeepsItALink() {
        val state = edited("[ab][ref]\n\n[ref]: /u\n", "insert 2 \"X\"")
        assertEquals("[aXb][ref]\n\n[ref]: /u\n", state.toMarkdown())
        assertEquals(listOf("aXb -> /u"), links(state))
    }

    @Test
    fun definitionsFromTheRestOfTheNoteCountFirst() {
        val state = HyphenTextState("[a] and [b]\n\n[b]: /here\n")
        assertEquals(listOf("b -> /here"), links(state))
        state.noteReferences = NoteReferences(linkDefinitions = mapOf("a" to "/elsewhere", "b" to "/earlier"))
        assertEquals(listOf("a -> /elsewhere", "b -> /earlier"), links(state))
        state.noteReferences = NoteReferences.None
        assertEquals(listOf("b -> /here"), links(state))
    }

    // ---- footnotes -------------------------------------------------------------------------

    @Test
    fun footnotesAreNumberedInTheOrderTheyAreFirstUsed() {
        val source = "First[^b] and second[^a] and again[^b] and plain [1].\n\n" +
            "[^a]: The note a.\n[^b]: The note b.\n\n    More of b.\n"
        val state = HyphenTextState(source)
        assertEquals(source, state.text)
        assertEquals(listOf("[^b]=1", "[^a]=2", "[^b]=1", "[^a]:=2", "[^b]:=1"), notes(state))
        assertEquals(FootnoteRange("b", 1, 5, 9, isDefinition = false), state.footnotes.first())
    }

    @Test
    fun aFootnoteOfOneWordIsOneToo() {
        assertEquals(listOf("[^1]:=1", "[^1]=1"), notes("[^1]: Note\n\nx[^1]\n"))
        assertEquals(emptyList(), links("[^1]: Note\n\nx[^1]\n"), "it is no link definition")
    }

    @Test
    fun aReferenceWithNoDefinitionIsPlainSourceAndADefinitionNobodyUsesHasNoNumber() {
        assertEquals(emptyList(), notes("text[^1] and [^2]\n"))
        assertEquals(listOf("[^1]:=0"), notes("text\n\n[^1]: never used\n"))
        assertEquals(listOf("[^2]=1", "[^1]:=0", "[^2]:=1"), notes("a[^2]\n\n[^1]: unused\n[^2]: used\n"))
    }

    @Test
    fun aDefinitionStartsItsLine() {
        assertEquals(listOf("[^1]=1", "[^1]:=1"), notes("see [^1]: that\n\n[^1]: the note\n"), "mid-line it is a reference")
        assertEquals(listOf("[^1]:=0"), notes("   [^1]: indented by three\n"))
    }

    @Test
    fun labelsAreComparedWithoutCase() {
        assertEquals(listOf("[^Note]=1", "[^note]:=1"), notes("a[^Note]\n\n[^note]: text\n"))
    }

    @Test
    fun aFootnoteLeadsToItsOtherEnd() {
        val source = "First[^a] and again[^a].\n\n[^a]: The note.\n"
        val state = HyphenTextState(source)
        val definition = source.indexOf("[^a]:")
        assertEquals(definition, state.footnoteCounterpart(5), "from the reference to the definition")
        assertEquals(definition, state.footnoteCounterpart(9), "the end of the reference counts as in it")
        assertEquals(definition, state.footnoteCounterpart(20), "from the second reference too")
        assertEquals(5, state.footnoteCounterpart(definition), "and back to the first reference")
        assertNull(state.footnoteCounterpart(0), "no footnote here")
        assertNull(HyphenTextState("a[^x]\n").footnoteCounterpart(2), "no definition")
        assertNull(HyphenTextState("[^x]: alone\n").footnoteCounterpart(0), "no reference")

        state.moveCaretTo(definition)
        assertEquals(definition, state.selection.start)
        assertEquals(definition, state.selection.end)
        state.moveCaretTo(9999)
        assertEquals(state.text.length, state.selection.start)
    }

    @Test
    fun footnoteNumbersFromTheRestOfTheNoteCount() {
        val state = HyphenTextState("here[^z] and [^y]\n\n[^y]: defined here\n")
        assertEquals(listOf("[^y]=1", "[^y]:=1"), notes(state), "z has no definition in this text")
        state.noteReferences = NoteReferences(footnoteLabels = setOf("z", "y"), footnoteNumbers = mapOf("z" to 7, "y" to 3))
        assertEquals(listOf("[^z]=7", "[^y]=3", "[^y]:=3"), notes(state))
    }

    @Test
    fun whatATextAddsToANoteIsPutTogetherInOrder() {
        val first = HyphenTextState("a[^2] b[^1] [x]\n\n[x]: /one\n").ownReferences()
        val second = HyphenTextState("c[^3]\n\n[^1]: n\n[^2]: n\n[x]: /two\n[y]: /y\n").ownReferences()
        assertEquals(listOf("2", "1"), first.footnoteUses)
        assertEquals(emptySet(), first.footnoteLabels)
        val note = References.ofNote(listOf(first, second))
        assertEquals(mapOf("x" to "/one", "y" to "/y"), note.linkDefinitions, "the first definition counts")
        assertEquals(setOf("1", "2"), note.footnoteLabels)
        assertEquals(mapOf("2" to 1, "1" to 2), note.footnoteNumbers, "3 has no definition and no number")
        assertEquals(NoteReferences.None, References.ofNote(listOf(HyphenTextState("plain").ownReferences())))
    }

    // ---- saving and kinds ------------------------------------------------------------------

    @Test
    fun referencesAndFootnotesAreSavedAsTheyAre() {
        val sources = listOf(
            "[full][ref] and [collapsed][] and [shortcut] and [none]\n\n[ref]: /r \"T\"\n[collapsed]: /c\n[shortcut]: /s\n",
            "[a]\n\n[a]:\n  /url\n  \"title\"\n",
            "First[^1] and second[^note] and plain [1].\n\n[^1]: The first note.\n[^note]: The named note.\n\n    A second paragraph.\n",
            "[^1]: Note\n\nx[^1]\n",
            "**bold[^1]** and *[a][b]*\n\n[^1]: n\n[b]: /u\n",
        )
        for (source in sources) {
            assertNull(EditorRules.checkScript(source, emptyList()), source)
            assertEquals(source, HyphenTextState(source).toMarkdown(), source)
        }
    }

    @Test
    fun thePiecesAreToldApartByHowTheyAreWritten() {
        assertEquals(PassthroughKind.Footnote, classifyPassthrough("[^1]"))
        assertEquals(PassthroughKind.Footnote, classifyPassthrough("[^note]: Word"))
        assertEquals(PassthroughKind.Reference, classifyPassthrough("[text][label]"))
        assertEquals(PassthroughKind.Reference, classifyPassthrough("[text][]"))
        assertEquals(PassthroughKind.Reference, classifyPassthrough("[label]"))
        assertEquals(PassthroughKind.ReferenceLink, classifyPassthrough("[label]: /address"))
        assertEquals(PassthroughKind.Reference, classifyPassthrough("[^]"), "no label: no footnote")
        assertEquals(PassthroughKind.Reference, classifyPassthrough("[^a][b]"))
        assertEquals(PassthroughKind.Other, classifyPassthrough("[]"))
    }
}
