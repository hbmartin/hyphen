package com.denser.hyphen.pathological

/**
 * Inputs built to make a Markdown parser slow or deep: long runs of unmatched markers,
 * deep nesting, and patterns that make a careless parser look back over everything it
 * has read. The shapes follow the pathological tests of cmark-gfm
 * (`test/pathological_tests.py`) and the list kept by mdastic; the inputs themselves are
 * generated here, so nothing is downloaded.
 *
 * `make(n)` builds the input at size `n`; `full` is the size those parsers are tested at.
 */
class Generator(val name: String, val full: Int, val make: (Int) -> String)

object Pathological {

    private fun indexed(n: Int, line: (Int) -> String): String = buildString { for (i in 0 until n) append(line(i)) }

    val generators: List<Generator> = listOf(
        Generator("nested strong and emphasis", 65_000) { n -> "*a **a ".repeat(n) + "b" + " a** a*".repeat(n) },
        Generator("emphasis closers with no openers", 65_000) { n -> "a_ ".repeat(n) },
        Generator("emphasis openers with no closers", 65_000) { n -> "_a ".repeat(n) },
        Generator("link closers with no openers", 65_000) { n -> "a]".repeat(n) },
        Generator("link openers with no closers", 65_000) { n -> "[a".repeat(n) },
        Generator("mismatched openers and closers", 50_000) { n -> "*a_ ".repeat(n) },
        Generator("openers and closers in multiples of three", 50_000) { n -> "a**b" + "c* ".repeat(n) },
        Generator("link openers and emphasis closers", 50_000) { n -> "[ a_".repeat(n) },
        Generator("bracket, parenthesis, bracket", 80_000) { n -> "[ (](".repeat(n) },
        Generator("nested brackets", 50_000) { n -> "[".repeat(n) + "a" + "]".repeat(n) },
        Generator("nested block quotes", 50_000) { n -> "> ".repeat(n) + "a" },
        Generator("deeply nested lists", 1_000) { n -> indexed(n) { "  ".repeat(it) + "* a\n" } },
        Generator("backtick runs of growing length", 5_000) { n -> indexed(n) { "e" + "`".repeat(it + 1) } },
        Generator("unclosed links with angle brackets", 30_000) { n -> "[a](<b".repeat(n) },
        Generator("unclosed links", 30_000) { n -> "[a](b".repeat(n) },
        Generator("unclosed comments", 300_000) { n -> "</" + "<!--".repeat(n) },
        Generator("empty quoted lines after a deep list", 30_000) { n -> "> " + "- ".repeat(n) + "x\n" + ">\n".repeat(n) },
        Generator("tables with odd line endings", 30_000) { n -> "aaa\rbbb\n-\u000b\n".repeat(n) },
        Generator("many link definitions", 80_000) { n -> indexed(n) { "[$it]: u\n" } + "[0] ".repeat(n) },
        Generator("many footnote definitions", 30_000) { n -> indexed(n) { "[^$it]: note\n\n" } + "[^0] ".repeat(n) },
        Generator("unclosed inline links in a row", 30_000) { n -> "[a](".repeat(n) },
        Generator("many html openers", 50_000) { n -> "<a ".repeat(n) },
        Generator("many entities", 50_000) { n -> "&amp;&#35;&bogus;".repeat(n) },
        Generator("strikethrough openers with no closers", 50_000) { n -> "~~a ".repeat(n) },
        Generator("highlight openers with no closers", 50_000) { n -> "==a ".repeat(n) },
        Generator("unclosed code fences", 20_000) { n -> "```\na\n".repeat(n) },
        Generator("many short tables", 10_000) { n -> "| a | b |\n| - | - |\n| 1 | 2 |\n\n".repeat(n) },
        Generator("one table with many rows", 30_000) { n -> "| a | b |\n| - | - |\n" + "| 1 | 2 |\n".repeat(n) },
        Generator("one row with many cells", 30_000) { n -> "|" + " a |".repeat(n) + "\n|" + " - |".repeat(n) + "\n" },
        Generator("many task items", 30_000) { n -> "- [ ] a\n".repeat(n) },
        Generator("many checkbox look-alikes", 30_000) { n -> "-[ ] a\n".repeat(n) },
        Generator("many bare urls", 20_000) { n -> "https://example.com/a ".repeat(n) },
        Generator("many angle autolinks", 20_000) { n -> "<https://example.com/a> ".repeat(n) },
        Generator("long line with no markup", 400_000) { n -> "a".repeat(n) },
        Generator("many blank lines", 200_000) { n -> "\n".repeat(n) },
        Generator("many headings", 30_000) { n -> "# a\n".repeat(n) },
        Generator("many thematic breaks", 30_000) { n -> "---\n\n".repeat(n) },
        Generator("many inline math openers", 50_000) { n -> "\$a ".repeat(n) },
        Generator("many wiki-link openers", 50_000) { n -> "[[a ".repeat(n) },
        Generator("alternating quote depth", 20_000) { n -> indexed(n) { "> ".repeat(1 + it % 3) + "a\n" } },
    )

    /** Deep nesting that must open without a stack overflow. These always run. */
    val nesting: List<Pair<String, String>> = listOf(
        "500 nested emphasis" to "*a ".repeat(500) + "b" + " a*".repeat(500),
        "500 nested strong" to "**a ".repeat(500) + "b" + " a**".repeat(500),
        "2,000 nested quotes" to "> ".repeat(2_000) + "a",
        "500 nested lists" to buildString { for (i in 0 until 500) append("  ".repeat(i)).append("- a\n") },
        "2,000 nested brackets" to "[".repeat(2_000) + "a" + "]".repeat(2_000),
        "1,000 nested links" to "[".repeat(1_000) + "a" + "](u)".repeat(1_000),
        "U+0000 in the text" to "abc\u0000de\u0000",
    )
}
