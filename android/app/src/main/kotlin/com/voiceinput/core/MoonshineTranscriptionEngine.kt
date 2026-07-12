package com.voiceinput.core

import ai.moonshine.voice.JNI
import ai.moonshine.voice.Transcriber
import ai.moonshine.voice.Transcript
import ai.moonshine.voice.TranscriptEvent
import ai.moonshine.voice.TranscriptLine
import android.util.Log
import com.voiceinput.onnx.TensorUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.function.Consumer

/**
 * Moonshine Small Streaming adapter.
 *
 * Implements both boundaries:
 *  - [StreamingTranscriptionEngine]: the primary path. Drives the official
 *    [Transcriber] wrapper's start/addAudio/stop lifecycle so Moonshine's own
 *    VAD, segmentation and repetition guard run live. Completed transcript lines
 *    are delivered as the model finalizes them. This is how the reference
 *    moonshine_voice binding is meant to be used.
 *  - [TranscriptionEngine.transcribe] (batch): retained for one-shot diagnostics
 *    (JFK / recorder replay). Uses transcribeWithoutStreaming and reads text from
 *    transcript.lines (the transcript's own text() is null).
 *
 * The model directory must contain Moonshine Small Streaming files downloaded by
 * moonshine_voice.download for --language en --model-arch 4.
 */
class MoonshineTranscriptionEngine(
    private val modelDir: File,
    private val language: String = "en"
) : StreamingTranscriptionEngine {

    companion object {
        private const val TAG = "MoonshineEngine"
        private const val MODEL_NAME = "moonshine-medium-streaming"
        private const val SAMPLE_RATE = 16000

        private const val ADAPTER_FILENAME = "adapter.ort"
        private const val CROSS_KV_FILENAME = "cross_kv.ort"
        private const val DECODER_KV_FILENAME = "decoder_kv.ort"
        private const val ENCODER_FILENAME = "encoder.ort"
        private const val FRONTEND_FILENAME = "frontend.ort"
        private const val STREAMING_CONFIG_FILENAME = "streaming_config.json"
        private const val TOKENIZER_FILENAME = "tokenizer.bin"
    }

    override val engineId: String = MODEL_NAME

    private val mutex = Mutex()
    private var transcriber: Transcriber? = null

    // Streaming session state (guarded by mutex).
    private var streamListener: Consumer<TranscriptEvent>? = null
    private val committedLineIds = HashSet<Long>()
    private val committedText = StringBuilder()
    private var fedChunks = 0
    private var fedSamples = 0

    override suspend fun initialize(): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (transcriber != null) {
                return@withLock true
            }

            val missingFiles = requiredModelFiles().filterNot { it.isFile }
            if (missingFiles.isNotEmpty()) {
                return@withLock false
            }

            try {
                JNI.ensureLibraryLoaded()
                val instance = Transcriber()
                instance.loadFromFiles(
                    modelDir.absolutePath,
                    JNI.MOONSHINE_MODEL_ARCH_MEDIUM_STREAMING
                )
                transcriber = instance
                true
            } catch (e: UnsatisfiedLinkError) {
                false
            } catch (e: RuntimeException) {
                false
            }
        }
    }

    // --- Streaming path -----------------------------------------------------

    override suspend fun startStream(onLineCompleted: (String) -> Unit) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val instance = transcriber
            check(instance != null) { "Moonshine engine not initialized. Call initialize() first." }

            // Clear any prior session.
            streamListener?.let { instance.removeListener(it) }
            committedLineIds.clear()
            committedText.setLength(0)
            fedChunks = 0
            fedSamples = 0

            val listener = Consumer<TranscriptEvent> { event ->
                val line = when (event) {
                    is TranscriptEvent.LineStarted -> event.line
                    is TranscriptEvent.LineUpdated -> event.line
                    is TranscriptEvent.LineTextChanged -> event.line
                    is TranscriptEvent.LineCompleted -> event.line
                    else -> null
                }
                if (line != null) {
                    Log.d(TAG, "event=${event.javaClass.simpleName} id=${line.id} new=${line.isNew} upd=${line.isUpdated} complete=${line.isComplete} text='${line.text}'")
                }
                if (event is TranscriptEvent.LineCompleted) {
                    val l = event.line
                    // Guard against duplicate LineCompleted for the same id.
                    if (committedLineIds.add(l.id)) {
                        val text = l.text.orEmpty().trim()
                        if (text.isNotEmpty()) {
                            if (committedText.isNotEmpty()) committedText.append(' ')
                            committedText.append(text)
                            onLineCompleted(text)
                        }
                    }
                } else if (event is TranscriptEvent.Error) {
                    Log.e(TAG, "stream error", event.cause)
                }
            }
            streamListener = listener
            instance.addListener(listener)
            instance.start()
        }
    }

    override suspend fun feedAudio(audioData: ByteArray) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val instance = transcriber ?: return@withContext
            val floats = TensorUtils.convertPcmToFloatArray(audioData)
            var peak = 0f
            for (f in floats) { val a = if (f < 0) -f else f; if (a > peak) peak = a }
            fedChunks++
            fedSamples += floats.size
            if (fedChunks <= 3 || fedChunks % 20 == 0) {
                Log.d(TAG, "feedAudio #$fedChunks: ${floats.size} samples, peak=$peak (totalSamples=$fedSamples)")
            }
            // addAudio triggers the wrapper's implicit transcribe + event emission
            // on its own update cadence. NOTE: the Android JNI's second addAudio
            // arg is the SAMPLE RATE (16000), not the sample count — passing the
            // count makes the native decoder misread the audio and emit no lines.
            instance.addAudio(floats, SAMPLE_RATE)
        }
    }

    override suspend fun stopStream(): String = withContext(Dispatchers.IO) {
        mutex.withLock {
            val instance = transcriber
            if (instance == null) return@withContext committedText.toString().trim()

            // stop() flushes remaining speech and emits final LineCompleted events
            // through the listener before returning.
            Log.d(TAG, "stopStream: fedChunks=$fedChunks fedSamples=$fedSamples committedLines=${committedLineIds.size}")
            instance.stop()
            Log.d(TAG, "stopStream after stop(): committedText='${committedText}'")
            streamListener?.let { instance.removeListener(it) }
            streamListener = null
            committedText.toString().trim()
        }
    }

    // --- Batch path (diagnostics) ------------------------------------------

    override suspend fun transcribe(audioData: ByteArray): TranscriptionResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            val instance = transcriber
            check(instance != null) { "Moonshine engine not initialized. Call initialize() first." }

            val startTimeMs = System.currentTimeMillis()
            val audioFloats = TensorUtils.convertPcmToFloatArray(audioData)
            val transcript: Transcript? =
                instance.transcribeWithoutStreaming(audioFloats, SAMPLE_RATE)
            val lines = transcript?.lines.orEmpty()

            TranscriptionResult(
                text = lines.joinToString(" ") { it.text.orEmpty().trim() }.trim(),
                language = language,
                segments = lines.toSegments(),
                confidence = 1.0f,
                processingTimeMs = System.currentTimeMillis() - startTimeMs,
                // 16kHz mono PCM16: 2 bytes/sample, 16 samples/ms => bytes / 32.
                audioDurationMs = (audioData.size / (SAMPLE_RATE * 2 / 1000)).toLong()
            )
        }
    }

    override fun getModelInfo(): ModelInfo {
        return ModelInfo(
            name = MODEL_NAME,
            path = modelDir.absolutePath,
            language = language,
            isInitialized = transcriber != null,
            type = "Moonshine Voice"
        )
    }

    override fun release() {
        transcriber = null
        streamListener = null
        committedLineIds.clear()
        committedText.setLength(0)
    }

    private fun requiredModelFiles(): List<File> {
        return listOf(
            File(modelDir, ADAPTER_FILENAME),
            File(modelDir, CROSS_KV_FILENAME),
            File(modelDir, DECODER_KV_FILENAME),
            File(modelDir, ENCODER_FILENAME),
            File(modelDir, FRONTEND_FILENAME),
            File(modelDir, STREAMING_CONFIG_FILENAME),
            File(modelDir, TOKENIZER_FILENAME)
        )
    }
}

private fun List<TranscriptLine>.toSegments(): List<TranscriptionSegment> {
    return map { line ->
        TranscriptionSegment(
            text = line.text.orEmpty(),
            startTime = line.startTime,
            endTime = line.startTime + line.duration,
            confidence = 1.0f
        )
    }
}
