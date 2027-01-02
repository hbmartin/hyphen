package com.denser.hyphen.sample.files

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NoteFileTest {

    private fun folder(): Path = Files.createTempDirectory("note-file")

    private fun names(folder: Path): List<String> =
        Files.list(folder).use { files -> files.map { it.fileName.toString() }.sorted().toList() }

    private fun bytes(text: String) = text.toByteArray(Charsets.UTF_8)

    @Test
    fun aNoteThatDoesNotExistYetIsCreatedWithoutACopy() {
        val folder = folder()
        val file = NoteFile(folder.resolve("new.md"))
        assertNull(file.read())
        assertEquals(SaveOutcome.Saved, file.save(bytes("first text")))
        assertContentEquals(bytes("first text"), Files.readAllBytes(file.path))
        assertEquals(listOf("new.md"), names(folder), "there was no file to keep a copy of")
    }

    @Test
    fun theSameBytesAreNotWrittenAgain() {
        val folder = folder()
        val path = folder.resolve("note.md")
        Files.write(path, bytes("text"))
        val seen = ArrayList<SaveStep>()
        val file = NoteFile(path) { seen += it }
        file.read()
        assertEquals(SaveOutcome.Unchanged, file.save(bytes("text")))
        assertEquals(listOf(SaveStep.CompareWithDisk), seen, "no file is written")
        assertEquals(listOf("note.md"), names(folder), "and no copy is made for a save that changes nothing")
    }

    @Test
    fun theCopyIsTheFileAsItWasWhenTheSessionBegan() {
        val folder = folder()
        val path = folder.resolve("note.md")
        Files.write(path, bytes("as it was"))
        val file = NoteFile(path)
        file.read()
        assertEquals(SaveOutcome.Saved, file.save(bytes("first edit")))
        assertEquals(SaveOutcome.Saved, file.save(bytes("second edit")))
        assertEquals(SaveOutcome.Saved, file.save(bytes("third edit")))
        assertContentEquals(bytes("third edit"), Files.readAllBytes(path))
        assertContentEquals(bytes("as it was"), Files.readAllBytes(file.copy), "later saves do not replace the copy")
        assertEquals(listOf("note.md", "note.md.before-edit"), names(folder))

        // The next session keeps the file as that session found it.
        val next = NoteFile(path)
        next.read()
        assertEquals(SaveOutcome.Saved, next.save(bytes("next session")))
        assertContentEquals(bytes("third edit"), Files.readAllBytes(next.copy))
    }

    @Test
    fun aFileChangedByAnotherProgramIsNotOverwritten() {
        val folder = folder()
        val path = folder.resolve("note.md")
        Files.write(path, bytes("as it was"))
        val file = NoteFile(path)
        file.read()
        // A sync tool writes the file while the note is open here.
        Files.write(path, bytes("changed elsewhere"))

        assertEquals(SaveOutcome.ChangedOnDisk, file.save(bytes("edited here")))
        assertContentEquals(bytes("changed elsewhere"), Files.readAllBytes(path), "nothing was written")
        assertEquals(listOf("note.md"), names(folder))
        // It keeps saying so until the user has decided.
        assertEquals(SaveOutcome.ChangedOnDisk, file.save(bytes("edited here")))

        assertEquals(SaveOutcome.Saved, file.save(bytes("edited here"), overwriteChanges = true))
        assertContentEquals(bytes("edited here"), Files.readAllBytes(path))
        assertContentEquals(bytes("changed elsewhere"), Files.readAllBytes(file.copy), "the other program's text is kept beside it")
        // From here on the file is known again.
        assertEquals(SaveOutcome.Saved, file.save(bytes("edited again")))
    }

    @Test
    fun aFileRemovedByAnotherProgramIsNotSilentlyWrittenBack() {
        val folder = folder()
        val path = folder.resolve("note.md")
        Files.write(path, bytes("as it was"))
        val file = NoteFile(path)
        file.read()
        Files.delete(path)
        assertEquals(SaveOutcome.ChangedOnDisk, file.save(bytes("edited here")))
        assertFalse(Files.exists(path))
        assertEquals(SaveOutcome.Saved, file.save(bytes("edited here"), overwriteChanges = true))
        assertContentEquals(bytes("edited here"), Files.readAllBytes(path))
    }

    @Test
    fun aFileThatAppearedWhereThereWasNoneIsNotOverwritten() {
        val folder = folder()
        val path = folder.resolve("note.md")
        val file = NoteFile(path)
        assertNull(file.read())
        Files.write(path, bytes("made elsewhere"))
        assertEquals(SaveOutcome.ChangedOnDisk, file.save(bytes("made here")))
        assertContentEquals(bytes("made elsewhere"), Files.readAllBytes(path))
    }

    @Test
    fun rereadingTakesTheFileAsItIsNow() {
        val folder = folder()
        val path = folder.resolve("note.md")
        Files.write(path, bytes("as it was"))
        val file = NoteFile(path)
        file.read()
        Files.write(path, bytes("changed elsewhere"))
        assertContentEquals(bytes("changed elsewhere"), file.read())
        assertEquals(SaveOutcome.Saved, file.save(bytes("edited on top of it")))
    }

    @Test
    fun aSaveWithoutAReadTakesTheFileOnDiskAsKnown() {
        val folder = folder()
        val path = folder.resolve("note.md")
        Files.write(path, bytes("as it was"))
        val file = NoteFile(path)
        assertEquals(SaveOutcome.Saved, file.save(bytes("edited")))
        assertContentEquals(bytes("edited"), Files.readAllBytes(path))
        assertContentEquals(bytes("as it was"), Files.readAllBytes(file.copy))
    }

    @Test
    fun everyByteIsWrittenAsGiven() {
        val cases = mapOf(
            "empty" to ByteArray(0),
            "windows line ends" to bytes("one\r\ntwo\r\n"),
            "byte order mark" to byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + bytes("# Title\n"),
            "a zero byte" to byteArrayOf(0x61, 0x00, 0x62),
            "not UTF-8" to byteArrayOf(0xC3.toByte(), 0x28, 0xFF.toByte(), 0xFE.toByte()),
            "no line end at the end" to bytes("last line"),
            "150 KB" to ByteArray(150 * 1024) { (it * 31 % 251).toByte() },
        )
        for ((what, content) in cases) {
            val folder = folder()
            val path = folder.resolve("note.md")
            Files.write(path, bytes("before"))
            val file = NoteFile(path)
            file.read()
            assertEquals(SaveOutcome.Saved, file.save(content), what)
            assertContentEquals(content, Files.readAllBytes(path), what)
            assertContentEquals(content, NoteFile(path).read(), what)
        }
    }

    @Test
    fun namesWithSpacesAndOtherScriptsAreSaved() {
        var tried = 0
        for (name in listOf("my note.md", "заметка.md", "הערה.md", "note", ".hidden.md", "a.b.c.markdown")) {
            val folder = folder()
            // A machine set up for ASCII file names only cannot hold the other scripts.
            val path = try {
                folder.resolve(name)
            } catch (_: java.nio.file.InvalidPathException) {
                continue
            }
            tried++
            Files.write(path, bytes("as it was"))
            val file = NoteFile(path)
            file.read()
            assertEquals(SaveOutcome.Saved, file.save(bytes("edited")), name)
            assertContentEquals(bytes("edited"), Files.readAllBytes(path), name)
            assertEquals(listOf(name, "$name.before-edit").sorted(), names(folder), name)
        }
        assertTrue(tried >= 4, "the plain names at least: $tried")
    }

    @Test
    fun twoNotesInOneFolderDoNotShareTheirFiles() {
        val folder = folder()
        val a = folder.resolve("a.md")
        val b = folder.resolve("b.md")
        Files.write(a, bytes("a as it was"))
        Files.write(b, bytes("b as it was"))
        val fileA = NoteFile(a).also { it.read() }
        val fileB = NoteFile(b).also { it.read() }
        assertEquals(SaveOutcome.Saved, fileA.save(bytes("a edited")))
        assertEquals(SaveOutcome.Saved, fileB.save(bytes("b edited")))
        assertContentEquals(bytes("a edited"), Files.readAllBytes(a))
        assertContentEquals(bytes("b edited"), Files.readAllBytes(b))
        assertContentEquals(bytes("a as it was"), Files.readAllBytes(fileA.copy))
        assertContentEquals(bytes("b as it was"), Files.readAllBytes(fileB.copy))
        assertEquals(listOf("a.md", "a.md.before-edit", "b.md", "b.md.before-edit"), names(folder))
    }

    @Test
    fun whatAStoppedSaveLeftIsClearedWhenTheNoteIsRead() {
        val folder = folder()
        val path = folder.resolve("note.md")
        Files.write(path, bytes("as it was"))
        Files.write(folder.resolve(".note.md.new.tmp"), bytes("half of a te"))
        Files.write(folder.resolve(".note.md.copy.tmp"), bytes("half of a co"))
        // A file of another program that only looks alike stays.
        Files.write(folder.resolve(".note.md.swp"), bytes("an editor's own"))
        val file = NoteFile(path)
        assertContentEquals(bytes("as it was"), file.read())
        assertEquals(listOf(".note.md.swp", "note.md"), names(folder))
    }

    @Test
    fun aRelativePathIsSavedInItsOwnFolder() {
        val folder = folder()
        val path = folder.resolve("sub/../note.md")
        Files.createDirectories(folder.resolve("sub"))
        Files.write(folder.resolve("note.md"), bytes("as it was"))
        val file = NoteFile(path)
        file.read()
        assertEquals(SaveOutcome.Saved, file.save(bytes("edited")))
        assertContentEquals(bytes("edited"), Files.readAllBytes(folder.resolve("note.md")))
        assertTrue(Files.exists(file.copy))
    }
}
