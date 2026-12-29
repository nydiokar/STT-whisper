package com.voiceinput.core

import com.google.gson.Gson
import com.google.gson.JsonObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Runs raw transcripts through the text rules exactly as VoiceInputPipeline does, for evaluation 3 of
 * tools/asr_eval. Skipped unless ASR_REPLAY_DIR names a directory of {id, text} JSONL files; writes
 * NAME.filtered.jsonl (engines that need the hallucination filter) and NAME.unfiltered.jsonl next to them.
 */
class TextRulesReplayTest {

    @Test
    fun replay() {
        val dir = System.getenv("ASR_REPLAY_DIR")?.let(::File)
        assumeTrue(dir != null)
        val gson = Gson()
        val inputs = dir!!.listFiles().orEmpty().filter { it.name.endsWith(".jsonl") && it.name.count { c -> c == '.' } == 1 }
        for (input in inputs) {
            for (filter in listOf(true, false)) {
                val rules = TextProcessor()
                val rows = input.readLines().map { line ->
                    val row = gson.fromJson(line, JsonObject::class.java)
                    val raw = row["text"].asString
                    val kept = if (filter) rules.filterHallucinations(raw) else raw
                    gson.toJson(mapOf("id" to row["id"].asString, "text" to rules.processFinal(rules.appendText("", kept))))
                }
                File(dir, "${input.nameWithoutExtension}.${if (filter) "filtered" else "unfiltered"}.jsonl")
                    .writeText(rows.joinToString("\n", postfix = "\n"))
            }
        }
    }
}
