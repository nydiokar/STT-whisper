package com.voiceinput

import android.content.Context
import android.os.Debug
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.Gson
import com.voiceinput.config.AppConfig
import com.voiceinput.config.PreferencesManager
import com.voiceinput.config.TranscriptionEngineType
import com.voiceinput.core.EngineSelection
import com.voiceinput.core.ModelInfo
import com.voiceinput.core.StreamingTranscriptionEngine
import com.voiceinput.core.TinyAsrEngine
import com.voiceinput.core.TinyAsrModelStore
import com.voiceinput.core.TinyAsrProvider
import com.voiceinput.core.TranscriptionEngine
import com.voiceinput.core.TranscriptionEngineFactory
import com.voiceinput.core.TranscriptionResult
import com.voiceinput.core.VoiceInputPipeline
import com.voiceinput.data.RecordingArchive
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.random.Random

/** Both engines through the app's own pipeline, on a device, with no network use. */
@RunWith(AndroidJUnit4::class)
class EngineWorkflowTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = TinyAsrModelStore(context)
    private val archiveDir = File(context.getExternalFilesDir(null), "recordings")
    private val whisper = EngineSelection(TranscriptionEngineType.WHISPER, null, "en")
    private val tinyAsr = EngineSelection(TranscriptionEngineType.TINYASR, null, "en")
    private val jfk: ByteArray = context.assets.open("jfk.wav").use { it.readBytes() }.let { it.copyOfRange(78, it.size) }

    private var keptSetting = false

    @Before
    fun rememberSettings() {
        keptSetting = PreferencesManager(context).keepRecordings
        PreferencesManager(context).keepRecordings = false
    }

    @After
    fun restoreSettings() {
        PreferencesManager(context).keepRecordings = keptSetting
    }

    private suspend fun load(selection: EngineSelection): TranscriptionEngine {
        val result = checkNotNull(TranscriptionEngineFactory.create(context, selection))
        assertEquals(selection.type, result.active)
        return result.engine
    }

    private suspend fun dictate(engine: TranscriptionEngine, pcm: ByteArray): String {
        val recorder = PlaybackRecorder(pcm)
        val pipeline = VoiceInputPipeline(context, recorder, engine, AppConfig())
        pipeline.startListening()
        recorder.awaitPlayed()
        return pipeline.stopListening()
    }

    private fun assertJfk(text: String) {
        val words = text.lowercase().replace(Regex("[^a-z ]"), "")
        assertTrue(text, words.startsWith("and so my fellow americans"))
        assertTrue(text, words.endsWith("ask what you can do for your country"))
        assertEquals(text, 1, Regex("fellow americans").findAll(words).count())
    }

    private fun silence(seconds: Int, level: Int = 8): ByteArray {
        val random = Random(1)
        return ByteArray(seconds * 32000).also { out ->
            for (i in out.indices step 2) {
                val sample = random.nextInt(-level, level + 1)
                out[i] = sample.toByte()
                out[i + 1] = (sample shr 8).toByte()
            }
        }
    }

    @Test
    fun bothEnginesTranscribeLiveAudioToTheLastWord() = runBlocking {
        for (selection in listOf(whisper, tinyAsr)) {
            val engine = load(selection)
            assertJfk(dictate(engine, jfk))
            engine.release()
        }
    }

    @Test
    fun bothEnginesTranscribeARecordedNote() = runBlocking {
        for (selection in listOf(whisper, tinyAsr)) {
            val engine = load(selection)
            val pipeline = VoiceInputPipeline(context, PlaybackRecorder(ByteArray(0)), engine, AppConfig())
            pipeline.feedFileAudio(jfk)
            assertJfk(pipeline.getFinalText())
            assertJfk(pipeline.getRawText())
            pipeline.release()
        }
    }

    /** A sentence can take longer to decode than to say; nothing recorded meanwhile, or just before stop, may be lost. */
    @Test
    fun everyRecordedByteReachesASlowEngine() = runBlocking {
        val received = java.io.ByteArrayOutputStream()
        val slow = object : StreamingTranscriptionEngine {
            override val engineId = "slow"
            override suspend fun initialize() = true
            override suspend fun startStream(onLineCompleted: (String) -> Unit) = Unit
            override suspend fun feedAudio(audioData: ByteArray) { delay(10); received.write(audioData) }
            override suspend fun stopStream() = ""
            override suspend fun transcribe(audioData: ByteArray) = TranscriptionResult("", "en")
            override fun getModelInfo() = ModelInfo("slow", "", "en", true)
            override fun release() = Unit
        }
        dictate(slow, jfk)
        assertArrayEquals(jfk, received.toByteArray())
    }

    @Test
    fun personalWordsChangeTheSpellingFromTheNextDictation() = runBlocking {
        var words = ""
        val engine = TinyAsrEngine(store, TinyAsrProvider.models.first(), "en") { words }
        assertTrue(engine.initialize())
        val plain = dictate(engine, jfk)
        words = "fellow-Americans, Кирилица 😀"
        val biased = dictate(engine, jfk)
        words = ""
        assertEquals(plain, dictate(engine, jfk))
        assertTrue(biased, biased.contains("fellow-Americans"))
        engine.release()
    }

    /** The unpatched library cuts the first word when audio comes in microphone-sized chunks. */
    @Test
    fun chunkSizeDoesNotChangeTheText() = runBlocking {
        val engine = load(tinyAsr) as StreamingTranscriptionEngine
        for (cutMs in listOf(300, 3400)) {
            val pcm = ByteArray(3 * 32000) + jfk.copyOfRange(cutMs * 32, jfk.size)
            val texts = listOf(1024, 2048, 32000, pcm.size).map { chunk ->
                engine.startStream {}
                for (at in pcm.indices step chunk) engine.feedAudio(pcm.copyOfRange(at, minOf(at + chunk, pcm.size)))
                engine.stopStream()
            }
            assertEquals(texts.toString(), 1, texts.toSet().size)
        }
        engine.release()
    }

    @Test
    fun switchingEnginesBackAndForthKeepsBothWorking() = runBlocking {
        for (selection in listOf(tinyAsr, whisper, tinyAsr, whisper, tinyAsr)) {
            val engine = load(selection)
            assertJfk(dictate(engine, jfk))
            engine.release()
        }
    }

    @Test
    fun consecutiveSessionsGiveTheSameText() = runBlocking {
        val engine = load(tinyAsr)
        val texts = List(4) { dictate(engine, jfk) }
        assertEquals(setOf(texts.first()), texts.toSet())
        engine.release()
    }

    @Test
    fun tinyAsrWritesNothingOnSilence() = runBlocking {
        val engine = load(tinyAsr)
        assertEquals("", dictate(engine, silence(20)))
        assertEquals("", dictate(engine, ByteArray(0)))
        engine.release()
    }

    @Test
    fun speechAroundLongPausesIsComplete() = runBlocking {
        val engine = load(tinyAsr)
        val text = dictate(engine, jfk + silence(15) + jfk + silence(8)).lowercase()
        assertEquals(text, 2, Regex("fellow americans").findAll(text).count())
        assertEquals(text, 2, Regex("for your country").findAll(text).count())
        engine.release()
    }

    @Test
    fun rapidStartAndStopLeavesAWorkingPipeline() = runBlocking {
        val engine = load(tinyAsr)
        val recorder = PlaybackRecorder(jfk)
        val pipeline = VoiceInputPipeline(context, recorder, engine, AppConfig())
        repeat(15) {
            val start = launch { pipeline.startListening() }
            delay(it * 7L)
            start.join()
            if (it % 2 == 0) pipeline.stopListening() else pipeline.cancelListening()
        }
        pipeline.startListening()
        recorder.awaitPlayed()
        assertJfk(pipeline.stopListening())
        pipeline.release()
    }

    @Test
    fun startDuringTheLastSessionsStopIsNotLost() = runBlocking {
        for (selection in listOf(whisper, tinyAsr)) {
            val engine = load(selection)
            val recorder = PlaybackRecorder(jfk)
            val pipeline = VoiceInputPipeline(context, recorder, engine, AppConfig())
            pipeline.startListening()
            recorder.awaitPlayed()
            val stop = launch { assertJfk(pipeline.stopListening()) }
            delay(5)
            pipeline.startListening()
            stop.join()
            recorder.awaitPlayed()
            assertJfk(pipeline.stopListening())
            pipeline.release()
        }
    }

    @Test
    fun cancellingInferenceLeavesTheEngineUsable() = runBlocking {
        val engine = load(tinyAsr)
        val long = ByteArray(jfk.size * 20) { jfk[it % jfk.size] }
        val job = launch { engine.transcribe(long) }
        delay(300)
        val cancelledAt = System.currentTimeMillis()
        job.cancelAndJoin()
        assertTrue(System.currentTimeMillis() - cancelledAt < 3000)
        assertJfk(engine.transcribe(jfk).text)
        engine.release()
    }

    @Test
    fun releaseDuringInferenceDoesNotCrash() = runBlocking {
        val engine = load(tinyAsr)
        val job = launch { runCatching { engine.transcribe(jfk + jfk) } }
        delay(50)
        engine.release()
        engine.release()
        job.join()
        val next = load(tinyAsr)
        assertJfk(next.transcribe(jfk).text)
        next.release()
    }

    @Test
    fun longRecordingIsCompleteAndBounded() = runBlocking {
        val engine = load(tinyAsr)
        val repeats = 30 // 5.5 minutes
        val gap = silence(1)
        val long = ByteArray((jfk.size + gap.size) * repeats)
        repeat(repeats) {
            jfk.copyInto(long, it * (jfk.size + gap.size))
            gap.copyInto(long, it * (jfk.size + gap.size) + jfk.size)
        }
        val before = Debug.getNativeHeapAllocatedSize()
        val startedAt = System.currentTimeMillis()
        val text = dictate(engine, long).lowercase()
        Log.i("EngineWorkflowTest", "330s in ${System.currentTimeMillis() - startedAt}ms, native +${(Debug.getNativeHeapAllocatedSize() - before) / 1024}KB")
        assertEquals(repeats, Regex("fellow americans").findAll(text).count())
        assertTrue(Debug.getNativeHeapAllocatedSize() - before < 40_000_000)
        engine.release()
    }

    @Test
    fun loadingAndReleasingDoesNotLeak() = runBlocking {
        load(tinyAsr).apply { dictate(this, jfk) }.release()
        delay(500)
        val before = Debug.getNativeHeapAllocatedSize()
        repeat(8) {
            val engine = load(tinyAsr)
            engine.startStream {}
            engine.feedAudio(jfk) // left open on purpose: release() must close it
            engine.release()
        }
        delay(500)
        val grown = Debug.getNativeHeapAllocatedSize() - before
        assertTrue("native heap grew by $grown", grown < 8_000_000)
    }

    private fun TranscriptionEngine.startStream(onLine: (String) -> Unit) =
        runBlocking { (this@startStream as StreamingTranscriptionEngine).startStream(onLine) }

    private fun TranscriptionEngine.feedAudio(pcm: ByteArray) =
        runBlocking { (this@feedAudio as StreamingTranscriptionEngine).feedAudio(pcm) }

    @Test
    fun damagedModelCopyIsRepaired() = runBlocking {
        load(tinyAsr).release()
        val installed = store.location("en-ru-uk.tzf")
        val size = installed.length()
        installed.writeBytes(Random(3).nextBytes(size.toInt()))
        load(tinyAsr).apply { assertJfk(dictate(this, jfk)) }.release()
        installed.writeBytes(ByteArray(1000))
        load(tinyAsr).release()
        assertEquals(size, installed.length())
    }

    @Test
    fun languageWithoutAModelFallsBackToWhisper() = runBlocking {
        val result = checkNotNull(TranscriptionEngineFactory.create(context, tinyAsr.copy(language = "de")))
        assertEquals(TranscriptionEngineType.WHISPER, result.active)
        assertEquals(TranscriptionEngineType.TINYASR, result.requested)
        assertJfk(dictate(result.engine, jfk))
        result.engine.release()
    }

    @Test
    fun invalidLanguageIsReportedNotGuessed() = runBlocking {
        val engine = TinyAsrProvider.create(context, TinyAsrProvider.models.first(), "en,ru")
        assertTrue(engine.initialize())
        val error = assertThrows(IllegalStateException::class.java) { runBlocking { engine.transcribe(jfk) } }
        assertTrue(error.message, error.message!!.contains("several languages"))
        engine.release()
    }

    @Test
    fun languageChoosesTheBulgarianModel() = runBlocking {
        val engine = load(tinyAsr.copy(language = "bg"))
        assertEquals("tinyasr-bg-sr-hr-bs-sl-mk.tzf", engine.engineId)
        engine.release()
    }

    @Test
    fun recordingsAreKeptOnlyWhenAskedAndNeverWhenCancelled() = runBlocking {
        val before = archiveDir.list().orEmpty().toSet()
        val engine = load(tinyAsr)
        val recorder = PlaybackRecorder(jfk)
        val pipeline = VoiceInputPipeline(context, recorder, engine, AppConfig())

        pipeline.startListening(); recorder.awaitPlayed(); pipeline.stopListening()
        PreferencesManager(context).keepRecordings = true
        pipeline.startListening(); recorder.awaitPlayed(); pipeline.cancelListening()
        assertEquals(before, archiveDir.list().orEmpty().toSet())

        pipeline.startListening(); recorder.awaitPlayed()
        val text = pipeline.stopListening()
        val added = archiveDir.listFiles().orEmpty().filter { it.name !in before }
        val entry = Gson().fromJson(added.single { it.extension == "json" }.readText(), RecordingArchive.Entry::class.java)
        assertEquals(text, entry.processedText)
        assertEquals("tinyasr-en-ru-uk.tzf", entry.engine)
        assertArrayEquals(RecordingArchive.wav(jfk, 16000), File(archiveDir, entry.audio).readBytes())
        added.forEach { it.delete() }
        pipeline.release()
    }
}
