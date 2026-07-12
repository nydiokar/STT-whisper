package com.voiceinput.core

import android.content.Context
import android.util.Log
import com.voiceinput.config.AppConfig
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Complete voice input pipeline connecting all components with VAD
 * Mirrors desktop/voice_input_service/service.py VoiceInputService
 *
 * Pipeline flow (Phase 3 with VAD):
 * AudioRecorder → AudioProcessor (with SileroVAD) → ONNX Whisper (APU accelerated) → TextProcessor → Output
 *
 * Now using ONNX Runtime for 45x faster transcription via Samsung AI chip!
 */
class VoiceInputPipeline(
    private val context: Context,
    private val audioRecorder: AudioRecorder,
    private val transcriptionEngine: TranscriptionEngine,
    private val config: AppConfig,
    private val onResult: ((TranscriptionResult) -> Unit)? = null,
    private val onAudioChunk: ((ByteArray) -> Unit)? = null
) {

    companion object {
        private const val TAG = "VoiceInputPipeline"
    }

    private val textProcessor = TextProcessor()
    private val audioProcessor: AudioProcessor

    // Memory management coordination
    private val memoryManager = MemoryManager(context)

    // State (using AtomicBoolean for thread-safety)
    private val isRunning = AtomicBoolean(false)
    private var job: Job? = null
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    // Accumulated text (using desktop approach - immediate streaming)
    private var accumulatedText = ""

    // Callbacks
    private var onTranscriptionUpdate: ((String) -> Unit)? = null
    private var onError: ((Exception) -> Unit)? = null

    // Performance metrics
    private var transcriptionCount = 0
    private var totalProcessingTime = 0L
    private var totalAudioMs = 0L

    init {
        setupMemoryManagement()

        // Initialize AudioProcessor with VAD (Phase 3 integration)
        audioProcessor = AudioProcessor(
            context = context,
            transcriptionEngine = transcriptionEngine,
            textProcessor = textProcessor,
            config = config,
            onResult = { result ->
                handleTranscriptionResult(result)
            }
        )
    }

    /**
     * Set up coordinated memory management across all pipeline components
     */
    private fun setupMemoryManagement() {
        memoryManager.setMemoryWarningCallback {
            Log.w(TAG, "🟡 Pipeline memory warning - optimizing resources")
            // Could implement intelligent resource management here
            scope.launch {
                if (!isRunning.get()) {
                    // If pipeline not running, suggest cleanup
                    Log.i(TAG, "Pipeline idle during memory warning - ready for cleanup")
                }
            }
        }

        memoryManager.setMemoryCriticalCallback {
            Log.e(TAG, "🔴 Pipeline memory critical - emergency measures")
            scope.launch {
                if (isRunning.get()) {
                    Log.w(TAG, "Critical memory during active pipeline - considering pause")
                    // Could implement emergency pause/resume here
                }
                memoryManager.requestGarbageCollection("Pipeline critical memory")
            }
        }

        memoryManager.setLowMemoryCallback {
            Log.e(TAG, "🚨 System low memory - pipeline emergency response")
            scope.launch {
                // Emergency response - could pause pipeline if critical
                Log.w(TAG, "Low memory: Pipeline monitoring resource usage")
                memoryManager.logMemoryStatusImmediate("Pipeline emergency check")
            }
        }
    }


    /**
     * Handle transcription result from AudioProcessor with immediate streaming (desktop approach)
     */
    private fun handleTranscriptionResult(result: TranscriptionResult) {
        val filtered = result.text.trim()

        if (filtered.isNotEmpty()) {
            // Update performance metrics
            transcriptionCount++
            totalProcessingTime += result.processingTimeMs
            totalAudioMs += result.audioDurationMs

            // Real-time factor: proc time / audio duration. < 1.0 keeps up with speech.
            // Warn when a segment can't keep up, which is how degradation shows on
            // long recordings.
            if (result.audioDurationMs > 0) {
                val rtf = result.processingTimeMs.toFloat() / result.audioDurationMs
                val cumulativeRtf = if (totalAudioMs > 0) totalProcessingTime.toFloat() / totalAudioMs else 0f
                Log.i(
                    TAG,
                    "RTF chunk #$transcriptionCount: seg=%.3f cumulative=%.3f (proc=%dms audio=%dms, %s)".format(
                        rtf, cumulativeRtf, result.processingTimeMs, result.audioDurationMs,
                        transcriptionEngine.getModelInfo().name
                    )
                )
                if (rtf > 1.0f) {
                    Log.w(TAG, "RTF > 1.0 on chunk #$transcriptionCount (${"%.2f".format(rtf)}): transcription slower than realtime")
                }
            }

            // Memory monitoring for high-frequency operations
            memoryManager.logMemoryStatus("Transcription result #$transcriptionCount")

            // Use desktop approach: immediate text appending with overlap detection
            accumulatedText = textProcessor.appendText(accumulatedText, filtered)

            // PERFORMANCE: Reduced logging frequency for streaming
            if (transcriptionCount % 5 == 0) {
                Log.i(TAG, "Streaming chunk #$transcriptionCount: ${accumulatedText.length} chars (${result.processingTimeMs}ms)")
            }

            // Notify result callback on main thread with immediate update
            scope.launch(Dispatchers.Main) {
                val streamingResult = result.copy(text = accumulatedText)
                onResult?.invoke(streamingResult)
                onTranscriptionUpdate?.invoke(accumulatedText)
            }

            // Memory check after text accumulation
            if (memoryManager.isMemoryWarning() && transcriptionCount % 5 == 0) {
                Log.w(TAG, "Memory warning after ${transcriptionCount} transcriptions - avg ${totalProcessingTime/transcriptionCount}ms")
            }
        }
    }

    /**
     * Start listening and transcribing with comprehensive memory monitoring
     */
    suspend fun startListening() {
        if (isRunning.getAndSet(true)) {
            Log.w(TAG, "Pipeline already running")
            return
        }

        memoryManager.logMemoryStatusImmediate("Before pipeline start")

        // Reset performance metrics
        transcriptionCount = 0
        totalProcessingTime = 0L
        totalAudioMs = 0L

        // Memory check before starting resource-intensive operations
        if (memoryManager.isMemoryCritical()) {
            Log.w(TAG, "Critical memory before starting pipeline - requesting cleanup")
            memoryManager.requestGarbageCollection("Pre-pipeline start")
            kotlinx.coroutines.delay(200)
        }

        // Start recording
        if (!audioRecorder.start()) {
            val error = IllegalStateException("Failed to start audio recording")
            Log.e(TAG, "Failed to start recording", error)
            memoryManager.logMemoryStatusImmediate("After recording start FAILED")
            isRunning.set(false)
            scope.launch(Dispatchers.Main) {
                onError?.invoke(error)
            }
            return
        }

        memoryManager.logMemoryStatus("After audio recorder start")

        accumulatedText = ""

        val streamingEngine = transcriptionEngine as? StreamingTranscriptionEngine
        if (streamingEngine != null) {
            // Streaming engine (Moonshine): the engine owns VAD/segmentation, so
            // feed raw mic audio straight through and commit lines as they finalize.
            // AudioProcessor's Whisper-shaped 30s window + overlap is bypassed.
            Log.i(TAG, "Using streaming engine path (${streamingEngine.engineId})")
            streamingEngine.startStream { lineText ->
                onStreamingLineCompleted(lineText)
            }

            job = scope.launch {
                try {
                    feedAudioToStreamingEngine(streamingEngine)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    Log.d(TAG, "Pipeline job cancelled (normal shutdown)")
                } catch (e: Exception) {
                    Log.e(TAG, "Pipeline error", e)
                    memoryManager.logMemoryStatusImmediate("Pipeline error occurred")
                    stopListening()
                }
            }

            memoryManager.logMemoryStatusImmediate("Pipeline fully started (streaming)")
            Log.i(TAG, "Pipeline started with streaming engine and memory monitoring")
            return
        }

        // Batch engine (Whisper): AudioProcessor owns VAD, buffering and windowing.
        if (!audioProcessor.start()) {
            audioRecorder.stop()
            val error = IllegalStateException("Failed to start audio processor")
            Log.e(TAG, "Failed to start audio processor", error)
            memoryManager.logMemoryStatusImmediate("After processor start FAILED")
            isRunning.set(false)
            scope.launch(Dispatchers.Main) {
                onError?.invoke(error)
            }
            return
        }

        memoryManager.logMemoryStatus("After audio processor start")

        // Start feeding audio from recorder to processor
        job = scope.launch {
            try {
                feedAudioToProcessor()
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Expected during shutdown - not an error
                Log.d(TAG, "Pipeline job cancelled (normal shutdown)")
            } catch (e: Exception) {
                Log.e(TAG, "Pipeline error", e)
                memoryManager.logMemoryStatusImmediate("Pipeline error occurred")
                stopListening()
            }
        }

        memoryManager.logMemoryStatusImmediate("Pipeline fully started")
        Log.i(TAG, "Pipeline started with VAD and memory monitoring")
    }

    /**
     * Stop listening and transcribing with memory cleanup
     * @return Final processed text
     */
    suspend fun stopListening(): String {
        if (!isRunning.getAndSet(false)) {
            return getFinalText()
        }

        memoryManager.logMemoryStatusImmediate("Before pipeline stop")

        job?.cancelAndJoin()

        val streamingEngine = transcriptionEngine as? StreamingTranscriptionEngine
        if (streamingEngine != null) {
            // Flush remaining speech; final LineCompleted events update accumulatedText.
            streamingEngine.stopStream()
        } else {
            // Stop AudioProcessor (which will process any remaining buffered audio)
            audioProcessor.stop()
            memoryManager.logMemoryStatus("After audio processor stop")
        }

        // Stop recording
        audioRecorder.stop()
        memoryManager.logMemoryStatus("After audio recorder stop")

        // Text is already accumulated, no additional processing needed
        val finalText = getFinalText()

        // Performance summary
        val avgProcessingTime = if (transcriptionCount > 0) totalProcessingTime / transcriptionCount else 0L
        val cumulativeRtf = if (totalAudioMs > 0) totalProcessingTime.toFloat() / totalAudioMs else 0f
        Log.i(
            TAG,
            "🏁 Pipeline stopped. Performance: $transcriptionCount transcriptions, avg ${avgProcessingTime}ms, " +
                "audio=${totalAudioMs}ms proc=${totalProcessingTime}ms RTF=%.3f (%s)".format(
                    cumulativeRtf, transcriptionEngine.getModelInfo().name
                )
        )
        Log.i(TAG, "📝 Final text (${finalText.length} chars): '$finalText'")

        // Cleanup and memory optimization after stop
        memoryManager.requestGarbageCollection("Pipeline stop cleanup")
        memoryManager.logMemoryStatusImmediate("After pipeline stop cleanup")

        return finalText
    }

    /**
     * Feed audio stream from recorder to processor (replaces processAudioStream)
     */
    private suspend fun feedAudioToProcessor() {
        audioRecorder.audioStream()
            .buffer(capacity = 5) // Reduced buffer for lower latency
            .collect { audioChunk ->
                try {
                    onAudioChunk?.invoke(audioChunk)
                    // Feed audio chunk to processor (which handles VAD and transcription)
                    audioProcessor.addAudio(audioChunk)
                } catch (e: Exception) {
                    Log.e(TAG, "Error feeding audio to processor", e)
                }
            }
    }

    /**
     * Feed raw microphone audio directly to a streaming engine. The engine owns
     * VAD and segmentation; committed lines arrive via the startStream callback.
     */
    private suspend fun feedAudioToStreamingEngine(engine: StreamingTranscriptionEngine) {
        audioRecorder.audioStream()
            .buffer(capacity = 5)
            .collect { audioChunk ->
                try {
                    onAudioChunk?.invoke(audioChunk)
                    engine.feedAudio(audioChunk)
                } catch (e: Exception) {
                    Log.e(TAG, "Error feeding audio to streaming engine", e)
                }
            }
    }

    /**
     * Handle a finalized line from a streaming engine: append it and push the
     * updated transcript to listeners. Text lands per completed line (phrase /
     * sentence), not word-by-word.
     */
    private fun onStreamingLineCompleted(lineText: String) {
        val filtered = textProcessor.filterHallucinations(lineText.trim())
        if (filtered.isEmpty()) return

        transcriptionCount++
        accumulatedText = textProcessor.appendText(accumulatedText, filtered)
        Log.i(TAG, "Streaming line #$transcriptionCount committed (${accumulatedText.length} chars total)")

        scope.launch(Dispatchers.Main) {
            onTranscriptionUpdate?.invoke(accumulatedText)
        }
    }

    /**
     * Feed file audio through the pipeline for real-time transcription
     * This allows the pipeline to process pre-recorded audio files with the same
     * VAD and streaming capabilities as live microphone input
     * 
     * @param audioData Raw audio data from file
     * @param chunkSizeBytes Size of chunks to feed (default: 1024 to match microphone)
     * @param delayMs Delay between chunks to simulate real-time (default: 100ms)
     */
    suspend fun feedFileAudio(
        audioData: ByteArray,
        chunkSizeBytes: Int = 8000, // 0.25 seconds at 16kHz (more reasonable for mobile)
        delayMs: Long = 0L // PERFORMANCE: No delay - process as fast as possible
    ) {
        if (isRunning.getAndSet(true)) {
            Log.w(TAG, "Pipeline already running - cannot feed file audio")
            return
        }

        Log.i(TAG, "🎬 Starting file audio streaming: ${audioData.size} bytes in ${chunkSizeBytes}-byte chunks")

        // Reset state for file processing
        accumulatedText = ""
        transcriptionCount = 0
        totalProcessingTime = 0L
        totalAudioMs = 0L

        // Start AudioProcessor (but not AudioRecorder)
        if (!audioProcessor.start()) {
            Log.e(TAG, "Failed to start audio processor for file input")
            isRunning.set(false)
            return
        }

        memoryManager.logMemoryStatus("After audio processor start for file input")

        try {
            // Split audio data into chunks
            val chunks = audioData.toList().chunked(chunkSizeBytes)
            Log.i(TAG, "📤 Feeding ${chunks.size} audio chunks through pipeline (${chunkSizeBytes}-byte chunks)...")

            // Feed chunks through the pipeline at maximum speed
            for ((index, chunk) in chunks.withIndex()) {
                val chunkBytes = chunk.toByteArray()

                // PERFORMANCE: Only delay if specified (0 = no delay for max speed)
                if (delayMs > 0) {
                    delay(delayMs)
                }

                // Feed chunk directly to AudioProcessor (same as microphone input)
                audioProcessor.addAudio(chunkBytes)

                // PERFORMANCE: Reduced logging frequency
                if (index % 25 == 0) {
                    Log.d(TAG, "Fed chunk ${index + 1}/${chunks.size}")
                }
            }

            Log.i(TAG, "Finished feeding ${chunks.size} audio chunks through pipeline")
            
            // Wait a bit for final processing
            delay(1000)
            
        } catch (e: Exception) {
            Log.e(TAG, "Error during file audio processing", e)
        } finally {
            // Stop AudioProcessor
            audioProcessor.stop()
            isRunning.set(false)

            Log.i(TAG, "🏁 File audio streaming completed. Final text (${accumulatedText.length} chars): '$accumulatedText'")
            memoryManager.logMemoryStatus("After file audio processing complete")
        }
    }

    /**
     * Clear accumulated text
     */
    fun clearText() {
        accumulatedText = ""
    }

    /**
     * Get current accumulated text
     */
    fun getText(): String = accumulatedText

    /**
     * Get fully processed final text
     */
    fun getFinalText(): String = textProcessor.processFinal(accumulatedText)

    /**
     * Set callback for transcription updates
     */
    fun setTranscriptionUpdateCallback(callback: (String) -> Unit) {
        onTranscriptionUpdate = callback
    }

    /**
     * Update smart formatting at runtime
     */
    fun setSmartFormattingEnabled(enabled: Boolean) {
        textProcessor.setSmartFormattingEnabled(enabled)
    }

    /**
     * Update pipeline settings
     */
    fun updateSettings(newConfig: AppConfig) {
        audioProcessor.updateSettings(newConfig)
        Log.d(TAG, "Pipeline settings updated")
    }

    /**
     * Get comprehensive pipeline status including memory and performance metrics
     */
    fun getStatus(): PipelineStatus {
        val memoryStatus = memoryManager.getMemoryStatus()
        val avgProcessingTime = if (transcriptionCount > 0) totalProcessingTime / transcriptionCount else 0L

        val modelInfo = transcriptionEngine.getModelInfo()

        return PipelineStatus(
            isRunning = isRunning.get(),
            isRecording = audioRecorder.isCurrentlyRecording(),
            accumulatedTextLength = accumulatedText.length,
            modelInfo = modelInfo,
            isProcessorRunning = audioProcessor.isRunning(),
            transcriptionCount = transcriptionCount,
            averageProcessingTimeMs = avgProcessingTime,
            memoryStatus = memoryStatus
        )
    }

    /**
     * Test VAD with synthetic audio (for testing purposes)
     */
    suspend fun testVAD(audioData: ByteArray): Boolean {
        return audioProcessor.isSilent(audioData)
    }

    /**
     * Get AudioProcessor for testing purposes
     */
    fun getAudioProcessor(): AudioProcessor {
        return audioProcessor
    }

    /**
     * Release all resources with comprehensive cleanup
     */
    suspend fun release() {
        memoryManager.logMemoryStatusImmediate("Before pipeline release")

        stopListening() // Ensure everything is stopped
        audioProcessor.close() // Clean up VAD resources
        scope.cancel()
        audioRecorder.release()
        transcriptionEngine.release()

        // Final cleanup and memory management
        memoryManager.release()
        memoryManager.requestGarbageCollection("Final pipeline cleanup")

        memoryManager.logMemoryStatusImmediate("After pipeline release")
        Log.i(TAG, "Pipeline resources released with full cleanup")
    }
}

/**
 * Comprehensive pipeline status with memory and performance metrics
 */
data class PipelineStatus(
    val isRunning: Boolean,
    val isRecording: Boolean,
    val accumulatedTextLength: Int,
    val modelInfo: ModelInfo,
    val isProcessorRunning: Boolean = false,
    val transcriptionCount: Int = 0,
    val averageProcessingTimeMs: Long = 0L,
    val memoryStatus: MemoryStatus? = null
)
