package com.denser.hyphen.sample.files

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * A save is stopped before each of its steps, as by a crash or a flat battery, and the
 * note must then be the old file or the new file, whole. Nothing in between may carry the
 * note's name.
 */
class InterruptedSaveTest {

    /** Thrown from the hook to play a crash: the save does not get to clean up after it. */
    private class Stop(val step: SaveStep) : RuntimeException("stopped before $step")

    private val old = "# Note\n\nThe text as it was.\n".repeat(40).toByteArray()
    private val new = "# Note\n\nThe text as it is now, which is longer.\n".repeat(60).toByteArray()
    private val newer = "# Note\n\nA third text.\n".toByteArray()

    private fun folder(): Path = Files.createTempDirectory("interrupted-save")

    private fun names(folder: Path): List<String> =
        Files.list(folder).use { files -> files.map { it.fileName.toString() }.sorted().toList() }

    /** The steps a save goes through from this state, found by letting one run. */
    private fun stepsOfASave(firstOfSession: Boolean): List<SaveStep> {
        val folder = folder()
        val path = folder.resolve("note.md")
        Files.write(path, old)
        val seen = ArrayList<SaveStep>()
        val file = NoteFile(path) { seen += it }
        file.read()
        if (!firstOfSession) {
            assertEquals(SaveOutcome.Saved, file.save(newer))
            seen.clear()
        }
        assertEquals(SaveOutcome.Saved, file.save(new))
        return seen
    }

    @Test
    fun theFirstSaveOfASessionGoesThroughEveryStepInOrder() {
        assertEquals(SaveStep.entries.toList(), stepsOfASave(firstOfSession = true))
    }

    @Test
    fun aLaterSaveMakesNoSecondCopy() {
        val copySteps = setOf(SaveStep.WriteCopy, SaveStep.FinishCopy, SaveStep.FlushCopy, SaveStep.NameCopy)
        assertEquals(SaveStep.entries.filter { it !in copySteps }, stepsOfASave(firstOfSession = false))
    }

    /**
     * Stops a save before [step] and checks what is on the disk, then lets the next session
     * open and save the note.
     *
     * @param firstOfSession whether the stopped save is the session's first, which also
     *   keeps a copy of the file as it was
     */
    private fun stopBefore(step: SaveStep, firstOfSession: Boolean) {
        val where = "stopped before $step, ${if (firstOfSession) "first" else "later"} save"
        val folder = folder()
        val path = folder.resolve("note.md")
        val other = folder.resolve("other.md")
        Files.write(path, old)
        Files.write(other, "another note".toByteArray())

        var armed = false
        val file = NoteFile(path) { if (armed && it == step) throw Stop(it) }
        assertContentEquals(old, file.read())
        // What the note held when the save that is stopped began, and at the session's start.
        var before = old
        if (!firstOfSession) {
            assertEquals(SaveOutcome.Saved, file.save(newer), where)
            before = newer
        }

        armed = true
        val stopped = try {
            file.save(new)
            false
        } catch (stop: Stop) {
            assertEquals(step, stop.step)
            true
        }
        assertTrue(stopped, "$where: the save reaches the step")

        // The note is one of the two texts, whole.
        val onDisk = Files.readAllBytes(path)
        val replaced = step > SaveStep.Replace
        assertContentEquals(if (replaced) new else before, onDisk, "$where: the note")

        // The copy, once it carries its name, is the whole file as it was when the session
        // began. It is never half a file.
        if (Files.exists(file.copy)) {
            assertContentEquals(old, Files.readAllBytes(file.copy), "$where: the copy of the file as it was")
        }
        val copyExpected = !firstOfSession || step > SaveStep.NameCopy
        assertEquals(copyExpected, Files.exists(file.copy), "$where: whether the copy exists")

        // Nothing else in the folder was touched, and nothing half written has a name
        // that another program would read as a note.
        assertContentEquals("another note".toByteArray(), Files.readAllBytes(other), where)
        val leftovers = names(folder) - listOf("note.md", "note.md.before-edit", "other.md")
        assertTrue(leftovers.all { it.startsWith(".note.md.") && it.endsWith(".tmp") }, "$where: left behind $leftovers")

        // The next session reads what is there, clears up, and saves.
        val next = NoteFile(path)
        assertContentEquals(onDisk, next.read(), where)
        val expected = if (copyExpected) listOf("note.md", "note.md.before-edit", "other.md") else listOf("note.md", "other.md")
        assertEquals(expected, names(folder), "$where: leftovers are cleared when the note is read")
        val third = "A text written after the stop.\n".toByteArray()
        assertEquals(SaveOutcome.Saved, next.save(third), where)
        assertContentEquals(third, Files.readAllBytes(path), where)
        assertContentEquals(onDisk, Files.readAllBytes(next.copy), "$where: the next session keeps the file as it found it")
    }

    @Test
    fun aFirstSaveStoppedBeforeAnyStepLeavesAWholeNote() {
        for (step in SaveStep.entries) stopBefore(step, firstOfSession = true)
    }

    @Test
    fun aLaterSaveStoppedBeforeAnyStepLeavesAWholeNote() {
        val copySteps = setOf(SaveStep.WriteCopy, SaveStep.FinishCopy, SaveStep.FlushCopy, SaveStep.NameCopy)
        for (step in SaveStep.entries) if (step !in copySteps) stopBefore(step, firstOfSession = false)
    }

    @Test
    fun aSaveStoppedHalfWayThroughWritingHasWrittenOnlyBesideTheNote() {
        val folder = folder()
        val path = folder.resolve("note.md")
        Files.write(path, old)
        val file = NoteFile(path) { if (it == SaveStep.FinishNew) throw Stop(it) }
        file.read()
        try {
            file.save(new)
            fail("the save was to stop")
        } catch (_: Stop) {
        }
        val half = Files.readAllBytes(folder.resolve(".note.md.new.tmp"))
        assertEquals(new.size / 2, half.size, "half of the new text is in the file beside the note")
        assertContentEquals(new.copyOf(new.size / 2), half)
        assertContentEquals(old, Files.readAllBytes(path), "the note is the old text")
        assertContentEquals(old, Files.readAllBytes(file.copy))
    }

    @Test
    fun aStepThatFailsIsReportedAndTheNoteStaysWhole() {
        for (step in SaveStep.entries) {
            val folder = folder()
            val path = folder.resolve("note.md")
            Files.write(path, old)
            var armed = true
            val file = NoteFile(path) { if (armed && it == step) throw IOException("no space left on device") }
            file.read()

            val outcome = assertIs<SaveOutcome.Failed>(file.save(new), "failing at $step")
            assertEquals(step, outcome.step)
            assertEquals("no space left on device", outcome.cause.message)
            val replaced = step > SaveStep.Replace
            assertContentEquals(if (replaced) new else old, Files.readAllBytes(path), "failing at $step: the note")
            assertTrue(names(folder).none { it.endsWith(".tmp") }, "failing at $step: nothing half written stays")

            // The same object saves once the fault is gone.
            armed = false
            val again = file.save(newer)
            assertEquals(SaveOutcome.Saved, again, "saving again after a failure at $step")
            assertContentEquals(newer, Files.readAllBytes(path))
            assertNotNull(Files.readAllBytes(file.copy))
            assertContentEquals(old, Files.readAllBytes(file.copy), "after a failure at $step the copy is the file as it was")
        }
    }

    @Test
    fun aFolderThatIsGoneFailsTheSaveWithoutThrowing() {
        val folder = folder()
        val path = folder.resolve("gone").resolve("note.md")
        val file = NoteFile(path)
        assertEquals(null, file.read())
        val outcome = assertIs<SaveOutcome.Failed>(file.save(new))
        assertEquals(SaveStep.WriteNew, outcome.step)
        assertFalse(Files.exists(path))
    }
}
