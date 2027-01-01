package com.denser.hyphen.state

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.text.TextRange
import com.denser.hyphen.model.MarkupStyleRange
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * The editor at one moment. Two snapshots are equal when they show the same thing: the
 * [ledger] travels with a snapshot so that undo restores it, but is not compared.
 */
internal class EditorSnapshot(
    val text: String,
    val selection: TextRange,
    val spans: List<MarkupStyleRange>,
    val ledger: BlockLedger? = null,
) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is EditorSnapshot && text == other.text && selection == other.selection && spans == other.spans)

    override fun hashCode(): Int = (text.hashCode() * 31 + selection.hashCode()) * 31 + spans.hashCode()
}

internal class HistoryManager(
    private val maxHistorySize: Int = 50,
    private val debounceMillis: Long = 500L
) {
    private val undoStack = mutableStateListOf<EditorSnapshot>()
    private val redoStack = mutableStateListOf<EditorSnapshot>()

    private var lastSaveTime: TimeMark? = null

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun isDebouncing(force: Boolean = false): Boolean {
        if (force) return false
        return lastSaveTime?.let { it.elapsedNow().inWholeMilliseconds < debounceMillis } ?: false
    }

    fun saveSnapshot(currentSnapshot: EditorSnapshot, force: Boolean = false) {
        val lastSnapshot = undoStack.lastOrNull()
        if (lastSnapshot == currentSnapshot) return

        val now = TimeSource.Monotonic.markNow()

        if (isDebouncing(force)) {
            lastSaveTime = now
            return
        }

        undoStack.add(currentSnapshot)
        redoStack.clear()
        lastSaveTime = now

        if (undoStack.size > maxHistorySize) {
            undoStack.removeAt(0)
        }
    }

    fun refreshDebounce() {
        lastSaveTime = TimeSource.Monotonic.markNow()
    }

    fun undo(currentState: EditorSnapshot): EditorSnapshot? {
        if (undoStack.isEmpty()) return null

        redoStack.add(currentState)
        val snapshot = undoStack.removeAt(undoStack.lastIndex)

        lastSaveTime = null
        return snapshot
    }

    fun redo(currentState: EditorSnapshot): EditorSnapshot? {
        if (redoStack.isEmpty()) return null

        if (undoStack.lastOrNull() != currentState) {
            undoStack.add(currentState)
        }
        val snapshot = redoStack.removeAt(redoStack.lastIndex)

        lastSaveTime = null
        return snapshot
    }

    fun clear() {
        undoStack.clear()
        redoStack.clear()
        lastSaveTime = null
    }
}