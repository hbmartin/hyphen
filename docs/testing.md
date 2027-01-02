# Testing Hyphen

The editor holds people's notes, so the tests are built around one question: after opening, editing and saving, is the file what the user meant? This page says what is checked, where the inputs come from, and how to run each part.

The faults these tests were built to find are listed in [eink-readiness.md](eink-readiness.md).

## Quick start

```bash
./gradlew :hyphen:desktopTest
```

```bash
./gradlew :hyphen:testAndroidHostTest
```

The first runs everything that runs on a pull request: unit tests, the corpus, fixtures, saved failures, a short random test, the real-field replay and the redraw count. It takes about a minute after the first download. The second runs the shared tests again as Android unit tests.

## The seven rules

Every test that applies edits checks the same rules, in `hyphen/src/commonTest/kotlin/com/denser/hyphen/testing/EditorRules.kt`.

| # | Rule | What breaking it looks like |
| --- | --- | --- |
| 1 | Nothing throws: open, each edit, save, undo, redo | The app crashes |
| 2 | Open and save gives back the same file | A file changes just by being opened |
| 3 | Save, reopen, save gives the same file again | The file keeps changing on every save |
| 4 | After any edit, the editor equals a fresh editor loaded from its own save | What you see is not what was saved |
| 5 | Every raw block (table, code fence, rule) saves exactly the text on screen | An edit is missing from the saved file |
| 6 | An edit changes only its own top-level block in the saved file, and moving the caret changes nothing | Text you did not touch is rewritten |
| 7 | Undo restores text, styles and save exactly; redo reverses it | Undo leaves the note in a third state |

Rule 2 is checked in two modes. **Normal** is what a user gets: `toMarkdown()`, which writes every block that was not touched from the characters the file had. **Forced** is `toMarkdownRewritingEveryBlock()`, which writes every block as if it had been edited, so it measures the code that writes Markdown rather than the copy. A file that is identical in Normal mode and differs in Forced mode is safe until the block that differs is edited.

A top-level block is a paragraph, or a whole list, quote, table or fence: the text between blank lines that the parser treats as one unit.

Three details of how the rules compare:

- **Rule 4 compares what a save can hold.** Emphasis over a line end, over the spaces at its ends or over a list marker is saved as emphasis on the words alone, and reads back that way. The comparison first reduces both sides to that form (`MarkdownSerializer.asSaved`), so the difference does not count. A style that is lost, added or moved to other words does.
- **Rule 4 ignores which characters carry a backslash.** `\*` in a file is a star on screen. The mark on it (`MarkupStyle.Escaped`) is not a style anyone sees, so it is left out; if a character lost its backslash and became a marker, the text or the styles differ and the rule breaks on those.
- **Rule 6 asks the editor where the edit lands.** `savedRangeOf` gives the place in the saved file of the block that holds the edit; everything before and after it must be byte for byte what it was.

## How edits are applied

Tests describe edits as a script, one edit per line:

```
insert 5 "x"
backspace 12
enter 40
style 0 7 Bold
checkbox 3
select 18 18
undo
```

The edit kinds are `insert`, `delete`, `replace`, `ime` (a keyboard replacing a range, as autocorrect does), `backspace`, `enter`, `tab`, `shifttab`, `style`, `checkbox`, `clear`, `codeblock`, `select`, `undo` and `redo`. Positions are offsets in the text on screen.

Two things run a script:

- **The headless driver** (`EditorDriver`) calls the same functions the text field calls, with no screen. It runs tens of thousands of cases a minute, so the random tests use it.
- **The real text field** (`FieldSession`) is the actual editor drawn off screen at 600 × 800. The caret is placed through the field's own selection action, text arrives as typed text, and keys arrive as key presses.

`RealFieldReplayTest` runs scripts through both and compares them after every step. That is what lets a failure found headless be called something a user can reach. It already found one thing the driver had wrong: the real field runs its input filter when the caret moves, and that alone can change the saved file.

The driver can still put the caret where a user cannot, inside a marker the field draws as one glyph. Each saved failure records whether the real field reproduces it (`userReachable`).

## Where the inputs come from

| Tier | What | Inputs | Rules | Runs |
| --- | --- | --- | --- | --- |
| A | The GFM specification, extensions and regression file from `github/cmark-gfm` | 728 | 1–3 in both modes, meaning check, one edit per line for rules 1, 5, 6 | every pull request |
| A-extra | Other cmark-gfm test files | 22 | 1–3 | every pull request |
| B | Other parsers' test suites, through `remorses/mdastic` | 12,223 | 1–3 | every pull request |
| C | `markdific/markdown-compatibility-test`, whole and by section | 31 | 1–3, one edit per line | every pull request |
| D | Our own fixtures | 103 | 1–5, and what is drawn | every pull request |
| E | Saved failures | 30 | all seven, exact save where given | every pull request |
| F | Real public documents | 200 of 1,906 | 1–3, opening time | every pull request; all by hand |
| G | OSS-Fuzz corpora of three parsers | about 35,000 | 1–3 | by hand |
| H | Inputs built to be slow or deep | 40 generators, 7 nesting cases | no crash, time, growth | small sizes every pull request; full sizes by hand |

Tiers A, B, C, F and G are downloaded and checked against [`corpus/corpus.lock.json`](../corpus/corpus.lock.json). Nothing third-party is committed. See [`corpus/README.md`](../corpus/README.md).

`-Pcorpus.tiers=A,C` fetches some tiers only, and the tests of the others are then left out, not failed. `-Pcorpus.offline=skip` leaves all of them out. A changed pin in the lockfile runs the tests again. Tier G is not pinned: it is fetched anew every time it is asked for.

**Same meaning.** When a saved file differs from the original, both are rendered to HTML with commonmark-java and its GFM extensions. Each difference is then filed as *different text with the same meaning* (`__a__` saved as `**a**`) or *different meaning* (a link that lost its title). Two runs of one style that touch count as one run: `_a_*b*` and `*ab*` look the same, and the editor holds them as one. What the oracle treats as the same is pinned down in `HtmlOracleTest`.

## Known failures only shrink

The tests were written before the fixes, so many inputs fail today. Each suite has a list under `hyphen/src/desktopTest/resources/known-failures/`:

```
# input	rule	mode	kind	hash	status	note
gfm-spec#173	OpenSaveIdentical	Normal	same-meaning	3b1f0a9c22d1	todo
```

A test fails when

- an input fails that is not on its list,
- a listed input fails in a different way,
- **a listed input now passes,** or
- a listed input was not checked at all, because it was renamed or removed, or its place in the text moved.

The third is what makes the lists shrink: a fix is not finished until its lines are removed. The fourth keeps a line from staying on a list after its input is gone. The ratchet has tests of its own in `RatchetTest`. To rewrite the lists after a fix:

```bash
./gradlew :hyphen:desktopTest -Pratchet.update=true
```

Review the diff before committing. Lines should only disappear.

`status` is `todo` (a fault to fix) or `accepted` (looked at and agreed to be correct or out of scope, with a reason in `note`). Updating keeps a status only while the input fails in the same way; a line that starts failing differently goes back to `todo`. Every `accepted` line is named in the pull request that adds it.

The accepted lines so far are of two kinds, both in Forced mode only:

| Reason | Example | Why it is accepted |
| --- | --- | --- |
| A block that mixes line endings is rewritten with the file's main one | `line1\r\r\nline2\n` | An edited block gets one kind of line ending. Untouched blocks keep theirs. |
| Two runs of one style that touch are written as one run | `_a_*b*` saved as `*ab*` | The editor holds one run, and both forms look the same. |

## Fixtures: what should be drawn

`hyphen/src/desktopTest/resources/fixtures/` holds one `.md` file per feature. A file next to it with the ending `.expect` says what the editor should draw:

```
# One tilde is strikethrough on GitHub. It is saved back as one tilde.
status: drawn
text "gone stays\n"
Strikethrough "gone"
not Italic
any Blockquote
kind Table
```

| Line | Meaning |
| --- | --- |
| `status: drawn` or `status: source-on-purpose` | Whether the feature is drawn, or deliberately left as source |
| `text "..."` | The text on screen, markers removed |
| `Style "text"` | This style covers exactly this text |
| `any Style` | The style appears somewhere |
| `not Style` | The style does not appear |
| `kind Table` | Every raw block here is one the editor treats as this kind |

Files whose exact bytes matter (line endings, a byte order mark, control characters) are in `escaped.json` as escaped strings, so that an editor or Git cannot change them.

`./gradlew :hyphen:desktopTest --tests '*describeWhatIsDrawn*'` writes what is drawn today for every fixture to `hyphen/build/reports/hyphen/fixtures-drawn.txt`.

### Drawn, or source on purpose

`DisplayClassTest` looks at every stretch that is kept as source in the compatibility document's 30 sections and in every fixture, and sorts it: drawn (a code card, a table grid, a rule, a reference link, a footnote mark, an alert label), or source on purpose with the reason (an image, HTML, math, front matter, a wiki-link, an embed, a comment, an underlined heading, indented code, a block nested in a list or quote, bracketed text without a definition, a link definition). A stretch that is neither fails the test. The lists are written to `display-tier-c.txt` and `display-tier-d.txt`.

`TableGridFieldTest` drives the real field over tables: the arrow keys step over a grid, a click on a grid moves no caret, the button shows the source, a wide table is paged by column, and with grids turned off a table is source.

## Saved failures

A failure found by any random test is reduced and kept as a JSON file in `hyphen/src/desktopTest/resources/regressions/`:

```json
{
  "id": "fault-06-space-inside-closing-marker",
  "foundBy": "review, fault 6",
  "rule": "MatchesFreshLoad",
  "kind": "styles",
  "userReachable": "yes",
  "source": "*it*\n",
  "expectedSave": "*it* \n",
  "script": [
    "insert 2 \" \""
  ]
}
```

It is replayed against all seven rules on every pull request, and stays for good. `expectedSave` is optional and says exactly what the save must be.

To try a script by hand and see each step:

```bash
./gradlew :hyphen:desktopTest --tests '*TryScript*' -Phyphen.try=/path/to/cases.txt
```

Each line of the file is a quoted source, a tab, and edits separated by `;`. The result is `hyphen/build/reports/hyphen/try-script.txt`.

## Random tests

Three things generate cases. All build a note from Markdown pieces (including front matter, alerts, footnotes, math, wiki-links, Windows line endings and a byte order mark), apply up to six edits, and check the rules after each.

| Test | How | Runs |
| --- | --- | --- |
| `EditorPropertyTest` | Kotest property test, 30 seconds, seed printed | every pull request |
| `EditorFuzzTest` | Jazzer: coverage decides which inputs to keep and change | saved inputs every pull request; fuzzing by hand |
| `RealFieldReplayTest.surveyOfGeneratedCases` | 60 generated cases through the real field | every pull request, report only |

**Which rules fail the build.** Random tests fail only on the rules named in `hyphen/src/desktopTest/resources/enforced-rules.txt`. A rule is added there when the last known fault that breaks it is fixed. Until then random inputs would only keep finding faults that are already saved, and the build could never be green. `-Phyphen.rules=all` or `-Phyphen.rules=1,5` overrides the file for one run.

Rules 1, 2, 3, 5 and 7 are enforced. Rules 4 and 6 are not yet: about one generated case in eight still ends in a state that a save does not read back as shown, and one in 500 changes text outside its block. `checkSave()` reports the first kind before a file is written: it reads the save back and compares it with what is on screen. It cannot see the second kind, because a block that was written with other markers reads back as the same text and styles.

`EditorPropertyTest.surveyOfAllRules` never fails. It counts which rule breaks first and how often, counts the same failures by the kind of edit that broke the rule, and writes `property-survey.txt`. One reduced example of each of the commonest kinds goes to `build/reports/hyphen/survey-failures/`; `-Phyphen.survey.examples=30` asks for more, and `-Phyphen.survey.seconds=60` for a longer run.

```bash
./gradlew :hyphen:desktopTest --tests '*EditorPropertyTest*' -Phyphen.seed=20260101 -Phyphen.property.seconds=300
```

```bash
./gradlew :hyphen:fuzz -Pfuzz.target=editAnyFile -Pfuzz.duration=30m -Phyphen.rules=1,5
```

The fuzz targets are `openAnyFile` (any bytes as a file), `editAnyFile` (any bytes as a file plus edits), `editGeneratedNote` (bytes steer the generator) and `editSectionedNote` (a generated note held whole and in sections, see below). The corpus is copied in as seeds for the first two. A finding prints itself as a saved-failure JSON.

## Notes held in sections

A long note is held as a row of sections (`HyphenDocument`, see [section-layer-design.md](section-layer-design.md)). The rule for it is one sentence: **a note in sections behaves as the same note held whole.**

| Test | What it checks | Runs |
| --- | --- | --- |
| `SeamsTest`, `SectionSplitterTest` | Where a text may be cut, case by case | every pull request, also on Android |
| `HyphenDocumentTest` | Reading on demand, joining, cutting, undo across sections, find | every pull request, also on Android |
| `SectionCorpusTest` | Every GFM example, the compatibility document and every fixture, in sections of one block and of a few: the sections put together are the file, show the same text and styles as the whole note, and save the same | every pull request |
| `SectionModelTest` | Generated notes of four to fifteen blocks with generated edits, made in the whole note and in the sectioned one: same text, same styles, same saved file and same caret after every edit, then undo of everything and redo of everything | every pull request, 20 seconds |
| `EditorFuzzTest.editSectionedNote` | The same comparison, with coverage choosing the inputs | by hand |

`SectionModelTest` follows a case only while the whole note itself still reopens as shown: once the whole note breaks rule 4, the two ways of holding it may differ for that reason and the case ends there. The report `section-model.txt` says how many cases that was.

```bash
./gradlew :hyphen:desktopTest --tests '*SectionModelTest*' -Phyphen.sections.seconds=300 -Phyphen.seed=7
```

```bash
./gradlew :hyphen:fuzz -Pfuzz.target=editSectionedNote -Pfuzz.duration=30m
```

`-Phyphen.sections.survey=60` counts the differences by kind without failing and writes an example of each. To look at one case, put `size<TAB>"source as JSON"<TAB>script` lines in a file:

```bash
./gradlew :hyphen:desktopTest --rerun --tests '*TrySections*' -Phyphen.trySections=/path/to/cases.txt
```

## Mutation testing

PIT changes the compiled library one small step at a time and reports the changes no test notices.

```bash
./gradlew :hyphen:mutationTest
```

```bash
./gradlew :hyphen:mutationTest -Pmutation.tests=unit '-Pmutation.classes=com.denser.hyphen.state.SpanManager*'
```

It covers `markdown`, `state` and `document`. Of the tests for notes in sections only the unit tests take part: the model test is random and the corpus test reads every input. Left out by name are the mention scanners and the mention functions of the state, which the e-ink editor does not use, and the Compose function that only remembers a state. The report is `hyphen/build/reports/pitest/index.html`. The aim is 80% per file. Some changes are in code the Kotlin compiler adds, so survivors are read, not chased to zero. Also left out are the stand-alone copies of four inline functions (`forEachPiece`, `forEachTextCharIn`, `readMarkdown`, `besideDollarsOf`): Kotlin callers run the copy inlined into them, which is changed and checked there, so no test can notice a change to the other.

Which tests get to notice a change:

| `-Pmutation.tests=` | Tests | What the score says |
| --- | --- | --- |
| `unit` | the hand-written unit tests | |
| `checked` | plus fixtures and saved failures | how many changes a test that judges the result catches |
| `all` (default) | plus recorded behaviour | how many changes any test notices |
| `corpus` | plus the GFM specification | takes over an hour |

## Recorded behaviour

`RecordedBehaviourTest` replays 3,000 generated cases from fixed seeds and compares what the editor does with short hashes in `hyphen/src/desktopTest/resources/recorded/`: the text, the caret, every style with the markers it came with, the saved file in both modes and the answer of the save check, after opening and after each edit.

It does not say the behaviour is right. The rules, the fixtures and the unit tests do that. It says the behaviour is the same, which makes a change visible that stays consistent with itself: a style read a little differently, a caret one place over, another choice of marker on save.

When it fails, the message shows three of the changed cases as they behave now. The full traces of the run are in `hyphen/build/reports/hyphen/recorded/`; run the test on the commit before and compare the files to see each difference. If the change is meant, record it:

```bash
./gradlew :hyphen:desktopTest --tests '*RecordedBehaviourTest*' -Pratchet.update=true
```

A commit that changes the lists should say why in its message. Undo and redo are left out of the scripts, because which edits share an undo step depends on the clock.

## Pictures of what is drawn

The fixtures say which styles a file is given. `ScreenshotTest` says what those styles look like: that a checkbox stands after its number, that a bullet is drawn for `+`, that a right-to-left item has its box on the right. Each feature is drawn three times, black on white and 360 pixels wide: at the usual text size (`lists.png`), at twice that size (`lists-large.png`) and, with Hebrew text, right to left (`lists-rtl.png`). The pictures are stored in `hyphen/src/desktopTest/resources/screenshots/`.

A picture is compared pixel by pixel as grey values. Two pixels are the same when they are at most 24 of 255 apart, which lets a letter's edge be smoothed a little differently on another processor; one pixel further apart than that fails the test. So that a picture is the same on every machine, the fonts are pinned in the lockfile (Alef for text, because it has Latin and Hebrew letters, and DM Mono for code) and the way letters are drawn is set in the test: smoothed, no hinting, whole-pixel positions. Without the fonts (`-Pcorpus.offline=skip`) the tests are skipped.

When a picture changes, the test writes three files to `hyphen/build/reports/hyphen/screenshots/`: the picture of this run (`lists.actual.png`) and the stored picture, this run's and their difference side by side (`lists.compared.png`). Look at them, and if the change is meant, store it:

```bash
./gradlew :hyphen:desktopTest --tests '*ScreenshotTest*' -Pratchet.update=true
```

A picture is only worth what was checked when it was stored, so look at every new one before committing it.

## Speed and redraws

```bash
./gradlew :hyphen:keystrokeBench
```

Times one keystroke in the real field at 10, 50 and 150 KB for styled, list-heavy and table-heavy notes: the median of 15 keys after 6 warm-up keys. "Editor code only" is the same key through the headless driver, which leaves out layout and drawing. "Sections of 4 KB" is the same note as a `HyphenDocument`, each section in a text field of its own in a lazy column, so that only the sections on the page are laid out. Times depend on the machine, so compare only with a baseline from the same machine:

```bash
./gradlew :hyphen:keystrokeBench -Pbench.baseline=/path/to/keystroke-bench.tsv
```

`RedrawCountTest` counts frames whose pixels change, stepping time by hand. An idle editor must not change, and one key should change the screen once. It runs on every pull request because the count is exact. With the field's own blinking cursor the count is 6 in three seconds, idle or typing; those two lines are in `known-failures/redraw.tsv` as accepted, because an e-ink screen turns the blinking off. With `cursorBlink = false` the counts are 0 and 1, a tap on a plain checkbox is 1 (16 with the default one), and a page turn is 1 (`PagingFieldTest`).

## For an e-ink screen

| Test | What it checks | Runs |
| --- | --- | --- |
| `EinkStyleTest` | The e-ink styles name no colour and fill nothing with grey; the checkbox is plain and does not animate | every pull request, also on Android |
| `SteadyCaretFieldTest` | The steady cursor stands where the blinking one does, is as tall as its line, is gone for a selection or without focus, and follows typing and scrolling | every pull request |
| `ScreenshotTest.einkStyles` | Pictures of the e-ink styles at 100% and 200% text and right to left; under 6% of pixels are mid-grey | every pull request |
| `HyphenPagingTest` | Page turns over lines of known heights: no line cut or skipped, a line taller than the page, the last page, the way back | every pull request, also on Android |
| `PagingFieldTest` | The same in the real field with a note of several pages | every pull request |
| `EditsFlowTest` | One signal for each change of text or style, none for a caret that moves | every pull request |
| `InterruptedSaveTest`, `NoteFileTest` (`:sample:files`) | A save stopped before each of its steps leaves a whole old or whole new file; files changed by another program; exact bytes | every pull request |
| `EinkNoteTest`, `EinkSessionTest` (`:sample:android`) | Real files opened and saved through the editor and the save guard; the order of two saves; the status line | every pull request |
| `EinkEditorScreenTest` (`:sample:android`) | The sample's e-ink activity started on the JVM with Robolectric: typing and the save after a pause, the save on leaving, page keys, the link form, a file that cannot be saved, the list of notes | every pull request |

`:benchmark` times a keystroke in the sample's e-ink screen on a device. It is built on every pull request and run by hand: see `docs/app-integration-guide.md`.

## What runs when

| When | What |
| --- | --- |
| Every pull request (`.github/workflows/checks.yml`) | Desktop tests; Android unit tests of the library and the sample; JS, Wasm and sample builds; the samples' own tests; the device benchmark's build |
| By hand (`fuzz.yml`, `bench.yml`, `mutation.yml`) | Fuzzing, keystroke times, mutation testing, tiers G and H at full size |

## Reports

Everything a run learned is under `hyphen/build/reports/hyphen/`:

| File | What |
| --- | --- |
| `tier-a.txt`, `tier-b.txt`, `tier-c.txt`, `tier-f.txt` | Identical, same meaning, different meaning and crashes per suite and mode |
| `fixtures-display.txt` | Fixtures not drawn as their `.expect` file says, with what was drawn |
| `regressions.txt` | Saved failures that still fail |
| `field-replay.txt`, `field-survey.txt` | Real field compared with the driver |
| `property-survey.txt` | Which rule random cases break first |
| `redraw.txt` | Screen changes per scenario |
| `screenshots/` | Pictures that are not drawn as stored, with the stored picture and the difference |
| `pathological.txt`, `pathological-full.tsv` | Time to open each built input |
| `keystroke-bench.tsv`, `keystroke-bench-sections.txt` | Keystroke times; how many sections each sectioned run had and read |
| `section-model.txt`, `sections-*.txt` | Notes compared whole and in sections |

## Not covered yet

- **Android keyboards.** Composing text, autocorrect and swipe typing are imitated by the `ime` edit, not run on a device.
- **Pictures of every feature.** Stored pictures exist for lists, task lists, quotes, alerts, addresses, reference links and footnotes, raw pieces, math, struck text, code highlighting, tables (grid, paged, source) and the e-ink styles. Headings and inline styles alone have none.
- **The device.** Nothing here runs on an e-ink screen. The e-ink screen of the sample is run on the JVM, which shows that its parts work together and nothing about the panel.
