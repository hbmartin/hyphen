package com.denser.hyphen.sample.android.eink

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.denser.hyphen.state.HyphenTextState

/**
 * A note that is open on the screen: its editor, whether it may be saved, and the words
 * of the status line.
 *
 * Every function here is called on the thread the editor is used on.
 */
class EinkSession(
    val name: String,
    private val note: EinkNote,
    val state: HyphenTextState,
    /** Why the note cannot be saved, or null when it can. */
    val readOnly: String?,
    notice: String?,
) {
    /**
     * The words in the status line. They change when the note is first edited after a save
     * and once more when it has been saved: two changes of the screen for a stretch of
     * writing, however long it is.
     */
    var status: String by mutableStateOf(readOnly ?: notice ?: "")
        private set

    /** Counts the edits, to know whether the note was edited again while it was being saved. */
    private var edits = 0
    private var savedAt = 0

    /** Whether the note holds an edit that is not in its file. */
    val hasUnsavedEdits: Boolean get() = readOnly == null && edits != savedAt

    /** The note was edited. */
    fun edited() {
        if (readOnly != null) return
        edits++
        status = EDITED
    }

    /** Saves the note if it was edited since it was last saved. The file is written off this thread. */
    suspend fun save() {
        if (!hasUnsavedEdits) return
        val at = edits
        finish(at, note.save(state))
    }

    /** As [save], with the file written on this thread: for when the screen is being left. */
    fun saveNow() {
        if (!hasUnsavedEdits) return
        finish(edits, note.saveNow(state))
    }

    /** Says that the note can be typed into; for the benchmark, which waits for these words. */
    fun ready() {
        status = EinkEditorActivity.READY_TO_TYPE
    }

    private fun finish(at: Int, result: EinkNote.Status) {
        when (result) {
            EinkNote.Status.Saved, EinkNote.Status.NothingToSave -> {
                savedAt = at
                // An edit made while the file was being written keeps the line at "Edited".
                if (edits == at) status = SAVED
            }
            is EinkNote.Status.NotSaved -> status = "Not saved. ${result.reason}"
        }
    }

    companion object {
        const val EDITED = "Edited"
        const val SAVED = "Saved"
    }
}
