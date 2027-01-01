package com.denser.hyphen.fuzz

import com.denser.hyphen.corpus.CorpusCase
import java.io.File

/**
 * Turns the fetched corpus into starting inputs for the fuzz targets.
 *
 * Arguments: corpus directory (`build/corpus`), fuzz working directory (`build/fuzz`).
 * Inputs over 4 KB are left out: the fuzzer learns faster from small ones.
 */
fun main(args: Array<String>) {
    require(args.size == 2) { "usage: SeedFuzzCorpus <corpusDir> <fuzzDir>" }
    val corpusDir = File(args[0])
    val base = File(args[1], ".cifuzz-corpus/${EditorFuzzTest::class.java.name}")
    val openDir = File(base, "openAnyFile").apply { mkdirs() }
    val editDir = File(base, "editAnyFile").apply { mkdirs() }

    val texts = mutableListOf<String>()
    corpusDir.listFiles { file -> file.extension == "jsonl" }.orEmpty().sortedBy { it.name }.forEach { file ->
        file.useLines { lines -> lines.filter { it.isNotBlank() }.forEach { texts += CorpusCase.fromJsonLine(it).text } }
    }
    // Dictionary tokens, one seed each: `name="value"` lines in the libFuzzer format.
    corpusDir.listFiles { file -> file.extension == "dict" }.orEmpty().forEach { file ->
        file.readLines().mapNotNull { Regex("\"(.*)\"\\s*$").find(it)?.groupValues?.get(1) }.forEach { texts += it }
    }

    var written = 0
    for (text in texts.distinct()) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty() || bytes.size > 4096) continue
        val name = CorpusCase.sha256(bytes).take(16)
        File(openDir, name).writeBytes(bytes)
        // Eight steering bytes taken from the digest, so seeds start with different edits.
        val steer = CorpusCase.sha256(bytes).take(16).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        File(editDir, name).writeBytes(byteArrayOf(0, 8) + steer + bytes)
        written++
    }
    println("Wrote $written seeds each to $openDir and $editDir")
}
