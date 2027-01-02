# Long notes in sections

A design for editing long notes at the speed of short ones. The part that needs no screen is built and tested. The part that puts it on screen is described here and still has to be built.

## Why

A Compose text field lays out all of its text after every key. Hyphen's own work per key is small; the layout is not. Measured on the build machine (headless desktop, 600 x 800, median of 15 keys after 6 warm-up keys, caret in the middle of the note):

| Note | Size | One text field | Plain text field, no Hyphen | Hyphen's code alone | Sections of 4 KB |
| --- | --- | --- | --- | --- | --- |
| Styled | 10 KB | 31 ms | 12 ms | 1.1 ms | 19 ms |
| Styled | 50 KB | 78 ms | 34 ms | 1.8 ms | 13 ms |
| Styled | 150 KB | 299 ms | 95 ms | 3.8 ms | 13 ms |
| List-heavy | 150 KB | 938 ms | | 4.2 ms | 13 ms |
| Table-heavy | 150 KB | 146 ms | | 4.4 ms | 10 ms |

Three things follow from the table:

- A plain text field with no editor code at all needs 95 ms per key at 150 KB. No change inside Hyphen can go below that with one field.
- Hyphen's own code is under 5 ms at every size. It is not where the time goes.
- With the note cut into sections and one field per section, a key costs what its section costs, whatever the length of the note. At 150 KB the note had 37 sections and only the 2 on screen were ever read.

The numbers come from `./gradlew :hyphen:keystrokeBench`. They are desktop numbers. The target on the e-ink device is under 100 ms per key at 150 KB, and it has to be measured there with the benchmark module of phase 5.

## What is built

Package `com.denser.hyphen.document`:

| Class | What it does |
| --- | --- |
| `SectionSplitter` | Cuts the text of a file into sections of about a given size, only where a cut is safe. |
| `HyphenDocument` | Holds the sections, gives each a `HyphenTextState` when it is first asked for, keeps the sections valid while they are edited, puts the file back together, and keeps one order of undo steps for the whole note. |
| `SectionCaret`, `DocumentMatch` | A place, or a found stretch, given as section and offset. |

`state/Seams.kt` holds the rule for where a note may be cut. Both the splitter and the document use it.

None of this draws anything. It is in the common source set and runs on every target.

### What a section is

A cut is allowed only at the left edge of a line, after an empty line, between two top-level blocks. It is never inside a list, a quote, a table or a code block, and never after a code block that was opened and not closed, because that block runs to the end of the note.

Two things follow, and the tests hold the code to both:

1. **The sections written one after the other are the file**, character for character. Nothing is added or taken away at a cut.
2. **A section read alone shows what it shows in the whole note.** Same text, same styles, same saved Markdown.

A section's text ends with the line ends that separate it from the next section. The end of one section and the start of the next are therefore the same place in the note: in `"One\n\n"` followed by `"para\n"`, offset 5 of the first section is offset 0 of the second. The layer on screen has to treat them as one caret place (see below).

A section that was never opened is kept as the text it came from and is saved as that text. Opening a 150 KB note reads only the sections that are shown.

### Keeping sections valid

An edit can take the ground from under a cut:

- The empty line before the cut is deleted, so two paragraphs become one.
- A list grows across it.
- Three backticks are typed above it, and a code block now runs to the end of the note.
- `%%` is typed, and a comment now runs to the next `%%`, which may be sections away. Typed further down, the same two characters close a comment that a `%%` above had left open.

What comes after the cut then reads differently, exactly as it would in one long text. `HyphenDocument` joins the sections the cut no longer separates. A section that has grown to twice the section size is cut again. Joined and cut sections get new state objects; `structureVersion` goes up so that a screen knows to read `sectionCount` and `section(i)` again.

There are two ways to make an edit, and the difference matters:

| | `apply(index) { state, shift -> … }` | `settle(index)` |
| --- | --- | --- |
| Use it for | Edits the app makes itself: toolbar commands, keys it handles, find and replace. | Edits that came through the section's own text field, which cannot be made a second time. |
| How | Makes the edit. If a cut broke, takes the edit back, joins the sections and makes it again in the joined section. | Joins the sections whose cut broke and reads the joined text again. |
| Result | Exactly what the same edit gives in one long text. | What a file holding the joined text opens as. |

`apply` runs its block a second time after a join, on another state, and after a join with the section before it with another offset: the `shift` argument is how far the section's text has moved and has to be added to every offset the block uses.

`settle` is the one a screen calls after each change a field reports. Reading the joined text again is a load, so it can differ from typing in one field in the ways a load differs: for example a marker typed a moment ago is now read as a style. Text that a newly opened code block takes in keeps its markers, as it does in one field.

Front matter is read only in the first section. A section further down that starts with `---` starts with a rule, as it does in the whole note. When the first section is joined or cut, whichever section stands first afterwards is the one that reads it.

`caretMovedTo(index)` tells the note that the caret is now in another section. The section it left forgets a style that was switched on for the next character. One field does the same when its caret moves. `apply` calls it itself; a screen calls it when the focus moves between fields.

### Undo

The sections keep no history of their own. Every undo step of every section is recorded in the document, with the joins and cuts that came with it. `undo()` takes back the latest step wherever it was made and returns where the caret belongs. `undo()` on a section's state, which is what the field's own Ctrl+Z calls, does the same thing.

Typing in one section within 500 ms shares a step, as it does in one field. Typing in another section starts a new step. A join or a cut is part of the step of the edit that caused it. At most 200 steps are kept.

### The whole note

| Call | Gives |
| --- | --- |
| `toMarkdown()` | The file. Sections not opened, or opened and not edited, are the text they came from. |
| `checkSave()` | The save check of every opened section, as one result. |
| `plainText()` | The text on screen of all sections. Reads every section. |
| `find(query, ignoreCase)` | Matches in order, each as section and offsets. Reads sections as it goes, so taking the first match does not read the whole note. |
| `locate(offset)`, `startOf(index)` | From a place in `plainText()` to a section and back. |
| `caretBelow(index)`, `caretAbove(index)` | Where the caret goes when it leaves a section downwards or upwards. |
| `loadSection(index)` | The state of a section, read off the calling thread. For sections about to come into view. |

## How it is tested

| Test | What it holds |
| --- | --- |
| `SeamsTest`, `SectionSplitterTest` | The rule for a cut, case by case. |
| `SectionCorpusTest` | Every GFM example, the compatibility document and every fixture in sections of one block and of a few: the sections are the file, and show and save what the whole note does. |
| `HyphenDocumentTest` | Reading on demand, joining and cutting, undo across sections, find and locate, the two ways to edit. |
| `SectionModelTest` | The model test. The same random note is held whole and in sections of several sizes, and the same random edits are made in both. After every edit the two have to show the same text and styles and save the same file, and undo has to restore both. |
| `EditorFuzzTest.editSectionedNote` | The same comparison with inputs chosen by the fuzzer. Started by hand. |
| `keystrokeBench` | The row "sections of 4 KB": each section in a text field of its own in a lazy column. |

The model test is the gate. Any way in which a sectioned note behaves differently from a whole one is a fault, with three exceptions that are decided and listed under "Limits".

## The layer on screen: still to build

The benchmark harness is the smallest version of it:

```kotlin
val document = remember(file) { HyphenDocument(markdown) }
document.structureVersion // read, so a join or a cut recomposes the list
LazyColumn {
    items(document.sectionCount) { index ->
        HyphenBasicTextEditor(state = document.section(index), modifier = Modifier.fillMaxWidth())
    }
}
```

That types at the speed in the table. What it does not do is the work that remains:

1. **One caret for the note.** Each field has its own focus and caret. The layer needs a note-level caret (`SectionCaret`) and has to move focus between fields:
   - The end of a section and the start of the next are one place, and the caret rests only in the second of them. Arrow right from the last place before the end of a section goes to offset 0 of the next section (`caretBelow`). Arrow left from offset 0 goes to the place before the end of the section above.
   - Arrow down on the last line of a section and arrow up on the first line of one change section and keep the horizontal position.
   - On a focus change call `caretMovedTo`.
2. **The empty last line.** A text field draws an empty line after a final line end. For every section but the last, that line is the first line of the next section and is drawn there too. The layer has to take one line height off the bottom of each such field, or the note shows an empty line too many at every cut.
3. **Keys at the edges.**
   - Backspace at offset 0 of a section deletes the last character of the section above: `apply(index, joinPrevious = true) { state, shift -> /* delete the character before shift */ }`.
   - Delete never happens at the end of a section that has a next one, because the caret does not rest there.
4. **After every change a field reports, call `settle(index)`.** If it returns another index, or `structureVersion` changed, the field that had the focus is gone: focus the returned section at the caret its state holds.
5. **Keep the scroll position across a join or a cut.** Item indexes change. Give the lazy list keys that follow the section objects, or correct the scroll offset after a change of `structureVersion`, so the line under the caret does not jump.
6. **One toolbar.** Toolbar commands go through `apply` on the section that holds the caret. The active styles come from that section's state.
7. **Read ahead.** Call `loadSection` for the sections next to the visible ones, so that reading a section never happens during a scroll.
8. **Select all, copy, find.** `plainText()`, `toMarkdown()` and `find` are the note-level calls. Select-all across fields has to be drawn by the layer; see the first limit below.
9. **Paging.** On e-ink the note is moved a page at a time and never scrolled. A page is a scroll of the lazy list by the height of the view, less one line, settled at a line boundary. Sections make this cheaper: only the sections on the new page are laid out. Page turns and sections are one piece of work and belong in the same layer.

### Tests the layer needs

- The model test again, with the edits sent through real fields: a note in one `HyphenBasicTextEditor` against the same note in the lazy column, same keys, same saved file.
- Caret movement across every kind of cut: arrow keys in all four directions and Backspace at the edge.
- A screenshot of a note in sections against the same note in one field: the same lines at the same heights.
- Focus and scroll position after a join and after a cut.
- The redraw count of one key: only the section typed in draws.

## Limits

**Decided:**

- **A selection stops at a section edge.** A drag or Shift+arrow selects inside one section. Select-all and copy of the whole note go through the note-level calls. This was accepted for the first version.
- **`settle` reads joined text again.** After a cut breaks, what was typed in the field is read as a file would be. `apply` is exact.
- **The caret's style memory ends at a section edge.** A style switched on for the next character is forgotten when the caret moves to another section, as it is when the caret moves in one field.

**Open:**

- **A code block opened above the rest of the note joins everything below it** into one section, because that is what the file now says. Until the closing fence is typed, that section is as slow as one field. A fix is to read the sections below with a note that they are inside a code block, without joining them.
- **Link definitions and footnotes belong to the note, not to a section.** A section alone finds only the definitions in its own text. `shareReferences()` collects the definitions and footnotes of every section and gives them to each, so that a reference is drawn as a link wherever its definition stands and footnotes are numbered through the note; `footnoteCounterpart(section, offset)` leads from a footnote to its other end in any section. Only the drawing depends on it: references stay in the text as they are written, so the saved file is the same with or without it. A screen has to call it after loading and after an edit that may have changed a definition. Doing that by itself, and cheaply, is still to build.
- **Section size.** 4 KB was chosen from the desktop numbers. The device may want smaller sections; the size is a constructor argument.
- **Spell checking, accessibility and the on-screen keyboard** each see one field at a time. What that means on the device is not known.
