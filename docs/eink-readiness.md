# Making Hyphen ready for an e-ink Markdown editor

> Baseline review of Hyphen 0.8.1-alpha01. It is kept as written, except that its two chart
> images were not available: their data is kept as text. Later documents in this folder refer
> to the fault numbers, rules and gates defined here.

Hyphen 0.8.1-alpha01 can carry an e-ink Markdown editor once four things change: it stops crashing and losing edits, it writes files back as they were, it lays out long notes in sections, and it draws GFM features it now shows as source. Do them in that order, because the first two protect the user’s files.

- **Crash:** typing `-[ ]` (a task with the space missing) crashes the editor, and so does opening a note that starts with it. A one-line guard fixed it in a scratch copy.
- **Saved files:** 99 of 728 GitHub spec examples came back different after open and save, and 57 of those changed meaning. Remembering how each style was written cut that to 9 and 6.
- **Speed:** a keystroke in a 150 KB note took 924 ms on a desktop JVM. Splitting the note into 4 KB sections brought it to 22 ms. Almost all of the delay is text layout, not parsing.
- **GFM:** alerts and math are mostly a mapping job, because the parser Hyphen uses already recognizes both. Tables are the largest piece. Footnotes need a new parser rule.
- **Testing:** Hyphen’s 214 tests all pass and catch none of these crashes or save faults. Two simple fuzzers found the crash, the lost edits and most of the rewriting in under a minute of running.

All timings are from a headless desktop run. Nothing here has been measured on an e-ink device or with an Android keyboard.

## What the editor has to do

These are proposed targets, set from the measurements in this document. The device limits are starting points to adjust after the first run on real hardware.

| Area           | Target                                                       | Today                                                        |
| -------------- | ------------------------------------------------------------ | ------------------------------------------------------------ |
| No crashes     | No input, typed or opened, throws                            | `-[ ]` crashes                                               |
| No lost edits  | The saved file always contains what the screen shows         | Fails for some edits to tables, rules, images and HTML blocks |
| Untouched text | Open and save changes no bytes                               | 629 of 728 spec examples identical                           |
| Edited text    | Only the edited paragraph can change                         | A save rewrites markers across the whole file                |
| Typing         | Under 50 ms per key on desktop at any note size; under 100 ms on the device | 41 ms at 10 KB, 168 ms at 50 KB, 924 ms at 150 KB (desktop)  |
| Idle screen    | No redraws while nothing happens                             | Met with cursor blinking off                                 |
| GFM            | Every item in the GFM section drawn, or shown as source on purpose | Tables, alerts, footnotes, math and Mermaid not drawn        |

Emoji shortcodes and raw HTML are out of scope. Both must still be saved unchanged.

## Crashes and saved files

Ten faults can crash the editor or change a note in ways the user did not intend. All were reproduced. The crash, the lost edits and faults 6 and 10 were also confirmed by typing into the published library’s text field.

| #    | Fault                                               | Example                                                      | Where                                    | Fix                                                          | Tried                                           |
| ---- | --------------------------------------------------- | ------------------------------------------------------------ | ---------------------------------------- | ------------------------------------------------------------ | ----------------------------------------------- |
| 1    | Crash while typing or opening                       | `-[ ] milk`                                                  | `HyphenGfmFlavour.kt:81`                 | Treat `[` as a checkbox only after a space                   | Yes: 0 crashes in about 1 million random files  |
| 2    | Edit missing from the saved file                    | Type at the end of a table’s header row, or inside `---`     | `HyphenTextState.kt:817`                 | Drop raw blocks in the re-read range when no Markdown is found there | Yes: this fault no longer appears in the fuzzer |
| 3    | Link text and address disagree                      | Edit `https` in a bare URL; the link keeps the old address   | `HyphenTextState.kt:817`                 | Discard a bare URL’s link before re-reading the line         | Yes: same result                                |
| 4    | Markers rewritten                                   | `__a__` becomes `**a**`, `_a_` becomes `*a*`                 | `MarkdownSerializer.kt:83`               | Keep the original markers (below)                            | Yes                                             |
| 5    | Link details dropped                                | `[a](url "Title")` loses its title; `<https://…>` loses its brackets; `[a](</my uri>)` stops being a link | `JetBrainsMarkdownEngine.kt:415`, `:453` | Keep the original markers (below)                            | Yes                                             |
| 6    | Style breaks on reopening                           | A space typed at the end of `*it*` saves `*it *`, which reopens with visible asterisks | `MarkdownSerializer.kt:49`               | Move spaces outside the markers; close and reopen styles at line breaks | No                                              |
| 7    | Non-breaking spaces become ordinary spaces          | `10 km` with a non-breaking space                            | `HyphenTextState.kt:1552`                | Use a private marker for the editor’s own trailing spaces instead of U+00A0 | No                                              |
| 8    | Windows line endings become Unix ones               | CRLF files                                                   | `HyphenTextState.kt:1840`                | Record the file’s line ending on open and restore it on save | No                                              |
| 9    | First heading not recognized                        | Files that start with a byte order mark                      | Parser input                             | Strip the mark on open and restore it on save                | No                                              |
| 10   | Typed marker characters change meaning on reopening | A backtick typed just before inline code is saved as part of the opening marker, so the code style is gone on reopening | MarkdownSerializer.kt:49                 | Escape a typed marker with a backslash when the saved text would read differently | No                                              |

### Keep the original markers

Hyphen removes Markdown markers from the text and writes standard ones back on save, so anything unusual in the file is lost. The fix is to store, with each style, the exact characters that opened and closed it and their position in the file. On save, a style that was not split or merged writes those characters back. New styles still get the standard markers.

A prototype of this, with fixes 2 and 3, changed the results on GitHub’s 728 spec examples as follows.

| Result after open and save   | Published | Prototype |
| ---------------------------- | --------- | --------- |
| Identical                    | 629       | 719       |
| Different text, same meaning | 42        | 3         |
| Different meaning            | 57        | 6         |

Four of the last six are fault 7, and the other two are code spans that contain backticks. The prototype fails one of Hyphen’s 214 tests, where Enter at the end of a heading carries the heading onto the next line. It needs a rule that an edit splitting a style drops its stored markers.

### Write untouched text back unchanged

Markers alone cannot promise that a save changes nothing else. The stronger rule is to keep the original source of every section (see Performance) and re-save it as is until the user edits that section. A fault in Hyphen’s save code can then reach only text the user was already working on.

### Guard the save in the app

Add these checks in the app now. They do not depend on any change to Hyphen.

1. Export with `MarkdownSerializer.serialize(state.text, spans)` instead of `toMarkdown()`, leaving out every raw block whose `rawMarkdown` differs from the text it covers. Tested on the published library: it recovered all 21 edits that `toMarkdown()` lost and changed nothing in the other 75.
2. Load the exported Markdown into a second `HyphenTextState` and export it again. If the two differ, keep the previous version alongside the new one.
3. Write to a temporary file, then rename it over the old one.
4. Keep the version from before the editing session until the user closes the note.
5. Catch exceptions from `setMarkdown` and open the note as plain text. This covers opening only; the typing crash needs fix 1.

The first check, as tested:

```kotlin
fun HyphenTextState.safeMarkdown(): String {
    val current = text
    val trusted = spans.filterNot { span ->
        val raw = span.style as? MarkupStyle.Passthrough ?: return@filterNot false
        span.end > current.length ||
            raw.rawMarkdown != current.substring(span.start, span.end)
    }
    return MarkdownSerializer.serialize(current, trusted)
}
```

It leaves mentions out of account, so add Hyphen’s own mention filter if the app uses them.

## Performance

Hyphen’s own code is fast. The delay comes from laying out the whole note again, with every style in it, on every keystroke.

**Chart: 4 KB sections keep typing at about 22 ms in a 150 KB note.** Median of 15 keystrokes after 6 warm-up keystrokes, 600 × 800 window, Compose 1.13.0 on a desktop JVM. Median time per keystroke in milliseconds, styled text, headless desktop run.

| Note size | Hyphen, whole note | Plain text field | Hyphen, 4 KB sections |
| --------- | ------------------ | ---------------- | --------------------- |
| 10 KB     | 40.9 ms            | 18.1 ms          |                       |
| 50 KB     | 168.4 ms           | 42.6 ms          | 24 ms                 |
| 150 KB    | 923.7 ms           | 114.9 ms         | 22.2 ms               |

### Where the time goes

| Part of one keystroke at 150 KB             | Time         |
| ------------------------------------------- | ------------ |
| Reading the edited line and updating styles | 4 ms         |
| Hyphen’s styling pass                       | 48 ms        |
| Laying out and drawing the styled text      | about 870 ms |
| Whole keystroke                             | 924 ms       |

With the styling pass turned off, the same note took 104 ms per key, and a plain text field took 115 ms. So no amount of tuning inside Hyphen makes one large text field fast enough. The note has to be split.

Lists and quotes add a second cost. In a list-heavy note the styling pass took 12 ms at 25 KB, 42 ms at 50 KB and 129 ms at 100 KB, so twice the text takes about three times as long. Each list, task and quote marker is replaced one at a time in the display text, and Compose tracks every replacement.

### Changes, in order of effect

1. **Split the note into sections.** Load each one into its own `HyphenTextState` and compose only the ones on screen. At 150 KB, sections of 2, 4, 8 and 16 KB took 16, 22, 34 and 50 ms per key. Start with 4 KB, split only at blank lines, and never split a fence, table, list or quote.
2. **Skip styling that has not changed.** Cache the styled result per section, and redo it only when its text or styles change.
3. **Replace markers in one pass.** Build the display text once instead of editing it marker by marker. With 4 KB sections the pass fell to 1 ms, so do this only if long lists are still slow.
4. **Parse off the main thread when opening.** Use the existing `setMarkdownAsync`, load the visible sections first and the rest afterwards.
5. **Save only what changed.** Export edited sections, reuse the original source for the others, and wait for a pause in typing. Avoid `onMarkdownChange` for autosave, because it exports the whole note after every change.
6. **Limit undo memory.** Hyphen keeps up to 50 copies of the full text and styles. Per-section history reduces each copy to a few kilobytes.

### What sections cost

A text selection cannot cross from one Compose text field to another. The section layer has to supply these itself:

- Backspace at the start of a section joins it to the one before, and a section that grows past the limit splits at a blank line.
- Arrow keys, Page Up and Page Down move the caret between sections.
- Undo and redo follow one order across the whole note. Hyphen’s `onCheckpoint`, `onUndo` and `onRedo` hooks allow this.
- Select all, copy and find work on the whole note, through app commands rather than the text field.
- Dragging a selection past the edge of a section stops at the edge. This is the main loss for the user, so test it with real notes before committing to a section size.

## GFM support

Hyphen keeps nearly all GFM intact in the file but draws only part of it. The JetBrains parser it uses (0.7.18) already recognizes alerts, math, `www.` links and table cells, so much of the work is to stop ignoring what the parser reports.

Small means using a result the parser already gives. Medium means a new parser rule or a new way of drawing. Large means a new editing component.

| Feature                                      | Today                                                       | Work needed                                                  | Size              |
| -------------------------------------------- | ----------------------------------------------------------- | ------------------------------------------------------------ | ----------------- |
| Tables                                       | Shown as source, with no grid, alignment or cell formatting | Table block (below)                                          | Large             |
| Task lists: `+ [ ]`, `1. [ ]`, inside quotes | No checkbox, though the parser marks one                    | Use the parser’s checkbox node instead of matching `-` and `*` by hand in `matchListLineSpan` | Small             |
| Task lists: extra space, `-  [x]`            | Plain bullet                                                | Same change                                                  | Small             |
| Strikethrough: single `~x~`                  | Plain text; the parser does not report it                   | New delimiter rule for one tilde, saved back as one tilde    | Medium            |
| Autolinks: `www.`                            | Recognized, then ignored in `handleGfmAutolink`             | Link it with `http://` added to the address only             | Small             |
| Autolinks: bare email                        | Not recognized                                              | New inline rule with a `mailto:` address                     | Medium            |
| Fenced code                                  | Works, including nested, unclosed and tilde fences          | Supply a `CodeHighlighter` that uses weight and italics, not color | Small             |
| Alerts                                       | Ordinary quote with a literal `[!NOTE]`                     | Alert style (below)                                          | Medium            |
| Footnotes                                    | Shown as source, not linked                                 | Footnote rule (below)                                        | Medium            |
| Math                                         | Plain text; `*x*` inside a formula turns italic             | Protect it first, then draw it (below)                       | Small, then large |
| Mermaid                                      | Code block                                                  | Keep as a code block, with an optional drawn view (below)    | Large             |
| Reference links                              | Shown as source                                             | Look up the definition and style the text as a link, keeping the source form on save | Medium            |
| Headings and lists inside quotes             | Quote only, no inner styling                                | Allow more than one block style per line                     | Medium            |
| Setext headings, indented code               | Turned off on purpose                                       | Leave off while editing; they are saved unchanged            | None              |

### Tables

Make a table its own section, drawn as a grid when the caret is elsewhere and opened for editing with a tap. Showing the source and the grid in the same text field would move the lines around the caret on every visit, which shows as flicker on e-ink.

- **Alignment:** read it from the delimiter row, and keep that row’s exact text on save.
- **Escaped pipes:** show `\|` as `|` in the grid, and write it back escaped. This applies inside code spans too.
- **Ragged rows:** draw missing cells as empty and hide extra ones, as GitHub does. Mark a row with hidden cells, and never delete them on save.
- **Cell formatting:** run Hyphen’s inline parser on each cell.
- **No delimiter row:** it stays text, which is correct. Offer a command that turns it into a table.
- **Wide tables:** page sideways by column rather than scrolling.
- **Editing:** change one cell at a time, and rewrite only the row that was edited.
- **Detection:** `classifyPassthrough` only calls a block a table if it starts with `|`. Use the parser’s node type, so tables without outer pipes count too.

### Alerts

Add the parser’s alert rule to `HyphenGfmFlavour` and a style with one of five types: note, tip, important, warning and caution. Draw a label and a side bar, and tell the types apart by the label and an icon, because color will not show on most e-ink screens. Keep the `[!NOTE]` line in the text so the save is exact. Lowercase types work. An unknown type, or a title after the type, is an ordinary quote in this parser.

### Footnotes

The parser reports `[^1]` as a reference link and its definition as a link definition. Add a footnote rule that runs before the reference-link rule.

- Show the reference as a small raised number, in order of first use.
- Show a definition as a note with its label, including notes that run to several indented paragraphs.
- Tap a reference to go to the note, and tap the note’s label to go back.
- Keep plain `[1]` as it is. In GFM it is a reference link if `[1]: url` exists, and ordinary text if not.

Footnotes reach across sections, so the numbering belongs to the note, not to a section.

### Math

1. **Protect it now.** Add the JetBrains math rule ahead of emphasis and treat the result as a raw block. Underscores and asterisks in formulas are then left alone. In a check, `costs $5 and $10 today` was correctly not read as math.
2. **Draw it later.** Show a drawn formula when the caret is elsewhere. Render once to a black and white image and cache it by formula, size and font scale. The choice of renderer is open: it has to work offline on Android.

### Mermaid

Mermaid’s own renderer is JavaScript, so drawing it means a WebView or a native renderer for a few diagram types. Start with the code block. If diagrams matter, add a separate full-screen view that draws one diagram on request, which keeps a browser engine out of the typing path.

## E-ink behavior

Hyphen is already quiet on screen. With cursor blinking off it redrew nothing in 5 seconds of idling, and a jump to a new position drew once. The remaining work is mostly configuration in the app.

| Item                  | What to do                                                   | Where                    |
| --------------------- | ------------------------------------------------------------ | ------------------------ |
| Cursor                | Set `LocalCursorBlinkEnabled` to false around the editor, as `RisoTextField` does | App                      |
| Checkbox press effect | Hyphen fades a circle in and out over 120 and 180 ms. Supply `CheckboxStyle.content` with a plain black and white box, which skips it | App                      |
| Colors                | Defaults use blue links and translucent gray and yellow backgrounds. Set black text, underlined links, bordered code and quotes, and no tints | App, `HyphenStyleConfig` |
| Highlight             | Replace the yellow pill with an outline or underline         | App                      |
| Scrolling             | A parent that scrolls drew five times per move. Page through sections instead, with the template’s paging and hardware keys | App                      |
| Suggestion list       | It scrolls with an animation. Leave mentions off, or supply a custom list | App                      |
| Link popup and dialog | Replace with Riso components through the interaction settings | App                      |
| Hidden markers        | Code fences and rules reveal their source when the caret enters. The text keeps its size, so only those lines redraw | No change                |
| Save and status       | Show “Saved” once after a pause, not on every key            | App                      |

Paging and sections should share one layout: a page shows whole sections where they fit, and turning a page changes the sections on screen once. Keep the caret’s section loaded while the user pages away, so that returning to it is instant.

## Testing

Hyphen’s 214 tests run 91% of the lines in its parsing and editing code but catch only 59% of faults planted there. They check examples, not rules. The gap is widest where the lost edits come from: in `SmartParseRange.kt`, which decides what to re-read after an edit, they catch 16%.

The repository also has no workflow that runs tests. Its two workflows publish the library and the site.

### Rules to check

Every kind of test below checks the same seven rules. Write them once as a shared function.

1. Nothing throws.
2. Open and save returns the same bytes.
3. Saving, reopening and saving again returns the same file.
4. After any edit, the editor matches a fresh editor loaded from its own export: same text, same styles.
5. Every raw block exports exactly the text on screen.
6. An edit changes only its own paragraph in the file.
7. Undo returns the earlier text, styles and export exactly, and redo reverses it.

### Property tests and fuzzing

Generate small notes from Markdown pieces, apply random edits, and check the rules after each one. Call `processMarkdownInput` inside `TextFieldState.edit`, with no screen. That ran about 10,000 edits a second here, far faster than typing through the real text field. It can reach caret positions a user cannot, so confirm each finding in the real field before calling it a user-facing bug.

A first version ran for 25 seconds on the published code and on the prototype. The share is of generated notes, and each run of up to six edits stops at its first failure. The input is hostile on purpose, so these are not rates a user would see.

| First rule broken             | Published (58,136 notes) | Prototype (76,360 notes) |
| ----------------------------- | ------------------------ | ------------------------ |
| Crash                         | 0.4%                     | 0                        |
| Raw block exports old text    | 8.5%                     | 0                        |
| Bare URL links elsewhere      | 12.9%                    | 0                        |
| Second save differs           | 1.1%                     | 0.1%                     |
| Styles change after reopening | 8.7%                     | 6.9%                     |
| Text changes after reopening  | 12.0%                    | 11.5%                    |

A later run sorted what remains in the prototype. At least 28% is a typed marker character next to a style (fault 10), 19% is a space or line break at a style’s edge (fault 6), and 11% involves headings. The other 42% still needs sorting.

- **Property tests:** Kotest Property 6.3.0 supports multiplatform code, so the tests can sit beside Hyphen’s own. Print the seed, shrink each failure, and save it as a permanent fixture.
- **Coverage-guided fuzzing:** Jazzer 0.30.0 on the JVM, one target for opening bytes as a file and one for a script of edits. Start it from the corpus below and run it nightly.
- **Model test for sections:** apply the same edits to a sectioned note and to one unsectioned note, and compare the exports. This is the main safety net for splitting and joining.
- **Extreme input:** 500 repeats of nested emphasis, or 2,000 nested quotes, overflowed a 1 MB stack. Cap the nesting depth and show deeper text as source. Brackets, backticks, long lines and wide tables up to 2,000 repeats opened in under 0.2 seconds.

### Corpus tests

| Corpus                                                       | Size           | Checks                                                       |
| ------------------------------------------------------------ | -------------- | ------------------------------------------------------------ |
| [GitHub’s GFM spec files](https://github.com/github/cmark-gfm/tree/master/test) | 728 examples   | Rules 1 to 3; same HTML before and after in commonmark-java 0.33.0 |
| The GFM fixtures written for this review                     | 55             | Rules 1 to 5, and the expected styles for each               |
| Real notes and READMEs, with permission                      | Start with 200 | Rules 1 to 3 and opening time                                |
| Saved failures from the fuzzers                              | Grows          | All rules, on every change                                   |

Add fixtures the spec lacks: alerts, footnotes, math, CRLF, byte order marks, non-breaking spaces, right-to-left text, emoji, and combining characters. Keep the list of known failures in the repository, and fail the build when a listed case starts passing or a new one fails.

You must consider each of these, with a goal to have a large comprehensive test set:

- https://raw.githubusercontent.com/remorses/mdastic/main/docs/test-suites.md
- https://github.com/google/oss-fuzz/blob/master/docs/advanced-topics/corpora.md
- https://github.com/github/cmark-gfm
- https://github.com/markdific/markdown-compatibility-test

### Mutation tests

PIT 1.31.1 planted 2,750 faults in the parsing and editing code, and the run took under 4 minutes. It ran on a JVM copy of the sources, not through Hyphen’s own multiplatform build.

| File                         | Faults planted | Caught |
| ---------------------------- | -------------- | ------ |
| `SmartParseRange.kt`         | 141            | 16%    |
| `TriggerMentionScanner.kt`   | 153            | 44%    |
| `HyphenTextState.kt`         | 948            | 54%    |
| `JetBrainsMarkdownEngine.kt` | 387            | 59%    |
| `MarkdownSerializer.kt`      | 90             | 62%    |
| `SpanManager.kt`             | 126            | 67%    |

Aim for 80% in these files, leaving out mentions if the app does not use them. Some planted faults come from code the Kotlin compiler adds, so review survivors rather than chasing 100%. Run it weekly and on changes to these files.

### Other tests

- **Keyboard:** replay composing text, autocorrect, swipe typing, suggestions and voice input on Android. Hyphen has no Android test for these, and multi-character replacements take a different path through its code.
- **Screenshots:** every feature in light and high-contrast themes, at 100% and 200% text size, left to right and right to left. Use the template’s existing screenshot checks.
- **Redraw count:** fail if an idle editor redraws, or if one keystroke draws more than an agreed number of times.
- **Speed:** time a keystroke at 10, 50 and 150 KB with styled, list-heavy and table-heavy notes. Compare against a stored baseline on the same machine, and run Macrobenchmark on a device before release.
- **Interrupted saves:** stop the process between each step of a save, then check that either the old or the new file is complete.
- **Accessibility:** TalkBack reads headings, checkbox states, links and table cells. Every action works from a hardware keyboard.
- **Device:** ghosting, full refreshes, page keys, sleep during editing, and low storage.

### When each runs

| When             | What                                                         | Time limit                |
| ---------------- | ------------------------------------------------------------ | ------------------------- |
| Every change     | Unit, corpus, saved failures, 30 seconds of property tests, screenshots | 10 minutes                |
| Every night      | Jazzer, long property runs, speed comparison                 | 2 hours                   |
| Every week       | Mutation tests                                               | 30 minutes                |
| Before a release | Device, keyboard, accessibility and interrupted-save checks  | By hand, with a checklist |

## Order of work

**Diagram: files are protected before speed or new features.** Five phases, with a gate after each.

1. **Protect files.** Fix faults 1 to 3, add the save guard, and run the seven rules and the corpus on every change. Time a keystroke on the target device, to confirm how much it needs sections.
   *Gate: no crash and no lost edit in an overnight fuzzing run.*
2. **Save exactly.** Fix faults 4 to 10: original markers, spaces, line endings, byte order marks and typed markers. Raise the share of planted faults caught to 80% in the parsing and saving code.
   *Gate: all 728 spec examples saved unchanged, or listed as accepted.*
3. **Split into sections.** Sections of about 4 KB, with splitting, joining, caret movement, undo and paging. Sections the user has not edited are saved from their original source.
   *Gate: under 50 ms per key at 150 KB on desktop, and under 100 ms on the device.*
4. **Draw GFM.** Small items first, then alerts, footnotes, reference links, protected math and tables. Drawn formulas and Mermaid come last, if they are wanted.
   *Gate: every GFM fixture drawn, or shown as source on purpose.*
5. **Prove it on the device.** Keyboards, accessibility, ghosting, page keys, interrupted saves and low storage. Passing this checklist is the gate for release.

The task list fixes and the math protection from phase 4 are small enough to go in earlier.

### Fork or upstream

Keep all work and PR's in the fork.

## Open decisions

| Decision                                     | Recommendation                                               | What would change it                                         |
| -------------------------------------------- | ------------------------------------------------------------ | ------------------------------------------------------------ |
| Target device and Android version            | Pick one device now and time a keystroke on it in phase 1    | Nothing; the speed targets depend on it                      |
| Longest note to support                      | Design for 150 KB                                            | If notes stay under about 10 KB, phase 3 can wait            |
| Exact saves, or tidy but equivalent Markdown | Exact, because notes may be shared with other tools or kept in Git | If only this app reads the files, fault 4 matters less       |
| Selection that stops at a section edge       | Accept it, with whole-note copy and find                     | If users often drag across long passages, try larger sections first |
| Table editing                                | Grid with one cell edited at a time                          | If tables are rare, a button that switches between grid and source is much less work |
| Drawn math and Mermaid                       | Leave out of the first release                               | If notes depend on them, choose the renderers before phase 3 |

## Not yet verified

- **Device behavior:** nothing ran on an e-ink screen, on Android, or with an Android keyboard. Right-to-left text was not tested either.
- **Sections:** only typing speed was measured. Splitting, joining, caret movement and shared undo have not been built.
- **Alerts and math:** the JetBrains parser was checked on its own. Turning its rules on inside Hyphen has not been tried.
- **Faults 6 to 10:** the fixes are proposals. With fixes 1 to 5 in place, about 18% of the fuzzer’s hostile notes still reopened differently.
- **Prototype:** it is a scratch copy with one failing test, not code ready to merge.
- **Hyphen’s issue tracker:** it was not searched, so some of these faults may already be reported. Nothing has been filed.
- **Renderers:** no offline Android renderer for math or Mermaid has been evaluated.

## Decisions taken after this review

The open decisions above were settled before work started. Where they differ from the recommendations, this table wins.

| Topic | Decision |
| --- | --- |
| Device | Onyx Boox; model and Android version still to be recorded |
| Scope | All five phases. Math is protected but not drawn. Mermaid stays a code block |
| Sections | A design document and a headless, tested core; no section UI yet |
| App | Not built yet; a guide is written for it and a test screen in the Android sample stands in |
| Exact saves | Untouched top-level blocks are written back from their original source, and edited blocks keep their original markers |
| Edit unit | An edit may rewrite only its enclosing top-level block; a whole list, quote, table or fence is one block |
| Tables | Read-only grid with a source toggle, not a cell editor |
| File kinds | YAML front matter, Obsidian syntax and GitHub READMEs must save unchanged; front matter, wiki-links, embeds and `%%` comments are shown as protected source |
| Mentions | Not used by the e-ink editor |
| Compose | Upgraded from 1.10.1 to 1.13.0 before any other change |
| Corpus | Pinned downloads only; nothing third-party is committed |
| Test targets | Every suite on desktop JVM, common tests as Android unit tests, JS and Wasm compile only |
| CI | Checks on pull requests; fuzzing, speed and mutation runs are started by hand |
| Phase 2 gate | Normal save identical on all 728; forced re-save identical on at least 719 with the rest listed as accepted; editing one block leaves every other block unchanged |
| Phase 3 gate | Sectioned and unsectioned notes export the same under fuzzing, and a desktop harness reproduces about 22 ms per key at 150 KB |
| Phase 5 | An e-ink test screen in the Android sample and a Macrobenchmark module |
