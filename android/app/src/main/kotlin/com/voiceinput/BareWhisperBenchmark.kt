package com.voiceinput

import android.content.Context
import android.util.Log
import com.voiceinput.core.MoonshineTranscriptionEngine
import com.voiceinput.core.WhisperEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import kotlin.math.sin

/**
 * DEFINITIVE BENCHMARK TEST
 *
 * Tests ONLY whisper.cpp performance with ZERO overhead:
 * - No VAD
 * - No streaming
 * - No pipeline
 * - No audio processing
 *
 * Just: Raw audio → WhisperEngine → Result
 *
 * This gives us the TRUE performance baseline for whisper.cpp on this device.
 */
class BareWhisperBenchmark(private val context: Context) {

    companion object {
        private const val TAG = "BareWhisperBench"
        private const val SAMPLE_RATE = 16000
    }

    data class BenchmarkResult(
        val modelName: String,
        val audioLengthSec: Float,
        val threadCount: Int,
        val transcriptionTimeMs: Long,
        val realTimeFactor: Float,  // <1.0 = faster than real-time
        val transcribedText: String,
        val success: Boolean,
        val error: String? = null
    )

    /**
     * Run definitive benchmark with pre-recorded JFK audio
     */
    suspend fun benchmarkWithJFKAudio(): BenchmarkResult = withContext(Dispatchers.IO) {
        Log.i(TAG, "========================================")
        Log.i(TAG, "🔬 BARE WHISPER BENCHMARK - JFK Audio")
        Log.i(TAG, "   Model: Whisper SMALL INT8")
        Log.i(TAG, "========================================")

        val whisperEngine = WhisperEngine(context)

        try {
            // Initialize ONNX model
            Log.i(TAG, "📦 Initializing Whisper SMALL model...")
            val modelLoaded = whisperEngine.initialize()
            if (!modelLoaded) {
                return@withContext BenchmarkResult(
                    modelName = "small",
                    audioLengthSec = 0f,
                    threadCount = 0,
                    transcriptionTimeMs = 0,
                    realTimeFactor = 0f,
                    transcribedText = "",
                    success = false,
                    error = "Failed to initialize model"
                )
            }

            // Load JFK audio
            Log.i(TAG, "🎵 Loading JFK audio file...")
            val audioData = loadJFKAudio()
            if (audioData == null) {
                return@withContext BenchmarkResult(
                    modelName = "small",
                    audioLengthSec = 0f,
                    threadCount = 0,
                    transcriptionTimeMs = 0,
                    realTimeFactor = 0f,
                    transcribedText = "",
                    success = false,
                    error = "JFK audio not found in assets"
                )
            }

            val audioLengthSec = audioData.size / (SAMPLE_RATE * 2).toFloat()
            val threadCount = Runtime.getRuntime().availableProcessors()

            Log.i(TAG, "")
            Log.i(TAG, "📊 BENCHMARK PARAMETERS:")
            Log.i(TAG, "   Model: Whisper SMALL (ONNX INT8)")
            Log.i(TAG, "   Audio: ${audioLengthSec}s (${audioData.size} bytes)")
            Log.i(TAG, "   Threads: $threadCount (${Runtime.getRuntime().availableProcessors()} cores available)")
            Log.i(TAG, "   Test: Direct WhisperEngine.transcribe() with APU acceleration")
            Log.i(TAG, "")

            // THE BENCHMARK: Pure whisper.cpp call
            Log.i(TAG, "⚡ Starting transcription...")
            val startTime = System.currentTimeMillis()

            val result = whisperEngine.transcribe(audioData)

            val elapsedMs = System.currentTimeMillis() - startTime
            val realTimeFactor = elapsedMs / (audioLengthSec * 1000)

            Log.i(TAG, "")
            Log.i(TAG, "========================================")
            Log.i(TAG, "✅ BENCHMARK RESULTS:")
            Log.i(TAG, "========================================")
            Log.i(TAG, "Audio Length:      ${audioLengthSec}s")
            Log.i(TAG, "Processing Time:   ${elapsedMs}ms (${elapsedMs / 1000.0}s)")
            Log.i(TAG, "Real-Time Factor:  ${String.format("%.2f", realTimeFactor)}x")
            Log.i(TAG, "Speed:             ${if (realTimeFactor < 1.0) "⚡ FASTER than real-time" else "🐌 SLOWER than real-time"}")
            Log.i(TAG, "Transcription:     \"${result.text}\"")
            Log.i(TAG, "========================================")

            // Cleanup
            whisperEngine.release()

            return@withContext BenchmarkResult(
                modelName = "small",
                audioLengthSec = audioLengthSec,
                threadCount = threadCount,
                transcriptionTimeMs = elapsedMs,
                realTimeFactor = realTimeFactor,
                transcribedText = result.text,
                success = true
            )

        } catch (e: Exception) {
            Log.e(TAG, "❌ Benchmark failed", e)
            whisperEngine.release()
            return@withContext BenchmarkResult(
                modelName = "small",
                audioLengthSec = 0f,
                threadCount = 0,
                transcriptionTimeMs = 0,
                realTimeFactor = 0f,
                transcribedText = "",
                success = false,
                error = e.message
            )
        }
    }

    /**
     * Run definitive benchmark with Moonshine Small Streaming and pre-recorded JFK audio.
     */
    suspend fun benchmarkMoonshineWithJFKAudio(
        modelDir: File = File(context.filesDir, "voice_input_data/models/moonshine-medium-streaming")
    ): BenchmarkResult = withContext(Dispatchers.IO) {
        Log.i(TAG, "========================================")
        Log.i(TAG, "BARE MOONSHINE BENCHMARK - JFK Audio")
        Log.i(TAG, "   Model: Moonshine Small Streaming")
        Log.i(TAG, "========================================")

        val moonshineEngine = MoonshineTranscriptionEngine(modelDir = modelDir)

        try {
            Log.i(TAG, "Initializing Moonshine Small Streaming model from ${modelDir.absolutePath}...")
            val modelLoaded = moonshineEngine.initialize()
            if (!modelLoaded) {
                return@withContext BenchmarkResult(
                    modelName = "moonshine-medium-streaming",
                    audioLengthSec = 0f,
                    threadCount = 0,
                    transcriptionTimeMs = 0,
                    realTimeFactor = 0f,
                    transcribedText = "",
                    success = false,
                    error = "Failed to initialize model from ${modelDir.absolutePath}"
                )
            }

            val audioData = loadJFKAudio()
            if (audioData == null) {
                return@withContext BenchmarkResult(
                    modelName = "moonshine-medium-streaming",
                    audioLengthSec = 0f,
                    threadCount = 0,
                    transcriptionTimeMs = 0,
                    realTimeFactor = 0f,
                    transcribedText = "",
                    success = false,
                    error = "JFK audio not found in assets"
                )
            }

            val audioLengthSec = audioData.size / (SAMPLE_RATE * 2).toFloat()
            val threadCount = Runtime.getRuntime().availableProcessors()

            Log.i(TAG, "Starting Moonshine transcription...")
            val startTime = System.currentTimeMillis()

            val result = moonshineEngine.transcribe(audioData)

            val elapsedMs = System.currentTimeMillis() - startTime
            val realTimeFactor = elapsedMs / (audioLengthSec * 1000)

            Log.i(TAG, "========================================")
            Log.i(TAG, "MOONSHINE BENCHMARK RESULTS:")
            Log.i(TAG, "Audio Length:      ${audioLengthSec}s")
            Log.i(TAG, "Processing Time:   ${elapsedMs}ms (${elapsedMs / 1000.0}s)")
            Log.i(TAG, "Real-Time Factor:  ${String.format("%.2f", realTimeFactor)}x")
            Log.i(TAG, "Transcription:     \"${result.text}\"")
            Log.i(TAG, "========================================")

            moonshineEngine.release()

            val transcribedText = result.text.trim()
            return@withContext BenchmarkResult(
                modelName = "moonshine-medium-streaming",
                audioLengthSec = audioLengthSec,
                threadCount = threadCount,
                transcriptionTimeMs = elapsedMs,
                realTimeFactor = realTimeFactor,
                transcribedText = transcribedText,
                success = transcribedText.isNotEmpty(),
                error = if (transcribedText.isEmpty()) "Moonshine returned empty transcript for JFK audio" else null
            )

        } catch (e: Exception) {
            Log.e(TAG, "Moonshine benchmark failed", e)
            moonshineEngine.release()
            return@withContext BenchmarkResult(
                modelName = "moonshine-medium-streaming",
                audioLengthSec = 0f,
                threadCount = 0,
                transcriptionTimeMs = 0,
                realTimeFactor = 0f,
                transcribedText = "",
                success = false,
                error = e.message
            )
        }
    }

    /**
     * Run Whisper and Moonshine on the same JFK asset for side-by-side comparison.
     */
    suspend fun benchmarkBothWithJFKAudio(
        moonshineModelDir: File = File(context.filesDir, "voice_input_data/models/moonshine-medium-streaming")
    ): List<BenchmarkResult> = withContext(Dispatchers.IO) {
        listOf(
            benchmarkWithJFKAudio(),
            benchmarkMoonshineWithJFKAudio(moonshineModelDir)
        )
    }

    /**
     * Run Whisper and Moonshine on the exact last RecorderActivity PCM capture.
     */
    suspend fun benchmarkBothWithLastRecorderAudio(
        moonshineModelDir: File = File(context.filesDir, "voice_input_data/models/moonshine-medium-streaming")
    ): List<BenchmarkResult> = withContext(Dispatchers.IO) {
        val audioFile = File(context.filesDir, "voice_input_data/diagnostics/last_recorder_audio.pcm")
        if (!audioFile.isFile) {
            val missingResult = BenchmarkResult(
                modelName = "last-recorder-audio",
                audioLengthSec = 0f,
                threadCount = Runtime.getRuntime().availableProcessors(),
                transcriptionTimeMs = 0L,
                realTimeFactor = 0f,
                transcribedText = "",
                success = false,
                error = "Recorder PCM capture not found at ${audioFile.absolutePath}"
            )
            return@withContext listOf(missingResult)
        }

        val audioData = audioFile.readBytes()
        Log.i(TAG, "========================================")
        Log.i(TAG, "LAST RECORDER PCM REPLAY")
        Log.i(TAG, "Audio file: ${audioFile.absolutePath}")
        Log.i(TAG, "Audio bytes: ${audioData.size}")
        Log.i(TAG, "Audio length: ${audioData.size / (SAMPLE_RATE * 2).toFloat()}s")
        Log.i(TAG, "========================================")

        listOf(
            benchmarkWhisperAudio("whisper-last-recorder", audioData),
            benchmarkMoonshineAudio("moonshine-last-recorder", audioData, moonshineModelDir)
        )
    }

    private suspend fun benchmarkWhisperAudio(
        modelName: String,
        audioData: ByteArray
    ): BenchmarkResult {
        val whisperEngine = WhisperEngine(context)
        val audioLengthSec = audioData.size / (SAMPLE_RATE * 2).toFloat()
        val startTime = System.currentTimeMillis()

        return try {
            if (!whisperEngine.initialize()) {
                return BenchmarkResult(
                    modelName = modelName,
                    audioLengthSec = audioLengthSec,
                    threadCount = Runtime.getRuntime().availableProcessors(),
                    transcriptionTimeMs = 0L,
                    realTimeFactor = 0f,
                    transcribedText = "",
                    success = false,
                    error = "Failed to initialize Whisper"
                )
            }

            val result = whisperEngine.transcribe(audioData)
            val elapsedMs = System.currentTimeMillis() - startTime
            val text = result.text.trim()
            Log.i(TAG, "Replay Whisper result: ${elapsedMs}ms, text='$text'")
            BenchmarkResult(
                modelName = modelName,
                audioLengthSec = audioLengthSec,
                threadCount = Runtime.getRuntime().availableProcessors(),
                transcriptionTimeMs = elapsedMs,
                realTimeFactor = elapsedMs / (audioLengthSec * 1000),
                transcribedText = text,
                success = text.isNotEmpty(),
                error = if (text.isEmpty()) "Whisper returned empty transcript for recorder PCM" else null
            )
        } catch (e: Exception) {
            Log.e(TAG, "Replay Whisper failed", e)
            BenchmarkResult(
                modelName = modelName,
                audioLengthSec = audioLengthSec,
                threadCount = Runtime.getRuntime().availableProcessors(),
                transcriptionTimeMs = System.currentTimeMillis() - startTime,
                realTimeFactor = 0f,
                transcribedText = "",
                success = false,
                error = e.message
            )
        } finally {
            whisperEngine.release()
        }
    }

    private suspend fun benchmarkMoonshineAudio(
        modelName: String,
        audioData: ByteArray,
        modelDir: File
    ): BenchmarkResult {
        val moonshineEngine = MoonshineTranscriptionEngine(modelDir = modelDir)
        val audioLengthSec = audioData.size / (SAMPLE_RATE * 2).toFloat()
        val startTime = System.currentTimeMillis()

        return try {
            if (!moonshineEngine.initialize()) {
                return BenchmarkResult(
                    modelName = modelName,
                    audioLengthSec = audioLengthSec,
                    threadCount = Runtime.getRuntime().availableProcessors(),
                    transcriptionTimeMs = 0L,
                    realTimeFactor = 0f,
                    transcribedText = "",
                    success = false,
                    error = "Failed to initialize Moonshine from ${modelDir.absolutePath}"
                )
            }

            // Drive the streaming API (start/feedAudio 100ms/stop) to exercise the
            // same path the IME uses, not the batch one-shot.
            val committed = StringBuilder()
            moonshineEngine.startStream { line ->
                if (committed.isNotEmpty()) committed.append(' ')
                committed.append(line)
            }
            val chunkBytes = 3200 // 100ms @ 16kHz mono PCM16
            var offset = 0
            while (offset < audioData.size) {
                val end = minOf(offset + chunkBytes, audioData.size)
                moonshineEngine.feedAudio(audioData.copyOfRange(offset, end))
                offset = end
            }
            val streamFinal = moonshineEngine.stopStream()
            val elapsedMs = System.currentTimeMillis() - startTime
            val text = streamFinal.ifEmpty { committed.toString() }.trim()
            Log.i(TAG, "Replay Moonshine STREAMING result: ${elapsedMs}ms, text='$text'")
            BenchmarkResult(
                modelName = modelName,
                audioLengthSec = audioLengthSec,
                threadCount = Runtime.getRuntime().availableProcessors(),
                transcriptionTimeMs = elapsedMs,
                realTimeFactor = elapsedMs / (audioLengthSec * 1000),
                transcribedText = text,
                success = text.isNotEmpty(),
                error = if (text.isEmpty()) "Moonshine returned empty transcript for recorder PCM" else null
            )
        } catch (e: Exception) {
            Log.e(TAG, "Replay Moonshine failed", e)
            BenchmarkResult(
                modelName = modelName,
                audioLengthSec = audioLengthSec,
                threadCount = Runtime.getRuntime().availableProcessors(),
                transcriptionTimeMs = System.currentTimeMillis() - startTime,
                realTimeFactor = 0f,
                transcribedText = "",
                success = false,
                error = e.message
            )
        } finally {
            moonshineEngine.release()
        }
    }
    /**
     * Run benchmark with synthetic audio (for testing without JFK file)
     */
    suspend fun benchmarkWithSyntheticAudio(
        durationSec: Int = 5
    ): BenchmarkResult = withContext(Dispatchers.IO) {
        Log.i(TAG, "========================================")
        Log.i(TAG, "🔬 BARE WHISPER BENCHMARK - Synthetic Audio")
        Log.i(TAG, "   Model: Whisper SMALL INT8")
        Log.i(TAG, "========================================")

        val whisperEngine = WhisperEngine(context)

        try {
            // Initialize ONNX model
            Log.i(TAG, "📦 Initializing Whisper SMALL model...")
            val modelLoaded = whisperEngine.initialize()
            if (!modelLoaded) {
                return@withContext BenchmarkResult(
                    modelName = "small",
                    audioLengthSec = 0f,
                    threadCount = 0,
                    transcriptionTimeMs = 0,
                    realTimeFactor = 0f,
                    transcribedText = "",
                    success = false,
                    error = "Failed to initialize model"
                )
            }

            // Generate synthetic audio
            Log.i(TAG, "🎵 Generating ${durationSec}s synthetic audio...")
            val audioData = generateSyntheticAudio(durationSec)
            val audioLengthSec = audioData.size / (SAMPLE_RATE * 2).toFloat()
            val threadCount = Runtime.getRuntime().availableProcessors()

            Log.i(TAG, "")
            Log.i(TAG, "📊 BENCHMARK PARAMETERS:")
            Log.i(TAG, "   Model: Whisper SMALL (ONNX INT8)")
            Log.i(TAG, "   Audio: ${audioLengthSec}s synthetic (${audioData.size} bytes)")
            Log.i(TAG, "   Threads: $threadCount")
            Log.i(TAG, "")

            // THE BENCHMARK
            Log.i(TAG, "⚡ Starting transcription...")
            val startTime = System.currentTimeMillis()

            val result = whisperEngine.transcribe(audioData)

            val elapsedMs = System.currentTimeMillis() - startTime
            val realTimeFactor = elapsedMs / (audioLengthSec * 1000)

            Log.i(TAG, "")
            Log.i(TAG, "========================================")
            Log.i(TAG, "✅ BENCHMARK RESULTS:")
            Log.i(TAG, "========================================")
            Log.i(TAG, "Audio Length:      ${audioLengthSec}s")
            Log.i(TAG, "Processing Time:   ${elapsedMs}ms")
            Log.i(TAG, "Real-Time Factor:  ${String.format("%.2f", realTimeFactor)}x")
            Log.i(TAG, "Transcription:     \"${result.text}\"")
            Log.i(TAG, "========================================")

            whisperEngine.release()

            return@withContext BenchmarkResult(
                modelName = "small",
                audioLengthSec = audioLengthSec,
                threadCount = threadCount,
                transcriptionTimeMs = elapsedMs,
                realTimeFactor = realTimeFactor,
                transcribedText = result.text,
                success = true
            )

        } catch (e: Exception) {
            Log.e(TAG, "❌ Benchmark failed", e)
            whisperEngine.release()
            return@withContext BenchmarkResult(
                modelName = "small",
                audioLengthSec = 0f,
                threadCount = 0,
                transcriptionTimeMs = 0,
                realTimeFactor = 0f,
                transcribedText = "",
                success = false,
                error = e.message
            )
        }
    }

    /**
     * Load JFK audio from assets
     */
    private fun loadJFKAudio(): ByteArray? {
        return try {
            val inputStream: InputStream = context.assets.open("jfk.wav")
            // Skip WAV header (44 bytes standard)
            inputStream.skip(44)
            val audioData = inputStream.readBytes()
            inputStream.close()
            Log.i(TAG, "✅ Loaded JFK audio: ${audioData.size} bytes")
            audioData
        } catch (e: Exception) {
            Log.e(TAG, "❌ Failed to load JFK audio", e)
            null
        }
    }

    /**
     * Generate synthetic audio for benchmarking
     */
    private fun generateSyntheticAudio(durationSec: Int): ByteArray {
        val numSamples = SAMPLE_RATE * durationSec
        val audioData = ByteArray(numSamples * 2) // 16-bit = 2 bytes per sample

        for (i in 0 until numSamples) {
            // Generate a mix of frequencies (simulate speech-like audio)
            val t = i.toFloat() / SAMPLE_RATE
            val sample = (
                sin(2.0 * Math.PI * 200.0 * t) * 0.3 +  // Low frequency
                sin(2.0 * Math.PI * 800.0 * t) * 0.2 +  // Mid frequency
                sin(2.0 * Math.PI * 1500.0 * t) * 0.1   // High frequency
            ).toFloat()

            val scaledSample = (sample * 10000).toInt().coerceIn(-32768, 32767).toShort()

            // Convert to little-endian bytes
            audioData[i * 2] = (scaledSample.toInt() and 0xFF).toByte()
            audioData[i * 2 + 1] = ((scaledSample.toInt() shr 8) and 0xFF).toByte()
        }

        return audioData
    }
}
