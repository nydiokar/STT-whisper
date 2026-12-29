package com.voiceinput

import android.content.Context
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.voiceinput.config.AppConfig
import com.voiceinput.config.PreferencesManager
import com.voiceinput.config.TranscriptionEngineType
import com.voiceinput.core.EngineSelection
import com.voiceinput.core.TranscriptionEngineFactory
import com.voiceinput.core.VoiceInputPipeline
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Evaluation 2 of tools/asr_eval: a corpus through the app's own pipeline, one engine per run.
 *
 * Skipped unless started with `-e asrEngine WHISPER|TINYASR`. Reads eval/items.jsonl ({id, lang, path}) and raw
 * 16 kHz PCM from the app's external files directory; writes eval/NAME.jsonl with raw text, final text and times.
 * `-e words FILE` sets the personal words to a file's text, and restores yours afterwards.
 * `-e realtime true` plays at speaking speed, so that finalMs is what the user waits after pressing stop.
 */
@RunWith(AndroidJUnit4::class)
class CorpusEvaluationTest {

    private data class Row(
        val id: String,
        val raw: String,
        val text: String,
        val audioMs: Long,
        val finalMs: Long,
        val totalMs: Long,
        val cpuMs: Long
    )

    private fun pssMb(): Long = Debug.MemoryInfo().also(Debug::getMemoryInfo).totalPss / 1024L

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val settings = SavedSettings(context)

    @After
    fun restoreSettings() = settings.restore()

    @Test
    fun evaluate() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val engineName = args.getString("asrEngine")
        assumeTrue(engineName != null)
        val type = TranscriptionEngineType.valueOf(engineName!!)
        val realtime = args.getString("realtime") == "true"
        val dir = File(context.getExternalFilesDir(null), "eval")
        val gson = Gson()
        val items = File(dir, args.getString("items") ?: "items.jsonl").readLines().map { gson.fromJson(it, JsonObject::class.java) }
        val words = args.getString("words")?.let { File(dir, it).readText().trim() }.orEmpty()
        PreferencesManager(context).apply { keepRecordings = false; personalWords = words }
        val name = "app_${type.name.lowercase()}${if (realtime) "_realtime" else ""}${if (words.isEmpty()) "" else "_words"}"
        val memory = mutableMapOf("before" to pssMb())

        File(dir, "$name.jsonl").bufferedWriter().use { out ->
            for ((language, group) in items.groupBy { it["lang"].asString }) {
                val loading = SystemClock.elapsedRealtime()
                val result = checkNotNull(TranscriptionEngineFactory.create(context, EngineSelection(type, null, language)))
                assertEquals(type, result.active)
                memory["loadMs_$language"] = SystemClock.elapsedRealtime() - loading
                memory["loaded_$language"] = pssMb()
                // As in the app: one pipeline per loaded engine, many dictations.
                val recorder = PlaybackRecorder(ByteArray(0), realtime = realtime)
                val pipeline = VoiceInputPipeline(context, recorder, result.engine, AppConfig())
                for (item in group) {
                    val pcm = File(dir, item["path"].asString).readBytes()
                    recorder.pcm = pcm
                    val startedAt = SystemClock.elapsedRealtime()
                    val cpuAt = Process.getElapsedCpuTime()
                    pipeline.startListening()
                    recorder.awaitPlayed()
                    val stoppedAt = SystemClock.elapsedRealtime()
                    val text = pipeline.stopListening()
                    val doneAt = SystemClock.elapsedRealtime()
                    out.appendLine(
                        gson.toJson(
                            Row(
                                item["id"].asString, pipeline.getRawText(), text, pcm.size / 32L,
                                doneAt - stoppedAt, doneAt - startedAt, Process.getElapsedCpuTime() - cpuAt
                            )
                        )
                    )
                    out.flush()
                }
                memory["after_$language"] = pssMb()
                pipeline.release()
            }
        }
        memory["peakRssMb"] = File("/proc/self/status").readLines().first { it.startsWith("VmHWM") }.filter(Char::isDigit).toLong() / 1024
        File(dir, "$name.memory.json").writeText(gson.toJson(memory))
        Log.i("CorpusEvaluation", "$name $memory")
        Unit
    }
}
