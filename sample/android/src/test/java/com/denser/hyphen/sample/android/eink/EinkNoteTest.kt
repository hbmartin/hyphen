package com.denser.hyphen.sample.android.eink

import com.denser.hyphen.sample.files.NoteFile
import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.state.SaveCheck
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/** Opening and saving a real file through the editor's state and the save guard. */
class EinkNoteTest {

    private fun folder(): Path = Files.createTempDirectory("eink-note")

    private fun names(folder: Path): List<String> =
        Files.list(folder).use { files -> files.map { it.fileName.toString() }.sorted().toList() }

    /** Types [text] at [offset], through the editor's own input handling as a key does. */
    private fun HyphenTextState.typeAt(offset: Int, text: String) {
        moveCaretTo(offset)
        insertText(text)
    }

    private fun editable(opened: EinkNote.Opened): EinkNote.Opened.Editable {
        assertTrue("editable, but was ${opened.javaClass.simpleName}", opened is EinkNote.Opened.Editable)
        return opened as EinkNote.Opened.Editable
    }

    /** A note with the things a save must not change. */
    private val source = "\uFEFF---\r\ntitle: Note\r\n---\r\n\r\n# Title\r\n\r\n" +
        "Some __bold__ and *italic* text, a [[wiki link]] and a [link][ref].\r\n\r\n" +
        "* one\r\n* two\r\n\r\n" +
        "| a | b |\r\n| - | - |\r\n| 1 | 2 |\r\n\r\n" +
        "[ref]: https://example.com\r\n"

    @Test
    fun aNoteOpenedAndSavedUntouchedIsNotWritten() = runBlocking {
        val folder = folder()
        val path = folder.resolve("note.md")
        Files.write(path, source.toByteArray())
        val note = EinkNote(NoteFile(path))
        val opened = editable(note.open())
        assertNull(opened.notice)
        assertEquals(EinkNote.Status.NothingToSave, note.save(opened.state))
        assertArrayEquals(source.toByteArray(), Files.readAllBytes(path))
        assertEquals("no copy is made for a save that changes nothing", listOf("note.md"), names(folder))
    }

    @Test
    fun anEditIsSavedAndTheRestOfTheFileStaysByteForByte() = runBlocking {
        val folder = folder()
        val path = folder.resolve("note.md")
        Files.write(path, source.toByteArray())
        val note = EinkNote(NoteFile(path))
        val state = editable(note.open()).state

        val at = state.text.indexOf("one") + 3
        state.typeAt(at, "!")
        assertEquals(EinkNote.Status.Saved, note.save(state))

        val saved = String(Files.readAllBytes(path))
        assertEquals(source.replace("* one\r\n", "* one!\r\n"), saved)
        assertArrayEquals("the file as it was is kept beside it", source.toByteArray(), Files.readAllBytes(folder.resolve("note.md.before-edit")))
        // Saving again without a further edit writes nothing.
        assertEquals(EinkNote.Status.NothingToSave, note.save(state))
    }

    @Test
    fun aSavedNoteOpensAsItWasLeft() = runBlocking {
        val folder = folder()
        val path = folder.resolve("note.md")
        Files.write(path, "# Title\n\n- [ ] task\n".toByteArray())
        val note = EinkNote(NoteFile(path))
        val state = editable(note.open()).state
        state.toggleCheckbox(state.text.indexOf("task"))
        assertEquals(EinkNote.Status.Saved, note.save(state))
        assertEquals("# Title\n\n- [x] task\n", String(Files.readAllBytes(path)))

        val again = editable(EinkNote(NoteFile(path)).open()).state
        assertEquals(state.text, again.text)
        assertEquals(state.spans.toList(), again.spans.toList())
    }

    @Test
    fun aFileThatDoesNotExistIsANewNote() = runBlocking {
        val folder = folder()
        val path = folder.resolve("new.md")
        val note = EinkNote(NoteFile(path))
        val opened = editable(note.open())
        assertNotNull(opened.notice)
        assertEquals("", opened.state.text)
        opened.state.typeAt(0, "first words")
        assertEquals(EinkNote.Status.Saved, note.save(opened.state))
        assertEquals("first words", String(Files.readAllBytes(path)))
    }

    @Test
    fun aFileThatIsNotUtf8IsShownAndNeverSaved() = runBlocking {
        val folder = folder()
        val path = folder.resolve("latin1.md")
        val bytes = byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte(), 0x0A)   // "café" in Latin-1
        Files.write(path, bytes)
        val opened = EinkNote(NoteFile(path)).open()
        assertTrue(opened is EinkNote.Opened.ReadOnly)
        opened as EinkNote.Opened.ReadOnly
        assertTrue(opened.reason, "byte 3" in opened.reason)
        assertTrue(opened.state.text.startsWith("caf"))
        assertArrayEquals(bytes, Files.readAllBytes(path))
        assertEquals(listOf("latin1.md"), names(folder))
    }

    @Test
    fun aFolderInPlaceOfTheFileFailsToOpen() = runBlocking {
        val folder = folder()
        val path = folder.resolve("folder.md")
        Files.createDirectory(path)
        val opened = EinkNote(NoteFile(path)).open()
        assertTrue(opened is EinkNote.Opened.Failed)
    }

    @Test
    fun aFileChangedByAnotherProgramIsNotOverwritten() = runBlocking {
        val folder = folder()
        val path = folder.resolve("note.md")
        Files.write(path, "as it was\n".toByteArray())
        val note = EinkNote(NoteFile(path))
        val state = editable(note.open()).state
        Files.write(path, "changed elsewhere\n".toByteArray())
        state.typeAt(state.text.length, "edited here")

        val status = note.save(state)
        assertTrue(status is EinkNote.Status.NotSaved)
        assertTrue("Another program" in (status as EinkNote.Status.NotSaved).reason)
        assertEquals("changed elsewhere\n", String(Files.readAllBytes(path)))
    }

    @Test
    fun halfACharacterIsNotSaved() = runBlocking {
        val folder = folder()
        val path = folder.resolve("note.md")
        Files.write(path, "text\n".toByteArray())
        val note = EinkNote(NoteFile(path))
        val state = editable(note.open()).state
        state.typeAt(state.text.length, "\uD83D")   // the first half of an emoji
        val status = note.save(state)
        assertTrue(status is EinkNote.Status.NotSaved)
        assertEquals("text\n", String(Files.readAllBytes(path)))
        assertFalse(Files.exists(folder.resolve("note.md.before-edit")))
    }

    @Test
    fun anOlderTextIsNotWrittenOverANewerOne() = runBlocking {
        val folder = folder()
        val path = folder.resolve("note.md")
        Files.write(path, "start\n".toByteArray())
        val note = EinkNote(NoteFile(path))
        val state = editable(note.open()).state

        state.typeAt(state.text.length, "one")
        val older = note.prepare(state).first!!
        state.typeAt(state.text.length, " two")
        val newer = note.prepare(state).first!!

        // The save made on leaving the screen gets to the file before the autosave that was waiting.
        assertEquals(EinkNote.Status.Saved, note.write(newer))
        assertEquals(EinkNote.Status.NothingToSave, note.write(older))
        assertEquals("start\none two", String(Files.readAllBytes(path)))
        // In their own order both are written.
        state.typeAt(state.text.length, " three")
        assertEquals(EinkNote.Status.Saved, note.saveNow(state))
        assertEquals("start\none two three", String(Files.readAllBytes(path)))
    }

    @Test
    fun savingOnLeavingTheScreenWritesOnTheCallingThread() = runBlocking {
        val folder = folder()
        val path = folder.resolve("note.md")
        Files.write(path, "- [ ] task\n".toByteArray())
        val note = EinkNote(NoteFile(path))
        val state = editable(note.open()).state
        assertEquals(EinkNote.Status.NothingToSave, note.saveNow(state))
        state.toggleCheckbox(state.text.indexOf("task"))
        assertEquals(EinkNote.Status.Saved, note.saveNow(state))
        assertEquals("- [x] task\n", String(Files.readAllBytes(path)))
    }

    @Test
    fun textPutInBehindTheEditorsBackIsNotSaved() = runBlocking {
        // An edit that goes around the editor's input handling leaves its styles where they
        // were, so the note would not read back as it shows. The guard refuses it.
        val folder = folder()
        val path = folder.resolve("note.md")
        val before = "Some **bold** text and a [link](https://example.com).\n"
        Files.write(path, before.toByteArray())
        val note = EinkNote(NoteFile(path))
        val state = editable(note.open()).state
        state.textFieldState.edit { replace(2, 2, "!!!!!!") }
        val status = note.save(state)
        assertTrue("$status", status is EinkNote.Status.NotSaved)
        assertEquals(before, String(Files.readAllBytes(path)))
        assertEquals(listOf("note.md"), names(folder))
    }

    @Test
    fun aNoteThatWouldNotReadBackIsRefusedInWords() {
        assertNull(EinkNote.refusal(SaveCheck.Matches))
        val text = EinkNote.refusal(SaveCheck.TextDiffers(3, "in the editor", "when reopened"))
        assertTrue(text!!, "in the editor" in text && "as it was" in text)
        assertTrue("formatting" in EinkNote.refusal(SaveCheck.StylesDiffer(emptyList(), emptyList()))!!)
        assertTrue("could not be read back" in EinkNote.refusal(SaveCheck.Unreadable(IllegalStateException("x")))!!)
    }

    @Test
    fun aLargeNoteOpensAndSavesUnchanged() = runBlocking {
        val folder = folder()
        val path = folder.resolve("large.md")
        val large = com.denser.hyphen.sample.files.BenchNotes.make(com.denser.hyphen.sample.files.BenchNotes.Kind.Styled, 150 * 1024)
        Files.write(path, large.toByteArray())
        val note = EinkNote(NoteFile(path))
        val state = editable(note.open()).state
        assertEquals(EinkNote.Status.NothingToSave, note.save(state))
        val at = com.denser.hyphen.sample.files.BenchNotes.typingPlace(state.text)
        state.typeAt(at, "x")
        assertEquals(EinkNote.Status.Saved, note.save(state))
        val saved = String(Files.readAllBytes(path))
        assertEquals(large.length + 1, saved.length)
    }
}
