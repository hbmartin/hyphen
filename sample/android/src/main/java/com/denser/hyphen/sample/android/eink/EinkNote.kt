package com.denser.hyphen.sample.android.eink

import com.denser.hyphen.sample.files.NoteFile
import com.denser.hyphen.sample.files.SaveOutcome
import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.state.MarkdownBytes
import com.denser.hyphen.state.SaveCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/**
 * A note's file and the editor that shows it: opening without changing a byte, and saving
 * only what will read back as what is on screen.
 *
 * Nothing here touches Android, so it is tested on the plain JVM.
 */
class EinkNote(private val file: NoteFile) {

    /** What opening the file gave. */
    sealed interface Opened {
        /**
         * The note can be edited and saved.
         *
         * @property notice something the user should know, such as that the file is new
         */
        class Editable(val state: HyphenTextState, val notice: String?) : Opened

        /** The note is shown and cannot be saved, because saving would change it; [reason] says why. */
        class ReadOnly(val state: HyphenTextState, val reason: String) : Opened

        /** The file could not be read at all. */
        class Failed(val reason: String) : Opened
    }

    /** How a save ended, in words for the status line. */
    sealed interface Status {
        data object Saved : Status

        /** The note is as the file already is. */
        data object NothingToSave : Status

        /** Nothing was written and the file is as it was. */
        data class NotSaved(val reason: String) : Status
    }

    /** The text of one moment, checked and ready to be written. */
    class Ready internal constructor(internal val bytes: ByteArray, internal val order: Long)

    private val taken = AtomicLong()
    private val lock = Any()
    private var written = 0L

    /** Reads the file and builds the editor's state for it. The file is read off the calling thread. */
    suspend fun open(): Opened {
        val bytes = try {
            withContext(Dispatchers.IO) { file.read() }
        } catch (failure: IOException) {
            return Opened.Failed("The file cannot be read: ${failure.message ?: failure.javaClass.simpleName}")
        }
        if (bytes == null) return Opened.Editable(HyphenTextState(""), "A new note. It is created when it is first saved.")

        val text = when (val decoded = MarkdownBytes.decode(bytes)) {
            is MarkdownBytes.Decoded.Text -> decoded.text
            is MarkdownBytes.Decoded.NotUtf8 -> {
                // Shown with a mark in place of what cannot be read. Saving that would
                // destroy the bytes, so the note is not saved.
                val shown = HyphenTextState("")
                shown.setMarkdownAsync(String(bytes, Charsets.UTF_8))
                return Opened.ReadOnly(shown, "This file is not UTF-8 text (byte ${decoded.offset}). It is shown and will not be saved.")
            }
        }

        val state = HyphenTextState("")
        state.setMarkdownAsync(text)
        // An unchanged note must save as the file it came from. Where it would not, the
        // editor would rewrite the file on the first save, whatever the edit: refuse.
        val unchanged = state.toMarkdown() == text
        return when {
            !unchanged -> Opened.ReadOnly(state, "This file would not be written back as it is. It is shown and will not be saved.")
            state.parseFailure != null -> Opened.Editable(state, "This file could not be read as Markdown. It is shown as plain text.")
            else -> Opened.Editable(state, null)
        }
    }

    /**
     * Takes what [state] shows and checks that it will read back as that. Returns the bytes to
     * write, or why the note is not saved.
     *
     * Call it on the thread the editor is used on, so that the text and the check are of one
     * moment. The check reads the note again, which costs what opening it costs; after a
     * pause in the writing that is not felt.
     */
    fun prepare(state: HyphenTextState): Pair<Ready?, Status.NotSaved?> {
        val markdown = state.toMarkdown()
        val bytes = when (val encoded = MarkdownBytes.encode(markdown)) {
            is MarkdownBytes.Encoded.Bytes -> encoded.bytes
            is MarkdownBytes.Encoded.NotText ->
                return null to Status.NotSaved("The text holds half a character at ${encoded.offset}, which no file can store.")
        }
        refusal(state.checkSave(markdown))?.let { return null to Status.NotSaved(it) }
        return Ready(bytes, taken.incrementAndGet()) to null
    }

    /**
     * Writes what [prepare] gave. May be called on any thread. A text taken earlier than one
     * already written is not written over it.
     */
    fun write(ready: Ready): Status = synchronized(lock) {
        if (ready.order < written) return Status.NothingToSave
        val outcome = file.save(ready.bytes)
        if (outcome == SaveOutcome.Saved || outcome == SaveOutcome.Unchanged) written = ready.order
        when (outcome) {
            SaveOutcome.Saved -> Status.Saved
            SaveOutcome.Unchanged -> Status.NothingToSave
            SaveOutcome.ChangedOnDisk ->
                Status.NotSaved("Another program changed this file. Nothing was written; open the note again to see its text.")
            is SaveOutcome.Failed ->
                Status.NotSaved("The file could not be written (${outcome.cause.message ?: outcome.step.name}). The file is as it was.")
        }
    }

    /** Saves what [state] shows, if it will read back as that. The file is written off the calling thread. */
    suspend fun save(state: HyphenTextState): Status {
        val (ready, refused) = prepare(state)
        if (ready == null) return refused!!
        return withContext(Dispatchers.IO) { write(ready) }
    }

    /** As [save], with the file written on the calling thread: for when the screen is being left. */
    fun saveNow(state: HyphenTextState): Status {
        val (ready, refused) = prepare(state)
        return if (ready == null) refused!! else write(ready)
    }

    companion object {
        /** Why a note that fails [check] is not saved, or null when it may be. */
        fun refusal(check: SaveCheck): String? = when (check) {
            SaveCheck.Matches -> null
            is SaveCheck.TextDiffers ->
                "Saved, this note would read back with other text near \"${check.inEditor.trim().take(24)}\". The file is as it was."
            is SaveCheck.StylesDiffer ->
                "Saved, this note would read back with other formatting. The file is as it was."
            is SaveCheck.Unreadable ->
                "Saved, this note could not be read back. The file is as it was."
        }
    }
}
