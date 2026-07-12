package com.voiceinput.core

import ai.moonshine.voice.JNI
import ai.moonshine.voice.Transcript
import com.voiceinput.onnx.TensorUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Batch-compatible Moonshine adapter for local proof work.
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
    private var transcriberHandle: Int = -1

    override suspend fun initialize(): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (transcriberHandle >= 0) {
                return@withLock true
            }

            val missingFiles = requiredModelFiles().filterNot { it.isFile }
            if (missingFiles.isNotEmpty()) {
                return@withLock false
            }

            try {
                JNI.ensureLibraryLoaded()
                val handle = JNI.moonshineLoadTranscriberFromFiles(
                    modelDir.absolutePath,
                    JNI.MOONSHINE_MODEL_ARCH_SMALL_STREAMING,
                    emptyArray<Any>()
                )
                if (handle < 0) {
                    return@withLock false
                }

                transcriberHandle = handle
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
            check(transcriberHandle >= 0) { "Moonshine engine not initialized. Call initialize() first." }

            val startTimeMs = System.currentTimeMillis()
            val audioFloats = TensorUtils.convertPcmToFloatArray(audioData)
            val transcript = transcribeStreaming(audioFloats)

            TranscriptionResult(
                text = transcript?.text().orEmpty().trim(),
                language = language,
                segments = transcript.toSegments(),
                confidence = 1.0f,
                processingTimeMs = System.currentTimeMillis() - startTimeMs
            )
        }
    }

    override fun getModelInfo(): ModelInfo {
        return ModelInfo(
            name = MODEL_NAME,
            path = modelDir.absolutePath,
            language = language,
            isInitialized = transcriberHandle >= 0,
            type = "Moonshine Voice"
        )
    }

    private fun transcribeStreaming(audioFloats: FloatArray): Transcript? {
        val handle = transcriberHandle
        val streamHandle = JNI.moonshineCreateStream(handle, 0)
        check(streamHandle >= 0) { "Failed to create Moonshine stream" }

        return try {
            JNI.moonshineStartStream(handle, streamHandle)

            var latestTranscript: Transcript? = null
            var offset = 0
            var samplesSinceUpdate = 0
            val chunkSizeSamples = 1600
            val updateIntervalSamples = 8000
            while (offset < audioFloats.size) {
                val end = minOf(offset + chunkSizeSamples, audioFloats.size)
                val chunk = audioFloats.copyOfRange(offset, end)
                JNI.moonshineAddAudioToStream(handle, streamHandle, chunk, chunk.size, SAMPLE_RATE)
                samplesSinceUpdate += chunk.size
                if (samplesSinceUpdate >= updateIntervalSamples) {
                    latestTranscript = JNI.moonshineTranscribeStream(handle, streamHandle, 0)
                    samplesSinceUpdate = 0
                }
                offset = end
            }

            JNI.moonshineStopStream(handle, streamHandle)
            JNI.moonshineTranscribeStream(handle, streamHandle, JNI.MOONSHINE_FLAG_FORCE_UPDATE) ?: latestTranscript
        } finally {
            JNI.moonshineFreeStream(handle, streamHandle)
        }
    }

    override fun release() {
        val handle = transcriberHandle
        if (handle >= 0) {
            JNI.moonshineFreeTranscriber(handle)
            transcriberHandle = -1
        }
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

private fun Transcript?.toSegments(): List<TranscriptionSegment> {
    val lines = this?.lines ?: return emptyList()
    return lines.map { line ->
        TranscriptionSegment(
            text = line.text.orEmpty(),
            startTime = line.startTime,
            endTime = line.startTime + line.duration,
            confidence = 1.0f
        )
    }
}