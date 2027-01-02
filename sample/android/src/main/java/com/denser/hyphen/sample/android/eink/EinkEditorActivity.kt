package com.denser.hyphen.sample.android.eink

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.denser.hyphen.sample.files.BenchNotes
import java.io.File

/**
 * An editor screen for an e-ink device: a stand-in for the app that is still to be built.
 *
 * It opens one Markdown file from the app's notes folder, shows it with the library's
 * e-ink styles and a cursor that does not blink, turns pages with the device's page keys,
 * and saves after a pause in the writing and when the screen is left, through the save
 * guard and the file steps of `:sample:files`.
 *
 * Start it from the launcher, or with a note's name:
 *
 * ```
 * adb shell am start -n com.denser.hyphen.sample/.android.eink.EinkEditorActivity --es note todo.md
 * ```
 *
 * Notes are the `.md` files in `Android/data/com.denser.hyphen.sample/files/notes`.
 */
class EinkEditorActivity : ComponentActivity() {

    /** The note that is open, to save it when the screen is left. */
    private var open: EinkSession? = null

    /** Turns a page; set by the screen while a note is showing. */
    private var turnPage: ((forward: Boolean) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.WHITE, Color.WHITE),
            navigationBarStyle = SystemBarStyle.light(Color.WHITE, Color.WHITE),
        )
        val folder = notesFolder()
        val start = startNote(intent, folder)
        setContent {
            EinkEditorScreen(
                folder = folder,
                start = start,
                onOpened = { open = it },
                onPager = { turnPage = it },
            )
        }
    }

    /**
     * The device's page keys turn pages, whichever part of the screen has the focus. Boox
     * devices send page-up and page-down from their side buttons, or the volume keys when
     * set so; both are taken here, so the volume cannot be changed from this screen.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val forward = when (event.keyCode) {
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN -> true
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_VOLUME_UP -> false
            else -> return super.dispatchKeyEvent(event)
        }
        val turn = turnPage ?: return super.dispatchKeyEvent(event)
        // One page for one press: a key held down does not run through the note.
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) turn(forward)
        return true
    }

    override fun onStop() {
        // The pause the autosave waits for may never come once the screen is left.
        open?.saveNow()
        super.onStop()
    }

    private fun notesFolder(): File {
        val folder = File(getExternalFilesDir(null) ?: filesDir, "notes")
        folder.mkdirs()
        return folder
    }

    /** The note to open first: the one named in [intent], a generated one for timing, or `note.md`. */
    private fun startNote(intent: Intent?, folder: File): StartNote {
        val kind = intent?.getStringExtra(EXTRA_BENCH_KIND)?.let(BenchNotes::kindOf)
        if (kind != null) {
            val kb = intent.getIntExtra(EXTRA_BENCH_KB, 10).coerceIn(1, 1024)
            val name = "bench-${kind.name.lowercase()}-$kb.md"
            // Written afresh each time, so that every run types into the same note.
            File(folder, name).writeText(BenchNotes.make(kind, kb * 1024))
            File(folder, "$name.before-edit").delete()
            return StartNote(name, forTiming = true)
        }
        val named = intent?.getStringExtra(EXTRA_NOTE)?.takeIf(::isNoteName)
        return StartNote(named ?: DEFAULT_NOTE, forTiming = false)
    }

    companion object {
        /** The name of the note to open: a `.md` file in the notes folder. */
        const val EXTRA_NOTE = "note"

        /** Opens a generated note for timing: `styled`, `listheavy` or `tableheavy`. */
        const val EXTRA_BENCH_KIND = "bench.kind"

        /** The size of the generated note in kilobytes. */
        const val EXTRA_BENCH_KB = "bench.kb"

        /** Shown in the status line once a note opened for timing can be typed into. */
        const val READY_TO_TYPE = "Ready to type"

        const val DEFAULT_NOTE = "note.md"

        /** A note's name is a plain file name ending in `.md`: nothing outside the notes folder is opened. */
        fun isNoteName(name: String): Boolean =
            name.endsWith(".md") && name.length > 3 && !name.startsWith(".") &&
                name.none { it == '/' || it == '\\' || it == '\u0000' }
    }
}

/** The note the screen opens first. */
class StartNote(val name: String, val forTiming: Boolean)
