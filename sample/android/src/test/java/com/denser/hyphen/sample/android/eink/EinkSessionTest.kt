package com.denser.hyphen.sample.android.eink

import com.denser.hyphen.sample.files.NoteFile
import com.denser.hyphen.sample.files.SaveStep
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/** The status line and when a note is written. */
class EinkSessionTest {

    private class Opened(val path: Path, val session: EinkSession, val steps: MutableList<SaveStep>)

    private fun open(text: String?, beforeStep: (SaveStep) -> Unit = {}): Opened = runBlocking {
        val path = Files.createTempDirectory("eink-session").resolve("note.md")
        if (text != null) Files.write(path, text.toByteArray())
        val steps = ArrayList<SaveStep>()
        val note = EinkNote(NoteFile(path) { step -> steps += step; beforeStep(step) })
        val session = when (val opened = note.open()) {
            is EinkNote.Opened.Editable -> EinkSession("note.md", note, opened.state, null, opened.notice)
            is EinkNote.Opened.ReadOnly -> EinkSession("note.md", note, opened.state, opened.reason, null)
            is EinkNote.Opened.Failed -> error(opened.reason)
        }
        Opened(path, session, steps)
    }

    private fun EinkSession.type(text: String) {
        state.moveCaretTo(state.text.length)
        state.insertText(text)
        edited()
    }

    @Test
    fun aNoteThatIsOnlyReadIsNeverWritten() = runBlocking {
        val opened = open("as it was\n")
        assertEquals("", opened.session.status)
        assertFalse(opened.session.hasUnsavedEdits)
        opened.session.save()
        opened.session.saveNow()
        assertEquals("the file is not even compared", emptyList<SaveStep>(), opened.steps)
        assertEquals("", opened.session.status)
    }

    @Test
    fun theLineSaysEditedAndThenSavedOnce() = runBlocking {
        val opened = open("as it was\n")
        opened.session.type("more")
        assertEquals(EinkSession.EDITED, opened.session.status)
        opened.session.type(" words")
        assertEquals(EinkSession.EDITED, opened.session.status)
        assertTrue(opened.session.hasUnsavedEdits)

        opened.session.save()
        assertEquals(EinkSession.SAVED, opened.session.status)
        assertFalse(opened.session.hasUnsavedEdits)
        assertEquals("as it was\nmore words", String(Files.readAllBytes(opened.path)))

        // Saved again without an edit, nothing is done.
        val steps = opened.steps.size
        opened.session.save()
        opened.session.saveNow()
        assertEquals(steps, opened.steps.size)
    }

    @Test
    fun anEditMadeWhileTheFileIsWrittenKeepsTheLineAtEdited() = runBlocking {
        lateinit var opened: Opened
        var typedDuringSave = false
        opened = open("as it was\n") { step ->
            // The writing goes on while the file is being replaced.
            if (step == SaveStep.Replace && !typedDuringSave) {
                typedDuringSave = true
                opened.session.type(" later")
            }
        }
        opened.session.type("first")
        opened.session.saveNow()
        assertEquals("as it was\nfirst", String(Files.readAllBytes(opened.path)))
        assertEquals("the later edit is not in the file yet", EinkSession.EDITED, opened.session.status)
        assertTrue(opened.session.hasUnsavedEdits)

        opened.session.saveNow()
        assertEquals(EinkSession.SAVED, opened.session.status)
        assertEquals("as it was\nfirst later", String(Files.readAllBytes(opened.path)))
    }

    @Test
    fun aSaveThatFailsSaysSoAndIsTriedAgain() = runBlocking {
        var fail = true
        val opened = open("as it was\n") { step ->
            if (fail && step == SaveStep.Replace) throw java.io.IOException("disk full")
        }
        opened.session.type("more")
        opened.session.save()
        assertTrue(opened.session.status, opened.session.status.startsWith("Not saved."))
        assertTrue(opened.session.status, "disk full" in opened.session.status)
        assertEquals("as it was\n", String(Files.readAllBytes(opened.path)))
        assertTrue("the edit is still to be saved", opened.session.hasUnsavedEdits)

        fail = false
        opened.session.saveNow()
        assertEquals(EinkSession.SAVED, opened.session.status)
        assertEquals("as it was\nmore", String(Files.readAllBytes(opened.path)))
    }

    @Test
    fun aNoteThatCannotBeSavedShowsWhyAndIsLeftAlone() = runBlocking {
        val bytes = byteArrayOf(0x61, 0xFF.toByte(), 0x0A)
        val path = Files.createTempDirectory("eink-session").resolve("note.md")
        Files.write(path, bytes)
        val note = EinkNote(NoteFile(path))
        val shown = note.open() as EinkNote.Opened.ReadOnly
        val session = EinkSession("note.md", note, shown.state, shown.reason, null)
        assertEquals(shown.reason, session.status)
        session.edited()
        assertFalse(session.hasUnsavedEdits)
        session.save()
        session.saveNow()
        assertEquals(shown.reason, session.status)
        assertTrue(bytes.contentEquals(Files.readAllBytes(path)))
    }

    @Test
    fun aNewNoteSaysSoUntilItIsWritten() = runBlocking {
        val opened = open(null)
        assertTrue(opened.session.status, opened.session.status.startsWith("A new note"))
        opened.session.saveNow()
        assertFalse("nothing is created for a note that was not written in", Files.exists(opened.path))
        opened.session.type("first words")
        opened.session.saveNow()
        assertEquals(EinkSession.SAVED, opened.session.status)
        assertEquals("first words", String(Files.readAllBytes(opened.path)))
    }

    @Test
    fun onlyPlainMarkdownFileNamesAreNotes() {
        for (name in listOf("note.md", "to do.md", "заметка.md", "a.b.md")) {
            assertTrue(name, EinkEditorActivity.isNoteName(name))
        }
        for (name in listOf("", ".md", "note.txt", "note.md.before-edit", ".hidden.md", "../note.md", "a/b.md", "a\\b.md", "a\u0000.md")) {
            assertFalse(name, EinkEditorActivity.isNoteName(name))
        }
    }
}
