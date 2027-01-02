package com.denser.hyphen.screenshot

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import com.denser.hyphen.ui.code.CodeHighlight
import com.denser.hyphen.ui.code.CodeHighlighter
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithContentDescription
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Pictures of what the editor draws, compared with stored ones.
 *
 * The other tests say which styles a file is given. These say what those styles look like:
 * that a checkbox stands after its number, that a bullet is drawn for `+`, that a quote has
 * its bar. Every picture is black on white in pinned fonts, at the usual text size, at
 * twice that size, and for some with right-to-left text.
 *
 * A picture that changes fails its test and is written, next to the stored one and the
 * difference, under `build/reports/hyphen/screenshots/`. After looking at it:
 *
 * ```
 * ./gradlew :hyphen:desktopTest --tests '*ScreenshotTest*' -Pratchet.update=true
 * ```
 */
@OptIn(ExperimentalTestApi::class)
class ScreenshotTest {

    /**
     * Draws [markdown] at both text sizes, and [rightToLeft] right to left when given, and
     * compares each picture with the stored one of that name.
     */
    private fun pictures(
        name: String,
        markdown: String,
        height: Int,
        rightToLeft: String? = null,
        rightToLeftHeight: Int = height,
        // Twice the text size on the same narrow page wraps more lines.
        largeHeight: Int = height * 2,
        highlighter: CodeHighlighter? = null,
    ) {
        assumeTrue(Screenshots.available, "The pinned fonts were not fetched")
        val problems = ArrayList<String>()
        fun one(pictureName: String, image: GreyImage) {
            assertTrue(image.inkShare() > 0.002, "$pictureName is blank")
            Screenshots.verify(pictureName, image)?.let(problems::add)
        }
        one(name, Screenshots.draw(markdown, WIDTH, height, highlighter = highlighter))
        one("$name-large", Screenshots.draw(markdown, WIDTH, largeHeight, textScale = 2f, highlighter = highlighter))
        if (rightToLeft != null) {
            one("$name-rtl", Screenshots.draw(rightToLeft, WIDTH, rightToLeftHeight, rightToLeft = true, highlighter = highlighter))
        }
        if (problems.isNotEmpty()) fail(problems.joinToString("\n\n"))
    }

    /**
     * The library's own styles for e-ink: outlines and borders in place of grey, a drawn
     * checkbox, and a cursor that does not blink.
     */
    @Test
    fun einkStyles() {
        assumeTrue(Screenshots.available, "The pinned fonts were not fetched")
        val problems = ArrayList<String>()
        fun one(name: String, image: GreyImage) {
            assertTrue(image.inkShare() > 0.002, "$name is blank")
            // Black and white only: nothing the preset draws is grey. The edges of letters
            // and lines are smoothed, so a share of the pixels is in between.
            assertTrue(image.midGreyShare() < 0.06, "$name has grey areas: ${image.midGreyShare()}")
            Screenshots.verify(name, image)?.let(problems::add)
        }
        one("eink", Screenshots.draw(EINK, WIDTH, 620, eink = true))
        one("eink-large", Screenshots.draw(EINK, WIDTH, 1500, textScale = 2f, eink = true))
        one("eink-rtl", Screenshots.draw(EINK_RTL, WIDTH, 330, rightToLeft = true, eink = true))
        // The steady cursor, which is not drawn without focus: in the heading, where it is
        // as tall as the heading's line, and in a right-to-left line.
        one(
            "eink-cursor",
            Screenshots.draw(EINK, WIDTH, 120, eink = true) { state ->
                runOnUiThread {
                    state.isFocused = true
                    state.moveCaretTo(5)
                }
            },
        )
        one(
            "eink-cursor-rtl",
            Screenshots.draw(EINK_RTL, WIDTH, 120, rightToLeft = true, eink = true) { state ->
                runOnUiThread {
                    state.isFocused = true
                    state.moveCaretTo(state.text.indexOf("מודגש") + 2)
                }
            },
        )
        if (problems.isNotEmpty()) fail(problems.joinToString("\n\n"))
    }

    @Test
    fun lists() = pictures(
        name = "lists",
        markdown = """
            - dash
            * star
            + plus

            1. first
            2. second

            7) seventh
            8) eighth

            - one
              - nested
                1. deeper
        """.trimIndent() + "\n",
        height = 300,
        rightToLeft = "- שלום\n+ עולם\n\n1. ראשון\n2) שני\n",
        rightToLeftHeight = 130,
    )

    @Test
    fun taskLists() = pictures(
        name = "task-lists",
        markdown = """
            - [ ] open
            - [x] done
            * [ ] star
            + [x] plus

            1. [ ] numbered
            2. [x] second
            10) [ ] tenth

            -   [x] spaced
            - [ ] parent
              - [x] child
        """.trimIndent() + "\n",
        height = 290,
        rightToLeft = "- [ ] משימה\n- [x] נעשה\n1. [ ] ראשון\n2) [x] שני\n",
        rightToLeftHeight = 110,
    )

    @Test
    fun addresses() = pictures(
        name = "addresses",
        markdown = """
            Plain https://example.com/docs here.

            Short www.example.com and ftp://not.a.link stay apart.

            Mail user@example.com or <me@example.com> today.

            In brackets <https://example.com/a> and [named](https://example.com/b).

            **Bold www.example.com** and `code www.example.com` differ.
        """.trimIndent() + "\n",
        height = 300,
        rightToLeft = "שלום www.example.com עולם\n\nדואר user@example.com כאן\n",
        rightToLeftHeight = 90,
        largeHeight = 1060,
    )

    @Test
    fun strikethrough() = pictures(
        name = "strikethrough",
        markdown = """
            One ~tilde~ strikes, and so do ~~two~~.

            ~At the start~ of a line, and at the ~end~

            But not ~~~three~~~, nor a lone ~ tilde.

            Costs ~5 and ~10 today.

            - [x] ~done and struck~
            - *~both~* and **~~bold~~**
        """.trimIndent() + "\n",
        height = 250,
        rightToLeft = "זה ~נמחק~ וגם ~~זה~~\n",
        rightToLeftHeight = 50,
        largeHeight = 600,
    )

    @Test
    fun quotes() = pictures(
        name = "quotes",
        markdown = """
            > A plain quote
            > on two lines.

            > ## Heading in a quote
            >
            > - bullet one
            > - bullet two
            >   - nested
            >
            > 1. first
            > 2. second
            >
            > - [ ] open task
            > - [x] done task

            After the quote.
        """.trimIndent() + "\n",
        height = 400,
        rightToLeft = "> ## כותרת\n> - פריט\n> - [x] נעשה\n> 1. ראשון\n",
        rightToLeftHeight = 130,
        largeHeight = 860,
    )

    @Test
    fun math() = pictures(
        name = "math",
        markdown = """
            Math is shown as it is written: ${'$'}a*b*c${'$'} and ${'$'}x_i + y_i${'$'}.

            ${'$'}${'$'}
            \int_0^1 x^2 \, dx = \frac{1}{3}
            ${'$'}${'$'}

            It costs ${'$'}5 and ${'$'}10, *really*.
        """.trimIndent() + "\n",
        height = 200,
        rightToLeft = "שלום ${'$'}a*b*c${'$'} *עולם*\n",
        rightToLeftHeight = 60,
        largeHeight = 520,
    )

    @Test
    fun rawPieces() = pictures(
        name = "raw-pieces",
        markdown = """
            ---
            title: A note
            tags: [a_b, c*d*e]
            # no heading
            ---

            # Notes on [[Some_page|a page]]

            See [[other_page]] and **[[a third]]**, and ![[picture.png|100]].

            Shown %%hidden *here*%% and shown *again*.

            %%
            A comment of several lines
            # with no heading in it
            %%

            A #tag and a ^block-id are text.
        """.trimIndent() + "\n",
        height = 500,
        rightToLeft = "---\ntitle: x\n---\n\nשלום [[my_page]] %%a *b*%% *עולם*\n",
        rightToLeftHeight = 140,
        largeHeight = 1480,
    )

    @Test
    fun alerts() = pictures(
        name = "alerts",
        markdown = """
            > [!NOTE]
            > Useful information.

            > [!TIP]
            > Helpful advice.

            > [!IMPORTANT]
            > Key information.

            > [!WARNING]
            > Urgent, with **bold** text
            > - and a list

            > [!CAUTION]
            > Risks of an action.

            > [!BOGUS]
            > A plain quote.
        """.trimIndent() + "\n",
        height = 420,
        rightToLeft = "> [!NOTE]\n> שלום עולם\n\n> [!WARNING]\n> זהירות\n",
        rightToLeftHeight = 130,
        largeHeight = 840,
    )

    @Test
    fun references() = pictures(
        name = "references",
        markdown = """
            A [full][ref] link, a [collapsed][] one, a [shortcut], and [none] with no definition.

            Text with a footnote[^1] and a named one[^note], and plain [1].

            [ref]: https://example.com/ref "Title"
            [collapsed]: https://example.com/c
            [shortcut]: https://example.com/s

            [^1]: The first note.
            [^note]: The named note, with *italic* text.
        """.trimIndent() + "\n",
        height = 300,
        rightToLeft = "קישור [טקסט][ref] והערה[^1]\n\n[ref]: https://example.com\n\n[^1]: הערה\n",
        rightToLeftHeight = 130,
        largeHeight = 1000,
    )

    @Test
    fun tables() = pictures(
        name = "tables",
        markdown = TABLES,
        height = 450,
        rightToLeft = "טבלה:\n\n| שם | ערך | הערה |\n| :--- | :---: | ---: |\n| אחד | 1 | **מודגש** |\n| שתיים | 2 | `קוד` |\n\nסוף.\n",
        rightToLeftHeight = 170,
        largeHeight = 1000,
    )

    /**
     * Code highlighted without colour: bold keywords and italic comments, as the sample's
     * monochrome theme gives them. The highlighter here is a small one of the test's own.
     */
    @Test
    fun codeHighlighting() = pictures(
        name = "code-highlighting",
        markdown = """
            Text before.

            ```kotlin
            // adds one
            fun next(n: Int): Int {
                val one = 1
                return n + one
            }
            ```

            ```
            fun plain(): no language, no styles
            ```
        """.trimIndent() + "\n",
        height = 340,
        rightToLeft = "קוד:\n\n```kotlin\n// הערה\nval x = 1\n```\n",
        rightToLeftHeight = 170,
        largeHeight = 740,
        highlighter = { code, _ ->
            val highlights = ArrayList<CodeHighlight>()
            Regex("\\b(fun|val|return)\\b").findAll(code).forEach {
                highlights += CodeHighlight(it.range.first, it.range.last + 1, SpanStyle(fontWeight = FontWeight.Bold))
            }
            Regex("//[^\\n]*").findAll(code).forEach {
                highlights += CodeHighlight(it.range.first, it.range.last + 1, SpanStyle(fontStyle = FontStyle.Italic))
            }
            highlights
        },
    )

    /** The caret in a table shows its source; a tap on the arrow pages a wide table on. */
    @Test
    fun tablesShownAsSourceAndPagedOn() {
        assumeTrue(Screenshots.available, "The pinned fonts were not fetched")
        val problems = ArrayList<String>()
        val source = Screenshots.draw(TABLES, WIDTH, 500) { state ->
            runOnUiThread {
                state.isFocused = true
                state.moveCaretTo(state.tables.first().start)
            }
        }
        Screenshots.verify("tables-source", source)?.let(problems::add)
        val paged = Screenshots.draw(TABLES, WIDTH, 450) {
            onNodeWithContentDescription("Next columns").performClick()
        }
        Screenshots.verify("tables-paged", paged)?.let(problems::add)
        if (problems.isNotEmpty()) fail(problems.joinToString("\n\n"))
    }

    // ---- the comparison itself --------------------------------------------------------

    private fun image(width: Int, height: Int, value: (Int, Int) -> Int) =
        GreyImage(width, height, IntArray(width * height) { value(it % width, it / width) })

    @Test
    fun equalPicturesDoNotDiffer() {
        val a = image(8, 4) { x, y -> (x * 31 + y * 7) % 256 }
        val difference = Screenshots.compare(a, image(8, 4) { x, y -> (x * 31 + y * 7) % 256 })
        assertTrue(difference.none)
        assertEquals(0, difference.pixels)
        assertEquals(0, difference.largestStep)
        assertNull(difference.box)
    }

    @Test
    fun aSmallStepIsAllowedAndALargeOneIsCounted() {
        val white = image(6, 5) { _, _ -> 255 }
        val soft = image(6, 5) { x, y -> if (x == 2 && y == 1) 255 - Screenshots.ALLOWED_STEP else 255 }
        val softDifference = Screenshots.compare(white, soft)
        assertTrue(softDifference.none, "a step of exactly the allowed size is the same pixel")
        assertEquals(Screenshots.ALLOWED_STEP, softDifference.largestStep)

        val marked = image(6, 5) { x, y -> if ((x == 2 && y == 1) || (x == 4 && y == 3)) 254 - Screenshots.ALLOWED_STEP else 255 }
        val difference = Screenshots.compare(white, marked)
        assertEquals(2, difference.pixels)
        assertEquals(Screenshots.ALLOWED_STEP + 1, difference.largestStep)
        assertEquals(listOf(2, 1, 4, 3), difference.box!!.toList())
        assertTrue("2 pixels differ" in difference.toString())
    }

    @Test
    fun picturesOfDifferentSizesAreNotCompared() {
        assertFailsWith<IllegalArgumentException> {
            Screenshots.compare(image(4, 4) { _, _ -> 0 }, image(4, 5) { _, _ -> 0 })
        }
    }

    @Test
    fun aColourIsReadAsItsGreyOnWhite() {
        assertEquals(0, GreyImage.grey(0xFF000000.toInt()))
        assertEquals(255, GreyImage.grey(0xFFFFFFFF.toInt()))
        // Nothing drawn is white paper, and half-clear black is mid grey.
        assertEquals(255, GreyImage.grey(0x00000000))
        assertEquals(127, GreyImage.grey(0x80000000.toInt()))
        // Green is lighter than blue.
        assertTrue(GreyImage.grey(0xFF00FF00.toInt()) > GreyImage.grey(0xFF0000FF.toInt()))
    }

    @Test
    fun aStoredPictureIsReadBackAsItWasWritten() {
        // Every grey value, so that no value is changed on the way to the file and back.
        val every = image(32, 8) { x, y -> y * 32 + x }
        val file = File.createTempFile("grey", ".png")
        try {
            every.write(file)
            val back = GreyImage.read(file)
            assertEquals(32, back.width)
            assertEquals(8, back.height)
            assertEquals(every.pixels.toList(), back.pixels.toList())
        } finally {
            file.delete()
        }
    }

    @Test
    fun theSideBySidePictureMarksWhatDiffers() {
        val white = image(3, 2) { _, _ -> 255 }
        val dot = image(3, 2) { x, y -> if (x == 1 && y == 1) 0 else 255 }
        val both = Screenshots.sideBySide(white, dot)
        assertEquals(9, both.width)
        assertEquals(2, both.height)
        // Second row: the stored picture, the drawn one, then the mark.
        assertEquals(listOf(255, 255, 255, 255, 0, 255, 255, 0, 255), both.pixels.drop(9))
        assertEquals(1.0 / 6, dot.inkShare(), 1e-9)
    }

    private companion object {
        /** A narrow page: lines wrap as they do on a small e-ink screen held upright. */
        const val WIDTH = 360

        /** An aligned table, one without outer pipes, and one too wide for the page. */
        val EINK = """
            # A heading

            Plain, **bold**, *italic*, ~~struck~~, ==marked== and `code`, with
            a [link](https://example.com) and a note[^1].

            - a bullet
            - [ ] to do
            - [x] done

            > A quote
            > on two lines.

            > [!NOTE]
            > An alert.

            ```kotlin
            val x = 1
            ```

            | Name | Count |
            | :--- | ----: |
            | one  |     1 |

            ---

            [^1]: The note.
        """.trimIndent() + "\n"

        val EINK_RTL = """
            # עברית

            טקסט **מודגש**, ==מסומן== ו-`code` עם [קישור](https://example.com).

            - [ ] לעשות
            - [x] נעשה

            > ציטוט

            ```
            code
            ```
        """.trimIndent() + "\n"

        val TABLES = """
            Text before.

            | Left | Centre | Right |
            | :--- | :----: | ----: |
            | a | b | c |
            | longer text | **bold** and `code` | 12.50 |

            Name | Value
            --- | ---
            one | 1
            two | a \| b

            | Year | Jan | Feb | Mar | Apr | May | Jun |
            | --- | --- | --- | --- | --- | --- | --- |
            | 2025 | 1,000 | 2,000 | 3,000 | 4,000 | 5,000 | 6,000 |
            | 2026 | 1,100 | 2,100 | 3,100 | 4,100 | 5,100 | 6,100 |

            Text after.
        """.trimIndent() + "\n"
    }
}
