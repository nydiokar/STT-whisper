package com.voiceinput.core

import ai.moonshine.voice.JNI
import ai.moonshine.voice.Transcriber
import ai.moonshine.voice.Transcript
import ai.moonshine.voice.TranscriptLine
import com.voiceinput.onnx.TensorUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Batch-compatible Moonshine adapter for local proof work.
 *
 * Drives the official [Transcriber] wrapper's non-streaming call for a complete
 * PCM segment. This mirrors the reference moonshine_voice Python binding, which
 * transcribes the same Small Streaming model files via
 * transcribe_without_streaming and reads text from transcript.lines (the
 * transcript's own text() is null). The streaming start/addAudio/stop lifecycle
 * is VAD-gated and emitted no lines for whole-file segments on device.
 *
 * The model directory must contain Moonshine Small Streaming files downloaded by
 * moonshine_voice.download for --language en --model-arch 4.
 */
class MoonshineTranscriptionEngine(
    private val modelDir: File,
    private val language: String = "en"
) : TranscriptionEngine {

    companion object {
        private const val MODEL_NAME = "moonshine-small-streaming"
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
                    JNI.MOONSHINE_MODEL_ARCH_SMALL_STREAMING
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

    override suspend fun transcribe(audioData: ByteArray): TranscriptionResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            val instance = transcriber
            check(instance != null) { "Moonshine engine not initialized. Call initialize() first." }

            val startTimeMs = System.currentTimeMillis()
            val audioFloats = TensorUtils.convertPcmToFloatArray(audioData)
            // arg2 is sample rate, arg3 (via the 2-arg overload) is transcribeFlags = 0.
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
