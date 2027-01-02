package com.denser.hyphen.corpus

import com.denser.hyphen.testing.EditScript
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.security.MessageDigest

/**
 * One test input from an outside source.
 *
 * @property id Stable within its suite: the example number, or the file and index.
 * @property group The upstream test suite or file the case came from, for reports.
 * @property tags What the source says the input uses, such as `gfm`, `math` or `frontmatter`.
 */
data class CorpusCase(
    val id: String,
    val suite: String,
    val group: String,
    val tags: List<String>,
    val text: String,
) {
    /** Short digest of the text, so a known-failure line notices when its input changed. */
    val hash: String by lazy { sha256(text.toByteArray(Charsets.UTF_16BE)).take(12) }

    /** One JSON object on one line, ASCII only, so nothing is lost to a file encoding. */
    fun toJsonLine(): String = buildString {
        append("{\"id\":").append(EditScript.quote(id))
        append(",\"suite\":").append(EditScript.quote(suite))
        append(",\"group\":").append(EditScript.quote(group))
        append(",\"tags\":[").append(tags.joinToString(",") { EditScript.quote(it) }).append("]")
        append(",\"text\":").append(EditScript.quote(text)).append("}")
    }

    companion object {
        fun fromJsonLine(line: String): CorpusCase {
            val obj = Json.parseToJsonElement(line).jsonObject
            return CorpusCase(
                id = obj.getValue("id").jsonPrimitive.content,
                suite = obj.getValue("suite").jsonPrimitive.content,
                group = obj.getValue("group").jsonPrimitive.content,
                tags = obj.getValue("tags").jsonArray.map { it.jsonPrimitive.content },
                text = obj.getValue("text").jsonPrimitive.content,
            )
        }

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}

/** Reads the suites the fetchCorpus task wrote under `build/corpus`. */
object Corpus {
    /** Set by the build when the corpus was deliberately left out (`-Pcorpus.offline=skip`). */
    val skipped: Boolean get() = System.getProperty("hyphen.corpus.skip") == "true"

    private val dir: File
        get() = File(
            System.getProperty("hyphen.corpus.dir")
                ?: error("hyphen.corpus.dir is not set: run the tests through Gradle"),
        )

    fun has(suite: String): Boolean = !skipped && File(dir, "$suite.jsonl").isFile

    /**
     * False when the build fetched some tiers only (`-Pcorpus.tiers=A,C`) and [tier] is
     * not one of them: its tests are then left out rather than failed for a missing file.
     */
    fun fetched(tier: String): Boolean =
        System.getProperty("hyphen.corpus.tiers")?.split(',')?.map { it.trim() }?.let { tier in it } ?: true

    /** Names of the fetched suites that start with [prefix]. */
    fun suites(prefix: String): List<String> =
        if (skipped) emptyList() else dir.listFiles { file -> file.extension == "jsonl" && file.name.startsWith(prefix) }
            .orEmpty().map { it.nameWithoutExtension }.sorted()

    fun load(suite: String): List<CorpusCase> {
        val file = File(dir, "$suite.jsonl")
        check(file.isFile) {
            "Corpus suite '$suite' is missing at $file. Run ./gradlew :hyphen:fetchCorpus, " +
                "or pass -Pcorpus.offline=skip to leave the corpus tests out on purpose."
        }
        return file.useLines { lines -> lines.filter { it.isNotBlank() }.map { CorpusCase.fromJsonLine(it) }.toList() }
    }
}
