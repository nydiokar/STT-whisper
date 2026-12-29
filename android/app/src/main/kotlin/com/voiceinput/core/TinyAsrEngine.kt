package com.voiceinput.core

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.voiceinput.config.ConfigRepository
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.Executors

/**
 * TinyASR adapter.
 *
 * Audio is pushed into tinyasr's recording API as it is captured. The library runs its own Silero VAD
 * and end-of-turn detection and decodes each sentence once, with full context, at the pause that ends
 * it, so lines are final when they arrive and stopping only has to decode what is still open. Its live
 * session API (partial / commit / replace events) also re-decodes the open sentence three times a second
 * to refresh provisional text, which no screen of this app shows; see docs/android/TINYASR.md for the cost.
 *
 * The library is single-threaded per model and its worker threads inherit the caller's CPU affinity, so
 * every native call runs on one dedicated thread that the native side pins to the fast cores.
 */
class TinyAsrEngine(
    private val store: TinyAsrModelStore,
    private val model: EngineModel,
    private val language: String,
    private val personalWords: () -> String = { "" }
) : StreamingTranscriptionEngine {

    private companion object {
        const val TAG = "TinyAsrEngine"
        const val MAX_THREADS = 4
        const val DEFAULT_BEAM = 0
        const val BYTES_PER_MS = 32
        const val BLOCK_BYTES = 1000 * BYTES_PER_MS
    }

    override val engineId: String = "tinyasr-${model.id}"
    override val needsHallucinationFilter: Boolean = false

    private val executor = Executors.newSingleThreadExecutor { Thread(it, "tinyasr") }
    private val worker = executor.asCoroutineDispatcher()

    // Touched only on [worker].
    private var models = 0L
    private var session = 0L
    private var onLine: ((String) -> Unit)? = null
    private val lines = mutableListOf<String>()

    @Volatile
    private var initialized = false

    override suspend fun initialize(): Boolean = withContext(worker) {
        if (models == 0L) models = load()
        initialized = models != 0L
        initialized
    }

    /** A copy that does not load is replaced once from the APK before giving up. */
    private fun load(): Long {
        for (reinstall in listOf(false, true)) {
            try {
                val modelFile = store.resolve(model.id, reinstall)
                val vadFile = store.resolve(TinyAsrModelStore.VAD, reinstall)
                return TinyAsrNative.load(modelFile.absolutePath, vadFile.absolutePath, MAX_THREADS)
            } catch (e: IOException) {
                Log.e(TAG, "Model files of ${model.id} are not usable", e)
            } catch (e: IllegalStateException) {
                Log.e(TAG, "Cannot load ${model.id}: ${e.message}")
            } catch (e: LinkageError) {
                Log.e(TAG, "Native library is not usable on this device", e)
                return 0L
            }
        }
        return 0L
    }

    /** Personal words are read each time, so a change in Settings applies to the next dictation. */
    private fun open(): Long {
        val file = TinyAsrNative.open(models, language, DEFAULT_BEAM)
        val words = personalWords()
        if (words.isNotBlank()) TinyAsrNative.setWords(file, words.toByteArray())
        return file
    }

    override suspend fun startStream(onLineCompleted: (String) -> Unit) = withContext(worker) {
        check(models != 0L) { "TinyASR engine not initialized. Call initialize() first." }
        closeSession()
        lines.clear()
        onLine = onLineCompleted
        session = open()
    }

    override suspend fun feedAudio(audioData: ByteArray) = withContext(worker) {
        if (session != 0L) {
            TinyAsrNative.push(session, audioData)
            deliverLines()
        }
    }

    override suspend fun stopStream(): String = withContext(worker) {
        if (session != 0L) {
            try {
                TinyAsrNative.finish(session)
                deliverLines()
            } finally {
                closeSession()
            }
        }
        lines.joinToString(" ")
    }

    private fun deliverLines() {
        while (true) {
            val line = TinyAsrText.line(TinyAsrNative.next(session) ?: return)
            if (line.isNotEmpty()) {
                lines += line
                onLine?.invoke(line)
            }
        }
    }

    /** A whole recording of any length. Cancellable between seconds of audio. */
    override suspend fun transcribe(audioData: ByteArray): TranscriptionResult = withContext(worker) {
        check(models != 0L) { "TinyASR engine not initialized. Call initialize() first." }
        val startedAt = System.currentTimeMillis()
        val file = open()
        val text = mutableListOf<String>()
        try {
            fun drain() {
                while (true) text += TinyAsrText.line(TinyAsrNative.next(file) ?: return)
            }
            for (at in audioData.indices step BLOCK_BYTES) {
                ensureActive()
                TinyAsrNative.push(file, audioData.copyOfRange(at, minOf(at + BLOCK_BYTES, audioData.size)))
                drain()
            }
            TinyAsrNative.finish(file)
            drain()
        } finally {
            TinyAsrNative.close(file)
        }
        TranscriptionResult(
            text = text.filter { it.isNotEmpty() }.joinToString(" "),
            language = language,
            processingTimeMs = System.currentTimeMillis() - startedAt,
            audioDurationMs = (audioData.size / BYTES_PER_MS).toLong()
        )
    }

    private fun closeSession() {
        if (session != 0L) TinyAsrNative.close(session)
        session = 0L
        onLine = null
    }

    override fun getModelInfo(): ModelInfo = ModelInfo(
        name = engineId,
        path = store.location(model.id).absolutePath,
        language = language,
        isInitialized = initialized,
        type = "TinyASR INT4 (CPU)"
    )

    /** Queued behind any running native call, so nothing is freed while in use. */
    override fun release() {
        initialized = false
        if (executor.isShutdown) return
        executor.execute {
            closeSession()
            if (models != 0L) TinyAsrNative.free(models)
            models = 0L
        }
        executor.shutdown()
    }
}

/** Turns the library's word lists into text. */
internal object TinyAsrText {
    data class Word(val text: String = "", val join: Boolean = false)

    private val gson = Gson()
    private val wordList = object : TypeToken<List<Word>>() {}.type

    fun line(json: ByteArray): String {
        val words: List<Word> = gson.fromJson(String(json, Charsets.UTF_8), wordList) ?: emptyList()
        return words.fold(StringBuilder()) { out, word ->
            if (out.isNotEmpty() && !word.join) out.append(' ')
            out.append(word.text)
        }.toString().trim().removeSuffix("...") // the library's mark for "stopped mid-sentence"; nobody dictated it
    }
}

/**
 * Model files on disk. tinyasr reads them by path, so packs bundled in the APK are copied out on first
 * use; a pack placed in the directory by hand (adb) works without being bundled.
 */
class TinyAsrModelStore(private val context: Context) {

    companion object {
        const val VAD = "silero_vad.onnx"
        private const val ASSET_DIR = "tinyasr"

        /** Names the published model revision, so an update of the packs never reuses old copies. */
        private const val INSTALL_DIR = "tinyasr-0b8ad96"
    }

    private val dir: File get() = File(ConfigRepository(context).getModelsDir(), INSTALL_DIR)

    fun location(name: String): File = File(dir, name)

    fun isAvailable(name: String): Boolean = location(name).isFile || bundledSize(name) != null

    /** @throws IOException when the file is neither installed nor bundled, or cannot be copied. */
    fun resolve(name: String, reinstall: Boolean): File {
        val target = location(name)
        val size = bundledSize(name)
        if (target.isFile && (size == null || (!reinstall && target.length() == size))) return target
        if (size == null) throw FileNotFoundException("$name is not installed and not bundled")

        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create $dir")
        val partial = File(dir, "$name.part")
        try {
            context.assets.open("$ASSET_DIR/$name").use { input -> partial.outputStream().use { input.copyTo(it) } }
            if (partial.length() != size || !partial.renameTo(target)) throw IOException("Cannot install $name")
        } finally {
            partial.delete()
        }
        return target
    }

    /** Assets of these types are stored uncompressed (see androidResources in build.gradle.kts). */
    private fun bundledSize(name: String): Long? = try {
        context.assets.openFd("$ASSET_DIR/$name").use { it.length }
    } catch (e: IOException) {
        null
    }
}
