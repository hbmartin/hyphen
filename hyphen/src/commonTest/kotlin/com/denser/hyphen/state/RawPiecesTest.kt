package com.denser.hyphen.state

import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.testing.EditScript
import com.denser.hyphen.testing.EditorDriver
import com.denser.hyphen.testing.EditorRules
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Front matter, wiki-links, embeds and comments are no Markdown. They are shown as the
 * file has them and saved as they are: a `#` in front matter starts no heading, the
 * underscores of `[[my_page_name]]` are no emphasis, and a comment keeps what is in it.
 */
class RawPiecesTest {

    private fun raw(state: HyphenTextState): List<String> =
        state.spans.sortedBy { it.start }.mapNotNull { (it.style as? MarkupStyle.Passthrough)?.rawMarkdown }

    private fun raw(source: String): List<String> = raw(HyphenTextState(source))

    private fun styles(state: HyphenTextState): List<String> =
        state.spans.filter { it.style !is MarkupStyle.Passthrough && it.style !is MarkupStyle.Escaped }
            .sortedWith(compareBy({ it.start }, { it.end }, { it.style::class.simpleName }))
            .map { "${it.style::class.simpleName}@${it.start}..${it.end}" }

    /** Opens [source], runs [script] with every rule checked on the way, and returns the editor. */
    private fun edited(source: String, vararg script: String): HyphenTextState {
        val edits = script.map(EditScript::decode)
        assertNull(EditorRules.checkScript(source, edits), "$source ${script.toList()}")
        val state = HyphenTextState(source)
        val driver = EditorDriver(state)
        edits.forEach(driver::apply)
        return state
    }

    // ---- reading ---------------------------------------------------------------------------

    @Test
    fun frontMatterIsOneRawBlock() {
        val frontMatter = "---\ntitle: a  b\ntags: [a, b]\n# comment *x*\n---"
        val state = HyphenTextState("$frontMatter\n\n# Head *x*\n")
        assertEquals("$frontMatter\n\nHead x\n", state.text)
        assertEquals(listOf(frontMatter), raw(state))
        assertEquals(listOf("H1@48..54", "Italic@53..54"), styles(state))
    }

    @Test
    fun theLineAfterFrontMatterStartsABlockOfItsOwn() {
        val state = HyphenTextState("---\ntitle: 1\n---\n2. two\n3. three\n")
        assertEquals(listOf("---\ntitle: 1\n---"), raw(state))
        assertEquals(listOf("OrderedList@17..23", "OrderedList@24..32"), styles(state))
        assertEquals(listOf("H1@17..18"), styles(HyphenTextState("---\ntitle: 1\n---\n# H\n")))
    }

    @Test
    fun aRuleAtTheTopOfANoteIsNoFrontMatter() {
        assertEquals(listOf("---", "---"), raw("---\n\nnot front matter\n---\n"))
        assertEquals(listOf("---", "---"), raw("---\nFoo\n---\nBar\n"))
        assertEquals(listOf("---", "---"), raw("text\n---\ntitle: x\n---\n"), "not on the first line")
        val heading = HyphenTextState("---\n# comment\ntitle: x\n---\n")
        assertEquals(listOf("---", "---"), raw(heading))
        assertEquals(listOf("H1@4..11"), styles(heading))
    }

    @Test
    fun wikiLinksAndEmbedsAreKeptAsTheyAreWritten() {
        val source = "a [[Page]] and [[Page|alias *x*]] and ![[img.png|100]] b *c*"
        val state = HyphenTextState(source)
        assertEquals(listOf("[[Page]]", "[[Page|alias *x*]]", "![[img.png|100]]"), raw(state))
        assertEquals(listOf("Italic@57..58"), styles(state))
        assertEquals(
            listOf("[[a_b_c]]", "[[x*y*z]]", "[[Page#Head_one]]"),
            raw("[[a_b_c]] and [[x*y*z]] and [[Page#Head_one]] *i*"),
        )
    }

    @Test
    fun aWikiLinkCanStandInAHeadingAListAQuoteAndAStyle() {
        val state = HyphenTextState("# H [[Page]]\n\n- **[[a|b]]** and *[[c]] d*\n> ![[e.png]]\n")
        assertEquals("H [[Page]]\n\n- [[a|b]] and [[c]] d\n> ![[e.png]]\n", state.text)
        assertEquals(listOf("[[Page]]", "[[a|b]]", "[[c]]", "![[e.png]]"), raw(state))
        assertEquals(
            listOf("H1@0..10", "BulletList@12..33", "Bold@14..21", "Italic@26..33", "Blockquote@34..46"),
            styles(state),
        )
    }

    @Test
    fun theEndsOfAPieceArePunctuationToTheMarkersNextToIt() {
        // Bold that ends in a full stop closes before a bracket, as it does in a file.
        assertEquals(listOf("Bold@2..4"), styles(HyphenTextState("x **a.**[[p]] y\n")))
        assertEquals(listOf("Italic@5..6"), styles(HyphenTextState("[[p]]_a_ y\n")))
        // Stars between a letter and a bracket open nothing.
        assertEquals(emptyList(), styles(HyphenTextState("a**[[p]]** y\n")))
    }

    @Test
    fun aCommentIsKeptAsItIsWrittenOnOneLineOrOverMany() {
        val source = "%%hidden *x*%% shown *y*\n\n%%\nblock *z*\n\n# no heading\n%%\n\nafter *w*"
        val state = HyphenTextState(source)
        assertEquals(listOf("%%hidden *x*%%", "%%\nblock *z*\n\n# no heading\n%%"), raw(state))
        assertEquals(listOf("Italic@21..22", "Italic@61..62"), styles(state))
        assertEquals(listOf("%%c1%%", "%%c2\nc2%%"), raw("a %%c1%% b %%c2\nc2%% d *e*\n"))
    }

    @Test
    fun whatLooksLikeAFenceInsideACommentIsPartOfTheComment() {
        val state = HyphenTextState("%%\n```\nfence inside comment\n%%\n\n*after*\n")
        assertEquals(listOf("%%\n```\nfence inside comment\n%%"), raw(state))
        assertEquals(listOf("Italic@32..37"), styles(state))
    }

    @Test
    fun codeHoldsNoPieces() {
        val state = HyphenTextState("`[[code]]` and ``%%x%%`` and [[ok]]\n\n```\n[[in fence]] %%c%%\n```\n\n[[after]]\n")
        assertEquals(listOf("[[ok]]", "```\n[[in fence]] %%c%%\n```", "[[after]]"), raw(state))
        assertEquals(listOf("InlineCode@0..8", "InlineCode@13..18"), styles(state))
    }

    @Test
    fun tagsBlockIdsAndPercentSignsWithNoOthersAfterThemAreText() {
        val tags = HyphenTextState("a #tag and ^block-id *x*")
        assertEquals(emptyList(), raw(tags))
        assertEquals(listOf("Italic@21..22"), styles(tags))
        val open = HyphenTextState("%% open and *x*\n\npara *y*\n")
        assertEquals(emptyList(), raw(open))
        assertEquals(listOf("Italic@12..13", "Italic@20..21"), styles(open))
    }

    @Test
    fun aHeadingLineCanStartACommentThatEndsFurtherDown() {
        val state = HyphenTextState("## a %%b\n## c%% d\n")
        assertEquals("a %%b\n## c%% d\n", state.text)
        assertEquals(listOf("%%b\n## c%%"), raw(state))
        assertEquals(listOf("H2@0..5"), styles(state))
    }

    // ---- saving ----------------------------------------------------------------------------

    @Test
    fun everyPieceIsSavedAsItWasReadInBothWaysOfSaving() {
        val sources = listOf(
            "---\ntitle: a  b\ntags: [a, b]\n# comment *x*\n---\n\n# Head *x*\n",
            "---\ntitle: x\n---\n",
            "---\n---\n\n*x*\n",
            "---\ntitle: x\n\nlist:\n  - a\n  - b\n---\n# H\n",
            "---\ntitle: 1\n---\n2. two\n3. three\n",
            "---\r\ntitle: x\r\n---\r\n\r\nbody *b*\r\n",
            "---\n\nnot front matter\n---\n",
            "---\n# comment\ntitle: x\n---\n",
            "a [[Page]] and [[Page|alias *x*]] and ![[img.png|100]] b *c*",
            "# H [[Page]]\n\n- **[[a|b]]** and *[[c]] d*\n> ![[e.png]]\n",
            "x **a.**[[p]] y [[q]]_a_ z\n",
            "%%hidden *x*%% shown *y*\n\n%%\nblock *z*\n\n# no heading\n%%\n\nafter *w*",
            "%%\n```\nfence inside comment\n%%\n\n*after*\n",
            "`[[code]]` and ``%%x%%`` and [[ok]]\n\n```\n[[in fence]] %%c%%\n```\n\n[[after]]\n",
            "## a %%b\n## c%% d\n",
            "[[a]](u) and [[b]][ref] and \\[[c]] and [[[d]]]\n",
            "a #tag and ^block-id *x*",
            "%% open and *x*\n\npara *y*\n",
        )
        for (source in sources) {
            val state = HyphenTextState(source)
            assertEquals(source, state.toMarkdown(), "as the file has it")
            assertEquals(source, state.toMarkdownRewritingEveryBlock(), "written again")
            assertNull(EditorRules.checkScript(source, emptyList()), source)
        }
    }

    // ---- editing front matter --------------------------------------------------------------

    @Test
    fun typingInFrontMatterLeavesItRaw() {
        val state = edited("---\ntitle: a\n---\n\n# Head\n", "insert 12 \"*b*\"", "enter 15", "insert 16 \"# c: d\"")
        assertEquals("---\ntitle: a*b*\n# c: d\n---\n\n# Head\n", state.toMarkdown())
        assertEquals(listOf("---\ntitle: a*b*\n# c: d\n---"), raw(state))
        assertEquals(listOf("H1@28..32"), styles(state))
    }

    @Test
    fun typingTheClosingLineMakesFrontMatterAndItsTextKeepsItsMarkers() {
        val state = edited("---\ntitle: *a*\n\nbody\n", "insert 13 \"---\"")
        assertEquals("---\ntitle: *a*\n---\nbody\n", state.toMarkdown())
        assertEquals(listOf("---\ntitle: *a*\n---"), raw(state))
        assertEquals(emptyList(), styles(state))
    }

    @Test
    fun takingADashOffTheFirstLineUnmakesFrontMatter() {
        val state = edited("---\ntitle: *a*\n---\n\nbody\n", "backspace 3")
        assertEquals("--\ntitle: *a*\n---\n\nbody\n", state.toMarkdown())
        assertEquals(listOf("Italic@10..11"), styles(state).filter { it.startsWith("Italic") })
    }

    @Test
    fun aSettingUnderAHeadingOrWithItsNameInBoldIsNoSetting() {
        // The file has `## name: v` and `**name**: v` there, and neither is a setting.
        val heading = edited("---\n## name: v\n\nbody\n", "insert 18 \"---\"")
        assertEquals("---\n## name: v\n\nbody\n---", heading.toMarkdown())
        assertEquals(listOf("H2@4..11"), styles(heading).filter { it.startsWith("H2") })

        val bold = edited("---\n**name**: v\n\nbody\n", "insert 18 \"---\"")
        assertEquals("---\n**name**: v\n\nbody\n---", bold.toMarkdown())
        assertEquals(listOf("Bold@4..8"), styles(bold).filter { it.startsWith("Bold") })
    }

    @Test
    fun takingTheStyleOffTheSettingMakesFrontMatter() {
        val heading = edited("---\n## name: v\n\n---\n", "style 4 4 H2")
        assertEquals("---\nname: v\n\n---\n", heading.toMarkdown())
        assertEquals(listOf("---\nname: v\n\n---"), raw(heading))

        val bold = edited("---\n**name**: v\n\n---\n", "style 4 8 Bold")
        assertEquals("---\nname: v\n\n---\n", bold.toMarkdown())
        assertEquals(listOf("---\nname: v\n\n---"), raw(bold))
    }

    @Test
    fun clearingStylesPutsNoLinkOnAnAddressInFrontMatter() {
        val state = edited("---\ntitle: user@example.com\n---\n\n**b** and www.example.com\n", "clear 0 50")
        assertEquals("---\ntitle: user@example.com\n---\n\nb and www.example.com\n", state.toMarkdown())
        assertEquals(listOf("Link@39..54"), styles(state))
    }

    // ---- editing wiki-links and comments ---------------------------------------------------

    @Test
    fun aWikiLinkIsFoundAsItIsTypedAndKeptWhileItIsEdited() {
        val typed = edited("a b *c*\n", "insert 2 \"[[p_q_r]] \"", "insert 2 \"!\"")
        assertEquals("a ![[p_q_r]] b *c*\n", typed.toMarkdown())
        assertEquals(listOf("![[p_q_r]]"), raw(typed))

        val inside = edited("a [[Page_one|al*ia*s]] b *c*\n", "insert 8 \"y\"", "backspace 6")
        assertEquals("a [[Pgey_one|al*ia*s]] b *c*\n", inside.toMarkdown())
        assertEquals(listOf("[[Pgey_one|al*ia*s]]"), raw(inside))
    }

    @Test
    fun bracketsTypedAroundStyledTextKeepItsMarkers() {
        val state = edited("a **b** c]] d\n", "insert 0 \"[[\"")
        assertEquals("[[a **b** c]] d\n", state.toMarkdown())
        assertEquals(listOf("[[a **b** c]]"), raw(state))
        assertEquals(emptyList(), styles(state))
    }

    @Test
    fun aCommentTypedAroundStyledTextKeepsItsMarkersAndGivesThemBackWhenItIsOpenedAgain() {
        val closed = edited("a *b* c\n\nd **e** f\n", "insert 0 \"%%\"", "insert 14 \"%%\"")
        assertEquals("%%a *b* c\n\nd **e** f%%\n", closed.toMarkdown())
        assertEquals(listOf("%%a *b* c\n\nd **e** f%%"), raw(closed))
        assertEquals(emptyList(), styles(closed))

        val opened = edited("a *b* c\n\nd **e** f\n", "insert 0 \"%%\"", "insert 14 \"%%\"", "backspace 22")
        assertEquals("%%a *b* c\n\nd **e** f%\n", opened.toMarkdown())
        assertEquals(emptyList(), raw(opened))
        assertEquals(listOf("Italic@4..5", "Bold@11..12"), styles(opened))
    }

    @Test
    fun aHeadingThatEndsUpInsideACommentBecomesItsSource() {
        // The comment now ends on the heading's line, with the hashes inside it.
        val state = edited("a %%b\n\n# c d\n", "insert 9 \"%%\"")
        assertEquals("a %%b\n\n# c %%d\n", state.toMarkdown())
        assertEquals(listOf("%%b\n\n# c %%"), raw(state))
        assertEquals(emptyList(), styles(state))
    }

    @Test
    fun aHeadingOnTheLineACommentStartsOnStays() {
        // Enter makes two headings of one. The second would have its hashes inside the
        // comment, so they are text there and the line is no heading.
        val state = edited("## a %%b c%% d\n", "enter 6")
        assertEquals("## a %%b \n## c%% d\n", state.toMarkdown())
        assertEquals("a %%b \n## c%% d\n", state.text)
        assertEquals(listOf("H2@0..6"), styles(state))
        assertEquals(listOf("%%b \n## c%%"), raw(state))
    }
}
