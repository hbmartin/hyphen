package com.denser.hyphen.sample.files

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * One step of a save, in the order they happen. A save can be stopped before any of them,
 * by a crash, a flat battery or a full disk, and the file must then be either the old
 * one or the new one, whole.
 */
enum class SaveStep {
    /** Reads the file to see that no other program changed it since it was read here. */
    CompareWithDisk,

    /** The first save of a session only: the file as it was is written next to it. */
    WriteCopy,
    FinishCopy,
    FlushCopy,
    NameCopy,

    /** The new text is written to a file of its own in the same folder. */
    WriteNew,
    FinishNew,

    /** The new file's bytes are forced to the disk before it takes the note's name. */
    FlushNew,

    /** The new file takes the note's name in one step; until then the old file is untouched. */
    Replace,

    /** The folder is forced to the disk, so that the new name outlives a power cut. */
    FlushFolder,

    /** The note is read back and compared with what was to be saved. */
    ReadBack,
}

/** How a save ended. */
sealed interface SaveOutcome {
    /** The file now holds the new bytes. */
    data object Saved : SaveOutcome

    /** The file already held exactly these bytes. Nothing was written. */
    data object Unchanged : SaveOutcome

    /**
     * Another program changed the file since it was read here, or removed it. Nothing was
     * written: the user decides which text to keep. [NoteFile.save] with
     * `overwriteChanges = true` saves anyway.
     */
    data object ChangedOnDisk : SaveOutcome

    /**
     * A step failed. The note's file is whole: it is the old one, unless [step] comes after
     * [SaveStep.Replace], when it is the new one.
     */
    data class Failed(val step: SaveStep, val cause: IOException) : SaveOutcome
}

/**
 * A note's file, saved so that it is never half written.
 *
 * A save writes the new text to a file of its own in the same folder, forces it to the
 * disk and only then gives it the note's name, which the file system does in one step. The
 * old file is not opened for writing at any point. Before the first save of a session the
 * file as it was is kept next to the note, under [copy], so that a session that went wrong
 * can be undone by hand.
 *
 * It needs a real path in a folder the app may write to. A document that Android's file
 * picker hands out as a `content://` address cannot be saved this way: such a document
 * has no folder to write a second file into and no rename.
 *
 * Not for use from two threads at once.
 *
 * @param path the note's file
 * @param beforeStep called before each step; a test stops the save by throwing from it
 */
class NoteFile(
    val path: Path,
    private val beforeStep: (SaveStep) -> Unit = {},
) {
    private val folder: Path = path.toAbsolutePath().parent
    private val name: String = path.fileName.toString()

    /** Where the file as it was before this session's first save is kept. */
    val copy: Path = folder.resolve("$name.before-edit")

    /** The bytes last read from or saved to the file here; null while there is no file. */
    private var known: ByteArray? = null
    private var wasRead = false
    private var copyMade = false

    /**
     * The file's bytes, or null when there is no such file yet. What an earlier save left
     * behind when it was stopped is cleared away first.
     */
    @Throws(IOException::class)
    fun read(): ByteArray? {
        removeLeftovers()
        val bytes = readOrNull(path)
        known = bytes
        wasRead = true
        return bytes
    }

    /**
     * Saves [bytes] as the note.
     *
     * @param overwriteChanges saves even when another program changed the file since it
     *   was read here. The file as that program left it is then what [copy] keeps, if this
     *   is the session's first save.
     */
    fun save(bytes: ByteArray, overwriteChanges: Boolean = false): SaveOutcome {
        var step = SaveStep.CompareWithDisk
        var temp: Path? = null
        var replaced = false
        try {
            beforeStep(step)
            if (!wasRead) {
                removeLeftovers()
                wasRead = true
                known = readOrNull(path)
            }
            val onDisk = readOrNull(path)
            if (!sameBytes(onDisk, known)) {
                if (!overwriteChanges) return SaveOutcome.ChangedOnDisk
                known = onDisk
            }
            if (onDisk != null && onDisk.contentEquals(bytes)) return SaveOutcome.Unchanged

            if (!copyMade && onDisk != null) {
                temp = folder.resolve(".$name.copy.tmp")
                writeWhole(temp, onDisk, SaveStep.WriteCopy, SaveStep.FinishCopy, SaveStep.FlushCopy) { step = it }
                step = SaveStep.NameCopy
                beforeStep(step)
                moveInOneStep(temp, copy)
                temp = null
            }
            copyMade = true

            temp = folder.resolve(".$name.new.tmp")
            writeWhole(temp, bytes, SaveStep.WriteNew, SaveStep.FinishNew, SaveStep.FlushNew) { step = it }
            step = SaveStep.Replace
            beforeStep(step)
            moveInOneStep(temp, path)
            temp = null
            replaced = true
            known = bytes

            step = SaveStep.FlushFolder
            beforeStep(step)
            flushFolder()

            step = SaveStep.ReadBack
            beforeStep(step)
            val back = readOrNull(path)
            if (back == null || !back.contentEquals(bytes)) {
                throw IOException("$path does not read back as it was saved")
            }
            return SaveOutcome.Saved
        } catch (failure: IOException) {
            // The note's own file was never opened for writing: it is whole. Only the
            // file that was being written beside it is cleared away.
            temp?.let { runCatching { Files.deleteIfExists(it) } }
            if (!replaced) runCatching { known = readOrNull(path) }
            return SaveOutcome.Failed(step, failure)
        }
    }

    /** Writes [bytes] to the new file [target] and forces them to the disk. */
    private fun writeWhole(
        target: Path,
        bytes: ByteArray,
        write: SaveStep,
        finish: SaveStep,
        flush: SaveStep,
        at: (SaveStep) -> Unit,
    ) {
        at(write)
        beforeStep(write)
        Files.deleteIfExists(target)
        FileChannel.open(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { channel ->
            val half = bytes.size / 2
            writeAll(channel, ByteBuffer.wrap(bytes, 0, half))
            // A save can stop with the file half written. That file does not have the
            // note's name yet.
            at(finish)
            beforeStep(finish)
            writeAll(channel, ByteBuffer.wrap(bytes, half, bytes.size - half))
            at(flush)
            beforeStep(flush)
            channel.force(true)
        }
    }

    private fun writeAll(channel: FileChannel, buffer: ByteBuffer) {
        while (buffer.hasRemaining()) channel.write(buffer)
    }

    /**
     * Gives [from] the name [to], replacing a file of that name, in one step. Where the
     * file system cannot do that in one step the save fails and the old file stays: a move
     * in two steps could be stopped between them.
     */
    private fun moveInOneStep(from: Path, to: Path) {
        try {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (unsupported: AtomicMoveNotSupportedException) {
            throw IOException("The folder of $to cannot replace a file in one step", unsupported)
        }
    }

    /** Forces the folder's list of names to the disk. Not every file system can; that is no failure. */
    private fun flushFolder() {
        try {
            FileChannel.open(folder, StandardOpenOption.READ).use { it.force(true) }
        } catch (_: IOException) {
            // Windows, and some storage on Android, cannot open a folder this way.
        }
    }

    /** Clears away what a stopped save left in the folder: files only this class writes. */
    private fun removeLeftovers() {
        for (leftover in listOf(".$name.new.tmp", ".$name.copy.tmp")) {
            try {
                Files.deleteIfExists(folder.resolve(leftover))
            } catch (_: IOException) {
                // It is in nobody's way; the next save replaces it.
            }
        }
    }

    private fun readOrNull(file: Path): ByteArray? =
        try {
            Files.readAllBytes(file)
        } catch (_: NoSuchFileException) {
            null
        }

    private fun sameBytes(a: ByteArray?, b: ByteArray?): Boolean =
        if (a == null || b == null) a == null && b == null else a.contentEquals(b)
}
