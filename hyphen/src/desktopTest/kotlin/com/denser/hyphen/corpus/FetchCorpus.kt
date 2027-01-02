package com.denser.hyphen.corpus

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipInputStream

/**
 * Downloads the pinned test inputs listed in `corpus/corpus.lock.json`, checks each
 * against its checksum, and writes one `<suite>.jsonl` file per suite.
 *
 * Arguments: lockfile, cache directory, output directory, comma-separated tiers.
 * Run by the `fetchCorpus` Gradle task; the tests themselves never touch the network.
 */
fun main(args: Array<String>) {
    require(args.size == 4) { "usage: FetchCorpus <lockfile> <cacheDir> <outDir> <tiers>" }
    val lock = Json.parseToJsonElement(File(args[0]).readText()).jsonObject
    val cacheDir = File(args[1]).apply { mkdirs() }
    val outDir = File(args[2]).apply { mkdirs() }
    val tiers = args[3].split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    val fetcher = CorpusFetcher(cacheDir)
    val written = sortedMapOf<String, Int>()
    fun write(suite: String, cases: List<CorpusCase>) {
        File(outDir, "$suite.jsonl").bufferedWriter(Charsets.US_ASCII).use { out ->
            cases.forEach { out.write(it.toJsonLine()); out.newLine() }
        }
        written[suite] = cases.size
    }

    for (sourceElement in lock.getValue("sources").jsonArray) {
        val source = sourceElement.jsonObject
        val repo = source["repo"]?.jsonPrimitive?.content
        val commit = source["commit"]?.jsonPrimitive?.content

        source["files"]?.jsonArray?.map { it.jsonObject }?.forEach { file ->
            if (file.string("tier") !in tiers) return@forEach
            val path = file.string("path")
            val bytes = fetcher.pinned(
                url = "https://raw.githubusercontent.com/$repo/$commit/$path",
                sha256 = file.string("sha256"),
            )
            val suite = file.string("suite")
            when (val format = file.string("format")) {
                "dictionary" -> File(outDir, "$suite.dict").writeBytes(bytes)
                // A file the tests use as it is, such as a font: kept under its own name.
                "asset" -> File(outDir, "$suite/${path.substringAfterLast('/')}").apply { parentFile.mkdirs() }.writeBytes(bytes)
                else -> {
                    val text = decodeStrict(bytes, "$repo/$path")
                    val cases = when (format) {
                        "spec" -> Extractors.specExamples(suite, text)
                        "whole" -> listOf(CorpusCase("$suite#1", suite, path, emptyList(), text))
                        "numbered-sections" -> Extractors.numberedSections(suite, text)
                        else -> error("Unknown format '$format' in the corpus lockfile")
                    }
                    file["cases"]?.jsonPrimitive?.int?.let { expected ->
                        check(cases.size == expected) { "$suite: expected $expected cases, extracted ${cases.size}" }
                    }
                    write(suite, cases)
                }
            }
        }

        source["archive"]?.jsonObject?.let { archive ->
            val tier = archive.string("tier")
            val manualTier = archive["manualTier"]?.jsonPrimitive?.content
            if (tier !in tiers && manualTier !in tiers) return@let
            val bytes = fetcher.cached("https://codeload.github.com/$repo/zip/$commit")
            val includes = archive.getValue("include").jsonArray.map { it.jsonPrimitive.content }
            val entries = Extractors.zipEntries(bytes, stripTopFolder = true)
                .filter { entry -> includes.any { Extractors.matchesGlob(it, entry.first) } }
                .sortedBy { it.first }
            val digest = CorpusCase.sha256(
                entries.joinToString("") { "${it.first}\t${CorpusCase.sha256(it.second)}\n" }.toByteArray(),
            )
            check(digest == archive.string("contentSha256")) {
                "${source.string("id")}: the files in the archive do not match the lockfile.\n" +
                    "  expected ${archive.string("contentSha256")}\n  actual   $digest"
            }
            val suite = archive.string("suite")
            val all = when (val format = archive.string("format")) {
                "mdastic-json" -> entries.flatMap { (path, content) ->
                    Extractors.mdasticFixtures(suite, path, decodeStrict(content, path))
                }
                // Real documents: every matching file is one input.
                "markdown-files" -> entries.map { (path, content) ->
                    CorpusCase("$suite#$path", suite, suite, emptyList(), decodeStrict(content, path))
                }
                else -> error("Unknown archive format '$format' in the corpus lockfile")
            }
            archive["cases"]?.jsonPrimitive?.int?.let { expected ->
                check(all.size == expected) { "$suite: expected $expected cases, extracted ${all.size}" }
            }
            val manualTag = archive["manualTag"]?.jsonPrimitive?.content
            val (manual, regular) = all.partition { manualTag != null && manualTag in it.tags }
            if (tier in tiers) write(suite, regular)
            if (manualTier != null && manualTier in tiers) write("$suite-$manualTag", manual)
        }

        source["zip"]?.jsonObject?.let { zip ->
            if (zip.string("tier") !in tiers) return@let
            // Not pinned on purpose: the newest public copy, for hand-started runs.
            val bytes = fetcher.latest(source.string("url"))
            val suite = zip.string("suite")
            val strip = zip.getValue("stripHeaderBytes").jsonPrimitive.int
            val maxBytes = zip.getValue("maxInputBytes").jsonPrimitive.int
            val cases = Extractors.zipEntries(bytes, stripTopFolder = false)
                .filter { it.second.size - strip in 1..maxBytes }
                .sortedBy { it.first }
                .map { (name, content) ->
                    val text = String(content, strip, content.size - strip, Charsets.UTF_8)
                    CorpusCase("$suite#$name", suite, suite, emptyList(), text)
                }
            write(suite, cases)
        }
    }

    File(outDir, "index.txt").writeText(written.entries.joinToString("\n", postfix = "\n") { "${it.key}\t${it.value}" })
    println("Corpus ready in $outDir: " + written.entries.joinToString(", ") { "${it.key} ${it.value}" })
}

private fun JsonObject.string(key: String): String =
    this[key]?.jsonPrimitive?.content ?: error("The corpus lockfile entry $this has no '$key'")

private fun decodeStrict(bytes: ByteArray, name: String): String = try {
    Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(java.nio.ByteBuffer.wrap(bytes))
        .toString()
} catch (e: java.nio.charset.CharacterCodingException) {
    error("$name is not valid UTF-8")
}

/** Downloads through the JVM's configured proxy, with a cache keyed by URL. */
class CorpusFetcher(private val cacheDir: File) {

    /** A file whose exact bytes are pinned. A cached copy is re-checked every time. */
    fun pinned(url: String, sha256: String): ByteArray {
        val cache = File(cacheDir, sha256)
        if (cache.isFile) {
            val bytes = cache.readBytes()
            if (CorpusCase.sha256(bytes) == sha256) return bytes
            cache.delete()
        }
        val bytes = download(url)
        val actual = CorpusCase.sha256(bytes)
        check(actual == sha256) { "$url does not match the lockfile.\n  expected $sha256\n  actual   $actual" }
        cache.writeBytes(bytes)
        return bytes
    }

    /** An archive pinned by commit; its contents are checked by the caller. */
    fun cached(url: String): ByteArray {
        val cache = File(cacheDir, CorpusCase.sha256(url.toByteArray()) + ".zip")
        if (cache.isFile) return cache.readBytes()
        return download(url).also { cache.writeBytes(it) }
    }

    /** The newest copy of an unpinned file. */
    fun latest(url: String): ByteArray = download(url)

    private fun download(url: String): ByteArray {
        var lastError: Exception? = null
        for (attempt in 0 until 5) {
            if (attempt > 0) Thread.sleep(2000L shl attempt)
            try {
                val connection = URI(url).toURL().openConnection() as HttpURLConnection
                connection.connectTimeout = 30_000
                connection.readTimeout = 120_000
                connection.setRequestProperty("User-Agent", "corpus-fetch")
                try {
                    val code = connection.responseCode
                    if (code == 200) return connection.inputStream.use { it.readBytes() }
                    lastError = IllegalStateException("HTTP $code from $url")
                    val worthRetrying = code == 429 || code == 408 || code >= 500
                    if (!worthRetrying) break
                } finally {
                    connection.disconnect()
                }
            } catch (e: java.io.IOException) {
                lastError = e
            }
        }
        throw IllegalStateException(
            "Could not download $url. The corpus tests need it; pass -Pcorpus.offline=skip to " +
                "leave them out on purpose.",
            lastError,
        )
    }
}

object Extractors {

    private val fence = "`".repeat(32)

    /**
     * The example format of the CommonMark and GFM specifications: a line of 32 backticks
     * and `example`, the Markdown, a line with a single dot, the expected HTML, 32 backticks.
     * An arrow stands for a tab.
     */
    fun specExamples(suite: String, text: String): List<CorpusCase> {
        val cases = mutableListOf<CorpusCase>()
        var section = ""
        var state = 0
        var extensions = emptyList<String>()
        val markdown = StringBuilder()
        for (line in text.split('\n')) {
            when {
                state == 0 && (line == "$fence example" || line.startsWith("$fence example ")) -> {
                    state = 1
                    extensions = line.removePrefix("$fence example").trim().split(' ').filter { it.isNotEmpty() }
                    markdown.clear()
                }
                state == 1 && line == "." -> state = 2
                state == 1 -> markdown.append(line).append('\n')
                state == 2 && line == fence -> {
                    state = 0
                    val number = cases.size + 1
                    cases.add(CorpusCase("$suite#$number", suite, section, extensions, markdown.toString().replace('\u2192', '\t')))
                }
                state == 0 && line.startsWith("#") -> section = line.trimStart('#').trim()
            }
        }
        return cases
    }

    /** The whole document, then each `## N. Title` section on its own. */
    fun numberedSections(suite: String, text: String): List<CorpusCase> {
        val cases = mutableListOf(CorpusCase("$suite#whole", suite, "whole document", emptyList(), text))
        val heading = Regex("^## (\\d+)\\. (.*)$")
        val fenceLine = Regex("^ {0,3}(`{3,}|~{3,})(.*)$")
        val lines = text.split('\n')
        // The fence that is open, as its marker: a closing fence uses the same character,
        // is at least as long, and has nothing after it.
        var openFence: String? = null
        var current: Pair<String, StringBuilder>? = null
        fun close() {
            current?.let { (title, body) ->
                val number = title.substringBefore('.')
                cases.add(CorpusCase("$suite#$number", suite, title, emptyList(), body.toString()))
            }
            current = null
        }
        for ((index, line) in lines.withIndex()) {
            val fence = fenceLine.find(line)
            val open = openFence
            if (fence != null) {
                val marker = fence.groupValues[1]
                if (open == null) {
                    openFence = marker
                } else if (marker[0] == open[0] && marker.length >= open.length && fence.groupValues[2].isBlank()) {
                    openFence = null
                }
            }
            if (open == null && fence == null && line.startsWith("## ")) {
                close()
                heading.find(line)?.let { current = "${it.groupValues[1]}. ${it.groupValues[2]}" to StringBuilder() }
            }
            current?.second?.let { body ->
                body.append(line)
                if (index < lines.lastIndex) body.append('\n')
            }
        }
        close()
        return cases
    }

    /** mdastic fixture file: an array of `{name, input, syntax}`. */
    fun mdasticFixtures(suite: String, path: String, json: String): List<CorpusCase> {
        val group = path.substringAfterLast('/').removeSuffix(".json")
        return Json.parseToJsonElement(json).jsonArray.mapIndexed { index, element ->
            val obj = element.jsonObject
            CorpusCase(
                id = "$group#$index",
                suite = suite,
                group = group,
                tags = obj["syntax"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList(),
                text = obj.getValue("input").jsonPrimitive.content,
            )
        }
    }

    fun zipEntries(bytes: ByteArray, stripTopFolder: Boolean): List<Pair<String, ByteArray>> {
        val entries = mutableListOf<Pair<String, ByteArray>>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val name = if (stripTopFolder) entry.name.substringAfter('/') else entry.name
                entries.add(name to zip.readBytes())
            }
        }
        return entries
    }

    // One star matches within a folder; two stars and a slash match any number of folders.
    fun matchesGlob(glob: String, path: String): Boolean {
        val pattern = StringBuilder()
        var i = 0
        while (i < glob.length) {
            when {
                glob.startsWith("**/", i) -> { pattern.append("(?:.*/)?"); i += 3 }
                glob[i] == '*' -> { pattern.append("[^/]*"); i++ }
                else -> { pattern.append(Regex.escape(glob[i].toString())); i++ }
            }
        }
        return Regex(pattern.toString()).matches(path)
    }
}
