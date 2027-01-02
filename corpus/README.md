# Test corpus

`corpus.lock.json` lists every outside source of test inputs. Nothing from those sources is committed here. The build downloads each one, checks it, and fails if it does not match.

```bash
./gradlew :hyphen:fetchCorpus
```

The task runs by itself before `:hyphen:desktopTest`. Downloads are kept in `~/.cache/hyphen-corpus` (`-Pcorpus.cache=` moves it), and the inputs are written as one JSONL file per suite under `hyphen/build/corpus`.

## Sources

| Tier | Source | Licence | Inputs | Runs |
| --- | --- | --- | --- | --- |
| A | `github/cmark-gfm`: the GFM specification, its extensions and its regression file | BSD-2-Clause; specification text CC-BY-SA-4.0 | 728 | every pull request |
| A-extra | `github/cmark-gfm`: smart punctuation, info strings, table attributes, the AFL seed | same | 22 | every pull request |
| B | `remorses/mdastic`: the test suites of pulldown-cmark, cmark, commonmark.js, comrak, md4c, markdown-it, flexmark-java, goldmark and markdown-rs, plus math sets, regressions and small pathological cases | MIT | 12,223 | every pull request |
| B-mdx | the MDX inputs from the same archive | MIT | 3,113 | by hand |
| C | `markdific/markdown-compatibility-test`: the whole document and each of its 30 sections | CC-BY-4.0 | 31 | every pull request |
| F | Real documents: the Rust book, Rust RFCs, Jekyll docs, Hugo docs, the `awesome` README, `markdown-test-file` | MIT, Apache-2.0 or CC0-1.0, recorded per source | 1,906, of which 200 run | every pull request; all by hand |
| G | The public OSS-Fuzz corpora of cmark, md4c and pulldown-cmark | Apache-2.0 | about 35,000 | by hand |
| seed | cmark-gfm's fuzzing dictionary | BSD-2-Clause | | fuzzing |
| fonts | `google/fonts`: Alef (regular and bold) and DM Mono, so that screenshots are drawn the same on every machine | OFL-1.1 | 3 files | every pull request |

Tiers D (our own fixtures), E (saved failures) and H (generated pathological inputs) are not downloaded. They live under `hyphen/src/desktopTest`.

## How a source is pinned

- **Single files** carry the repository, the full commit and a SHA-256 of the file. A file of format `asset` (the fonts) is copied as it is to `hyphen/build/corpus/<suite>/`; every other file is read as inputs.
- **Archives** carry the commit and one digest over the files used: the SHA-256 of the lines `path<TAB>sha256(file)`, sorted by path. A file added, removed or changed upstream cannot slip in.
- **OSS-Fuzz corpora** are not pinned, on purpose. The newest copy is fetched, and only when tier G is asked for. A failure found there is reduced and committed as one of our own saved failures, so pull requests never depend on a file that changes.

## Choosing tiers

```bash
./gradlew :hyphen:desktopTest                                 # A, A-extra, B, C, F and the seed dictionary
./gradlew :hyphen:desktopTest -Pcorpus.tiers=A,A-extra,C      # a quick subset
./gradlew :hyphen:desktopTest -Pcorpus.tiers=B-mdx,G --tests '*CorpusTest.manualTiers'
./gradlew :hyphen:desktopTest -Phyphen.realDocs=all --tests '*CorpusTest.tierF*'
./gradlew :hyphen:desktopTest -Pcorpus.offline=skip           # no network: the corpus tests are skipped and say so
```

A download that fails makes the build fail. Skipping needs the explicit `-Pcorpus.offline=skip`, so a run cannot pass by quietly testing nothing.

## Changing a pin

1. Change the commit in `corpus.lock.json`.
2. Run `./gradlew :hyphen:fetchCorpus`. It fails and prints the checksum it found.
3. Read what changed upstream, then put the new checksum and case counts in the lockfile.
4. Run the tests with `-Pratchet.update=true` and review the changed lists under `hyphen/src/desktopTest/resources/known-failures` before committing them.

## If a source disappears

Only tier A is a release gate, and it depends on `github/cmark-gfm` alone. If `remorses/mdastic` goes away, its suites can be rebuilt from the upstream projects it names; until then tier B can be left out with `-Pcorpus.tiers`.
