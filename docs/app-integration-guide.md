# Building an e-ink Markdown editor on Hyphen

What an app has to do around the library so that notes are never damaged and the screen changes as little as possible. Every part of it is in this repository as working code: the checks in the library, the file steps in `:sample:files`, and a whole screen in `:sample:android` (`EinkEditorActivity`). The screen stands in for the app that is still to be built. Copy from it.

| Part | Where | Tested by |
| --- | --- | --- |
| Checks before a save | `HyphenTextState.checkSave`, `MarkdownBytes` (library) | `SaveGuardTest`, fixtures, fuzzing |
| A signal for each edit | `HyphenTextState.editsFlow` (library) | `EditsFlowTest` |
| Styles, cursor, checkbox for e-ink | `HyphenStyleConfig.eink()`, `cursorBlink`, `CheckboxStyle.plain()` (library) | `EinkStyleTest`, `SteadyCaretFieldTest`, `RedrawCountTest`, screenshots |
| Page turns | `HyphenPaging`, `ScrollState.pageDown` (library) | `HyphenPagingTest`, `PagingFieldTest` |
| Writing a file safely | `NoteFile` (`:sample:files`) | `InterruptedSaveTest`, `NoteFileTest` |
| Opening and saving a note | `EinkNote`, `EinkSession` (`:sample:android`) | `EinkNoteTest`, `EinkSessionTest` |
| The screen | `EinkEditorActivity`, `EinkEditorScreen` (`:sample:android`) | `EinkEditorScreenTest` runs the activity on the JVM; not run on a device yet |
| Keystroke time on a device | `:benchmark` | built in CI; to be run on the Boox |

## 1. Opening a file

Read the bytes, not a string. A string has already lost what was not valid text.

```kotlin
val bytes = noteFile.read() ?: return newNote()
val text = when (val decoded = MarkdownBytes.decode(bytes)) {
    is MarkdownBytes.Decoded.Text -> decoded.text
    is MarkdownBytes.Decoded.NotUtf8 -> return showReadOnly(bytes)   // never save this note
}
val state = HyphenTextState("")
state.setMarkdownAsync(text)            // reads off the main thread
if (state.toMarkdown() != text) return showReadOnly(state)
```

Three rules:

1. **A file that is not UTF-8 is shown and never saved.** Decoding it loosely puts a replacement mark where each bad byte was, and a save would write those marks over the bytes.
2. **A note that does not write back as its file is shown and never saved.** The library writes every untouched block from the file's own characters, so this check passes for every one of the more than 13,000 inputs in the test corpus. It is there for the file nobody has seen yet. Without it the first save would rewrite the file whatever the user typed.
3. **A file that cannot be read as Markdown opens as plain text.** `state.parseFailure` is then not null. Such a note can be edited and saved; nothing in it is styled. One case is decided before the parser runs: a line that opens more than 2,000 quotes and list items gives a `MarkdownTooDeepException`, because the parser's memory grows with the square of that depth (16 MB at 2,000, 240 MB at 8,000; 25,000 `>` on one line ran a 4 GB heap out).

The text handed to the state is the file as it is: byte order mark, `\r\n` line ends, front matter, Obsidian links and comments. Do not normalize anything first. `toMarkdown()` gives them all back.

## 2. Saving

### What to check

```kotlin
val markdown = state.toMarkdown()
val bytes = when (val encoded = MarkdownBytes.encode(markdown)) {
    is MarkdownBytes.Encoded.Bytes -> encoded.bytes
    is MarkdownBytes.Encoded.NotText -> return refuse()       // half a character
}
when (state.checkSave(markdown)) {
    SaveCheck.Matches -> write(bytes)
    else -> refuse()                                            // leave the file as it is
}
```

`checkSave` reads `markdown` again as a file would be read and compares the result with the editor: same text, same styles. If they differ, the file on disk would not show what the user sees, and the old file is better than that. Say so on screen and write nothing. The note stays in memory, and the next save is checked again.

Both calls run on the thread the editor is used on, one right after the other, so that the text and the check are of one moment. `checkSave` costs what opening the note costs. That is too much for every key and unnoticed after a pause.

The check is not a formality. Of 12,735 recorded states reached by random edits on generated notes, it passed 12,451 and refused 284: 190 where the text would read back differently and 94 where a style would. Random edits reach odd corners far more often than a writer does, but a writer will reach some. The guard turns each of them into "not saved, file unchanged" in place of a file that shows something else when it is opened again.

### When to save

Do not use `onMarkdownChange` or `markdownFlow` for saving. Both write the whole note out at every key. Use `editsFlow`, which emits once per change of text or style, nothing for a caret that moves, and serializes nothing:

```kotlin
state.editsFlow.collectLatest {
    delay(2_000)          // started again by every further edit
    save(state)
}
```

Save at once when the screen is left (`onStop`). The pause may never come.

Two saves can overlap: the one after a pause, and the one made on leaving. Number the texts as they are taken and never write an older one over a newer one. `EinkNote.prepare` and `EinkNote.write` do this.

### Writing the file

`NoteFile` in `:sample:files` is plain JVM code with no Android in it. Its steps, in order:

| Step | What happens | If it stops here |
| --- | --- | --- |
| Compare with disk | The file is read and compared with what this session last read or wrote. | Nothing was written. |
| Copy | Before the first overwrite of a session, the file is copied to `<name>.before-edit` through a temporary file, flushed and renamed. | The note is untouched. |
| Write new | The new bytes go to a hidden temporary file in the same folder. | The note is untouched. A leftover temporary file is removed at the next read. |
| Flush | `FileChannel.force(true)`: the bytes are on the storage, not in a cache. | As above. |
| Replace | One atomic rename over the note. | The note is the old file or the new one, whole. |
| Flush folder | So that the rename itself survives a power cut. | The note is whole either way. |
| Read back | The file is read and compared with what was meant to be written. | The save is reported as failed. |

`InterruptedSaveTest` stops a save before each step, for a first and a later save, and checks that the note is a whole old or whole new file, that the copy is whole, and that the next session opens and saves normally.

Things to know:

- **It needs a real path.** A `content://` document from the system file picker cannot be renamed over, so none of the steps above hold for it. On a Boox, an app with the "all files" permission can open notes in shared storage by path. If the app must take `content://` documents, it can only copy them in and out, and should say that an interrupted save can then leave half a file.
- **A file changed by another program is not overwritten.** `save` returns `ChangedOnDisk`. This matters for a folder that a sync program also writes to. Ask the user; `save(bytes, overwriteChanges = true)` is the answer "keep mine".
- **A rename that is not atomic is refused**, not replaced by a copy. Some network and FAT volumes cannot do one.
- **The copy is one per session.** `<name>.before-edit` holds the file as it was when the session first changed it. Decide in the app when to delete it.
- **A save that changes nothing writes nothing**, and makes no copy.

## 3. E-ink settings

Every change of the screen is a refresh the reader sees, and grey is dithered. The settings below remove every change the user did not ask for.

```kotlin
HyphenBasicTextEditor(
    state = state,
    textStyle = TextStyle(fontSize = 18.sp, color = Color.Black),
    styleConfig = HyphenStyleConfig.eink(),
    cursorBrush = SolidColor(Color.Black),
    cursorBlink = false,
    showDefaultSuggestionsPopup = false,
    interactions = hyphenInteractions {
        links = LinkInteractions(defaultUi = false, onLongPress = { it.edit(); true })
    },
)
```

| Setting | What it does | Measured (desktop, 3 s of frames) |
| --- | --- | --- |
| `cursorBlink = false` | The editor draws a steady bar where the cursor is. | Idle: 0 screen changes. With a blinking cursor: 6. |
| `HyphenStyleConfig.eink()` | No text colour, no grey fill. Links are underlined, code and highlights have an outline, a code block has a border, a quote has a bar. | Under 6% mid-grey pixels in the screenshots, all from letter edges. |
| `CheckboxStyle.plain()` (part of the preset) | A drawn square with a tick and no press animation. | A tap: 1 screen change. The default checkbox: 16. |
| No code-block buttons (part of the preset) | The fence lines are shown as text, with no language chip or copy button. | |
| `showDefaultSuggestionsPopup = false`, no trigger configs | No pop-up list while typing. | |
| `links.defaultUi = false` | No drop-down menu on a link. | |
| One key | | 1 screen change. |
| One page turn | | 1 screen change. |

Around the editor, in the app:

- **No ripple.** Use `clickable(interactionSource = null, indication = null)`.
- **No overscroll stretch.** `CompositionLocalProvider(LocalOverscrollFactory provides null)`.
- **No window animation.** `android:windowAnimationStyle` set to `@null` in the activity's theme.
- **No dialog windows.** A dialog dims the page behind it, which repaints all of it twice. The sample puts its link form in the page, where the page bar was.
- **No progress indicator while typing.** Show "Saved" once, after the pause. The sample's status line changes twice for a stretch of writing: to "Edited" at the first key and to "Saved" after the save.
- **Other text fields blink too.** `BasicTextField` cannot be told not to. The sample hides that cursor with `cursorBrush = SolidColor(Color.Unspecified)` and draws a steady bar (`PlainField` in `EinkEditorScreen.kt`).

A tap on a reference link or a footnote mark does nothing unless the app says so:

```kotlin
passthrough = passthrough.copy(onTap = { it.followReference() || it.jumpToFootnote() })
```

Code blocks are shown in one weight unless a highlighter is set. `monochromeCodeHighlighter` in `:sample:shared` uses bold and italic and no colour.

## 4. Page turns

A finger scroll redraws the page many times on its way. A page turn redraws it once.

```kotlin
var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
val scroll = rememberScrollState()

HyphenBasicTextEditor(state, scrollState = scroll, onTextLayout = { layout = it() })

// on the page-down key or button:
scope.launch { scroll.pageDown(layout) }
```

`HyphenPaging` works from the text's own layout. A page ends with the last line that is shown whole, and the next page starts with the line after it. No line is cut at the top of a page and none is skipped. A line taller than the page (a large picture, one day) is moved through by the page's height. The last page shows the end of the note. `HyphenPaging.position` gives "page 3 of 12".

For the device's page keys, take them in `Activity.dispatchKeyEvent`, before any view sees them. The text field would otherwise move the caret. The sample takes `KEYCODE_PAGE_UP` and `KEYCODE_PAGE_DOWN`, and the volume keys, since Boox side buttons can be set to send either. One press turns one page; a key held down does not run through the note.

Two limits:

- The editor must have no padding above its text inside the scrolled area, so that the scroll value and the layout measure from the same place.
- A page turn does not move the caret. The next key typed goes where the caret is, and the field scrolls back to it. Tap the page first.

A swipe still scrolls the field smoothly. Turning a swipe into one page turn is not built.

## 5. Long notes

One text field lays out its whole text at every key. Measured on the build machine, per key:

| Note | 10 KB | 50 KB | 150 KB |
| --- | --- | --- | --- |
| Styled, one field | 29 ms | 79 ms | 295 ms |
| List-heavy, one field | 20 ms | 122 ms | 898 ms |
| Table-heavy, one field | 17 ms | 53 ms | 151 ms |
| Styled, sections of 4 KB | 20 ms | 15 ms | 14 ms |

The screen in the sample uses one field. That is fine up to about 50 KB and slow beyond. For long notes the library has `HyphenDocument`: the note in sections of about 4 KB, each with its own state, saved as the same file, with one undo order. It is tested without a screen. The screen that shows sections one under the other is still to be built; `docs/section-layer-design.md` describes it. Page turns and sections fit together: a page shows the sections that are on it.

## 6. Timing a keystroke on the Boox

`:benchmark` opens a generated note in `EinkEditorActivity`, puts the caret in a sentence near the middle, and presses 15 letter keys 400 ms apart, five times over. The notes are the ones the desktop benchmark uses.

```bash
./gradlew :benchmark:connectedBenchmarkAndroidTest
```

One kind or size only:

```bash
./gradlew :benchmark:connectedBenchmarkAndroidTest -Pandroid.testInstrumentationRunnerArguments.hyphen.kinds=styled -Pandroid.testInstrumentationRunnerArguments.hyphen.sizes=150
```

The device needs USB debugging. The results are printed and written as JSON under `benchmark/build/outputs/connected_android_test_additional_output/`. Read `frameDurationCpuMs`: the time the app needed to handle a key and draw the page again. P50 is the usual key, P90 the slow ones. It does not include the time the panel itself takes to change, which depends on the refresh mode set for the app on the device.

The target is under 100 ms at P50 for a 150 KB styled note. If one field does not reach it, that is the measurement the section screen is to be built on.

Not run yet. Fill in:

| | |
| --- | --- |
| Device model | |
| Android version | |
| Refresh mode for the app | |
| Commit | |

| Note | Size | P50 ms | P90 ms | P99 ms | Frames |
| --- | --- | --- | --- | --- | --- |
| Styled | 10 KB | | | | |
| Styled | 50 KB | | | | |
| Styled | 150 KB | | | | |
| List-heavy | 10 KB | | | | |
| List-heavy | 50 KB | | | | |
| List-heavy | 150 KB | | | | |
| Table-heavy | 10 KB | | | | |
| Table-heavy | 50 KB | | | | |
| Table-heavy | 150 KB | | | | |

## 7. Trying the screen

Install the sample and start "Hyphen E-ink" from the launcher, or:

```bash
adb shell am start -n com.denser.hyphen.sample/.android.eink.EinkEditorActivity --es note todo.md
```

Notes are the `.md` files in `Android/data/com.denser.hyphen.sample/files/notes` on the device. Copy real notes there over USB. "Notes" on the page bar lists them. A long press on a link opens the link form.

The screen has not been run on a device or an emulator: this build machine has neither. `EinkEditorScreenTest` starts the real activity on the JVM (Robolectric) with real files and checks that its parts work together: a note is shown without its markers, typing is saved after the pause and the line says "Edited" and then "Saved", leaving the screen saves at once, the page keys and buttons turn pages and a held key turns only one, a long press on a link opens the form and "Done" changes the file, a file that is not UTF-8 cannot be typed into and is left alone, the list opens another note, and a note for timing says when it is ready. That says nothing about how the panel looks or how fast it is.

## 8. What the app still has to decide

- **Where notes live**, and so whether they can be opened by path (section 2).
- **What to do with `.before-edit` copies.**
- **What to show when a save is refused.** The sample shows one line of text. An app should also offer "save a copy beside it".
- **Tables.** A table is drawn as a grid and is not edited in the grid. It turns into its source while the caret is in it. `TableStyle(showGrid = false)` always shows the source.
- **A toolbar.** The sample has none. Every style can be typed as Markdown, and `state.toggleStyle`, `toggleCheckbox`, `undo` and `redo` are there for buttons.
- **The section screen** for notes over about 50 KB (section 5).
