package com.denser.hyphen.sample.android.eink

import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The e-ink screen itself, started as the real activity with a real file. It runs on the
 * JVM, so it says that the screen's parts work together; it says nothing about a panel.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w480dp-h800dp-mdpi")
class EinkEditorScreenTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun notes(): File = File(context.getExternalFilesDir(null) ?: context.filesDir, "notes").apply { mkdirs() }

    /** The note's text field, whether it can be typed into or not. */
    private val editor = SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText)

    private fun open(name: String, content: String?): ActivityScenario<EinkEditorActivity> {
        if (content != null) File(notes(), name).writeText(content)
        val intent = Intent(context, EinkEditorActivity::class.java).putExtra(EinkEditorActivity.EXTRA_NOTE, name)
        val scenario = ActivityScenario.launch<EinkEditorActivity>(intent)
        compose.waitUntil(10_000) { compose.onAllNodes(editor).fetchSemanticsNodes().isNotEmpty() }
        return scenario
    }

    private fun shown(): String =
        compose.onNode(editor).fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    private fun waitForText(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun aNoteIsShownWithoutItsMarkers() {
        open("shown.md", "# Title\n\nSome **bold** text.\n").use {
            compose.onNodeWithText("shown.md").assertExists()
            val text = shown()
            assertTrue(text, "Title" in text && "Some bold text." in text)
            assertTrue(text, "**" !in text && "# " !in text)
            compose.onNodeWithText("1 / 1").assertExists()
        }
    }

    @Test
    fun typingIsSavedAfterAPauseAndTheLineSaysSoOnce() {
        val file = File(notes(), "typed.md")
        open("typed.md", "Start.\n").use {
            compose.onNode(hasSetTextAction()).performTextInput("More ")
            waitForText(EinkSession.EDITED)
            assertEquals("nothing is written while the writing goes on", "Start.\n", file.readText())

            compose.mainClock.advanceTimeBy(2_500)
            waitForText(EinkSession.SAVED)
            assertTrue(file.readText(), "More " in file.readText())
            assertTrue("the file as it was is kept", File(notes(), "typed.md.before-edit").readText() == "Start.\n")
        }
    }

    @Test
    fun leavingTheScreenSavesAtOnce() {
        val file = File(notes(), "left.md")
        open("left.md", "Start.\n").use { scenario ->
            compose.onNode(hasSetTextAction()).performTextInput("Gone ")
            waitForText(EinkSession.EDITED)
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            assertTrue(file.readText(), "Gone " in file.readText())
        }
    }

    @Test
    fun thePageKeysAndButtonsTurnPages() {
        val long = buildString { repeat(120) { append("Paragraph $it of a note that is longer than one page.\n\n") } }
        open("long.md", long).use { scenario ->
            waitForText("1 / ")
            val pages = compose.onAllNodesWithText("1 / ", substring = true).fetchSemanticsNodes().single()
                .config.getOrNull(SemanticsProperties.Text)!!.first().text.substringAfter("/ ").toInt()
            assertTrue("pages: $pages", pages > 3)

            scenario.onActivity { it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PAGE_DOWN)) }
            waitForText("2 / $pages")
            // A key that is held down turns no further page.
            scenario.onActivity {
                it.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PAGE_DOWN, 3))
                it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_PAGE_DOWN))
            }
            compose.waitForIdle()
            compose.onNodeWithText("2 / $pages").assertExists()

            scenario.onActivity { it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN)) }
            waitForText("3 / $pages")
            compose.onNodeWithText("Next \u203A").performClick()
            waitForText("4 / $pages")
            compose.onNodeWithText("\u2039 Back").performClick()
            waitForText("3 / $pages")
            scenario.onActivity { it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PAGE_UP)) }
            waitForText("2 / $pages")
        }
    }

    @Test
    fun aFileThatIsNotUtf8IsShownAndCannotBeTypedInto() {
        val file = File(notes(), "latin.md")
        val bytes = byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte(), 0x0A)
        file.writeBytes(bytes)
        open("latin.md", null).use { scenario ->
            waitForText("not UTF-8")
            assertTrue(shown().startsWith("caf"))
            compose.onNode(editor).assert(SemanticsMatcher.keyNotDefined(SemanticsActions.SetText))
            compose.onNode(editor).assert(SemanticsMatcher.keyNotDefined(SemanticsActions.InsertTextAtCursor))
            // Left and come back to, the file is as it was.
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            assertTrue(bytes.contentEquals(file.readBytes()))
            assertEquals(false, File(notes(), "latin.md.before-edit").exists())
        }
    }

    @Test
    fun aLongPressOnALinkOpensAFormInThePageThatChangesIt() {
        val file = File(notes(), "link.md")
        open("link.md", "[site](https://a.example) and more.\n").use {
            // The link is the first word of the first line.
            compose.onNode(editor).performTouchInput { longClick(Offset(30f, 13f)) }
            waitForText("Address")
            compose.onNodeWithText("Remove link").assertExists()
            compose.onNodeWithText("Next \u203A").assertDoesNotExist()

            compose.onNode(hasSetTextAction() and hasText("https://a.example")).performTextReplacement("https://b.example")
            compose.onNodeWithText("Done").performClick()
            waitForText("Next \u203A")
            compose.onNodeWithText("Address").assertDoesNotExist()

            waitForText(EinkSession.EDITED)
            compose.mainClock.advanceTimeBy(2_500)
            waitForText(EinkSession.SAVED)
            assertEquals("[site](https://b.example) and more.\n", file.readText())
        }
    }

    @Test
    fun cancelInTheLinkFormChangesNothing() {
        val file = File(notes(), "link2.md")
        open("link2.md", "[site](https://a.example) and more.\n").use { scenario ->
            compose.onNode(editor).performTouchInput { longClick(Offset(30f, 13f)) }
            waitForText("Address")
            compose.onNode(hasSetTextAction() and hasText("https://a.example")).performTextReplacement("https://b.example")
            compose.onNodeWithText("Cancel").performClick()
            waitForText("Next \u203A")
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            assertEquals("[site](https://a.example) and more.\n", file.readText())
            assertEquals(false, File(notes(), "link2.md.before-edit").exists())
        }
    }

    @Test
    fun theListOfNotesOpensAnotherNote() {
        File(notes(), "other.md").writeText("The other note.\n")
        open("first.md", "The first note.\n").use {
            compose.onNodeWithText("Notes").performClick()
            compose.onNodeWithText("other.md").performClick()
            compose.waitUntil(10_000) { compose.onAllNodes(editor).fetchSemanticsNodes().isNotEmpty() && "other" in shown() }
            assertEquals("The other note.\n", shown())
        }
    }

    @Test
    fun aNoteForTimingSaysWhenItCanBeTypedInto() {
        val intent = Intent(context, EinkEditorActivity::class.java)
            .putExtra(EinkEditorActivity.EXTRA_BENCH_KIND, "styled")
            .putExtra(EinkEditorActivity.EXTRA_BENCH_KB, 10)
        ActivityScenario.launch<EinkEditorActivity>(intent).use {
            waitForText(EinkEditorActivity.READY_TO_TYPE)
            compose.onNodeWithText("bench-styled-10.md").assertExists()
            assertTrue(File(notes(), "bench-styled-10.md").length() >= 10 * 1024)
        }
    }
}
