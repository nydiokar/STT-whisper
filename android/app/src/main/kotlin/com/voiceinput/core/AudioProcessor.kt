package com.voiceinput.core

import android.content.Context
import android.util.Log
import com.voiceinput.config.AppConfig
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlin.math.max
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Audio processing component that manages VAD-based audio buffering and transcription.
 * Port of desktop/voice_input_service/core/processing.py TranscriptionWorker
 *
 * This component is responsible for:
 * 1. Voice activity detection using Silero VAD
 * 2. Audio buffering based on speech detection
 * 3. Asynchronous processing of detected speech segments
 * 4. Delivery of transcription results via callbacks
 *
 * Now using ONNX Runtime for 45x faster transcription via APU!
 */
class AudioProcessor(
    private val context: Context,
    private val transcriptionEngine: TranscriptionEngine,
    private val textProcessor: TextProcessor,
    private var config: AppConfig,
    private val onRawText: (String) -> Unit = {},
    private val onResult: (TranscriptionResult) -> Unit
) {

    companion object {
        private const val TAG = "AudioProcessor"
        private const val QUEUE_TIMEOUT_MS = 50L // Reduced timeout for more responsive processing
    }

    // VAD component (matching desktop initialization)
    private var sileroVAD: SileroVAD? = null

    // VAD frame buffer for handling incomplete frames (FIXED: frame alignment issue)
    // Stores leftover bytes between isSilent() calls to ensure proper 960-byte frame processing
    private var vadFrameBuffer = ByteArray(0)

    // Configuration values cached for performance - optimized for streaming
    private var minAudioLengthBytes: Int = 0
    private var sampleRate: Int = config.audio.sampleRate
    private var silenceDurationSec: Float = config.audio.silenceDurationSec
    private var enableVAD: Boolean = config.audio.enableVAD

    // Removed streaming chunk logic - now matches desktop behavior exactly
    private var maxChunkDurationSec: Float = config.audio.maxChunkDurationSec
    private var overlapDurationSec: Float = config.audio.overlapDurationSec
    private var maxChunkBytes: Int = 0
    private var overlapBytes: Int = 0
    private var minChunkSizeBytes: Int = config.transcription.minChunkSizeBytes

    // Processing state
    private val isRunning = AtomicBoolean(false)
    private val lastAudioTime = AtomicLong(System.currentTimeMillis())
    private var processingJob: Job? = null
    private var processingScope: CoroutineScope? = null

    // Audio data channel (replaces Python queue.Queue)
    private var audioChannel: Channel<AudioChunk>? = null

    // Buffer state for the processing loop
    private data class BufferState(
        val activeSpeechBuffer: ByteArray = ByteArray(0),
        val lastSpeechTime: Long = System.currentTimeMillis(),
        val totalProcessedBytes: Int = 0
    ) {
        fun withSpeechAdded(chunk: ByteArray): BufferState = copy(
            activeSpeechBuffer = activeSpeechBuffer + chunk,
            lastSpeechTime = System.currentTimeMillis(),
            totalProcessedBytes = totalProcessedBytes + chunk.size
        )

        fun withSilenceAdded(chunk: ByteArray): BufferState = copy(
            activeSpeechBuffer = activeSpeechBuffer + chunk,
            totalProcessedBytes = totalProcessedBytes + chunk.size
        )

        fun cleared(): BufferState = copy(
            activeSpeechBuffer = ByteArray(0),
            totalProcessedBytes = 0
        )
    }

    // Audio chunk wrapper for channel communication
    private sealed class AudioChunk {
        data class Data(val bytes: ByteArray) : AudioChunk()
        object Stop : AudioChunk() // Sentinel object (replaces Python STOP_SIGNAL)
    }

    init {
        updateConfigurationValues()
        // VAD initialization will happen in start() method to ensure proper timing
    }

    /**
     * Initialize Silero VAD (matching desktop silence detector initialization)
     * FIXED: Now waits for VAD to be fully initialized to prevent first word loss
     */
    private suspend fun initializeVAD() {
        try {
            Log.i(TAG, "Initializing VAD...")
            sileroVAD = SileroVAD(context, config)
            
            // Wait for VAD to be fully initialized (with timeout)
            var attempts = 0
            val maxAttempts = 50 // 5 seconds max wait
            while (sileroVAD?.isInitialized() != true && attempts < maxAttempts) {
                kotlinx.coroutines.delay(100) // Wait 100ms
                attempts++
            }
            
            if (sileroVAD?.isInitialized() == true) {
                Log.i(TAG, "✅ VAD fully initialized and ready")
            } else {
                Log.e(TAG, "❌ VAD initialization timeout - VAD will not function properly")
                // Allow graceful degradation (matching desktop behavior)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error initializing VAD: ${e.message}", e)
            sileroVAD = null
        }
    }

    /**
     * Update configuration values from config (optimized for streaming)
     */
    private fun updateConfigurationValues() {
        minAudioLengthBytes = (config.audio.minAudioLengthSec * sampleRate * 2).toInt() // Convert seconds to bytes
        silenceDurationSec = config.audio.silenceDurationSec
        enableVAD = config.audio.enableVAD
        maxChunkDurationSec = config.audio.maxChunkDurationSec
        overlapDurationSec = config.audio.overlapDurationSec
        maxChunkBytes = (maxChunkDurationSec * sampleRate * 2).toInt()
        overlapBytes = (overlapDurationSec * sampleRate * 2).toInt().coerceAtMost(maxChunkBytes / 2)
        minChunkSizeBytes = config.transcription.minChunkSizeBytes

        Log.i(TAG, "Config updated: VAD=${if (enableVAD) "on" else "off"}, SilenceDur=${silenceDurationSec}s, MaxChunk=${maxChunkDurationSec}s (${maxChunkBytes} bytes), Overlap=${overlapDurationSec}s (${overlapBytes} bytes)")
    }

    /**
     * Check if we've received audio data recently (matching desktop has_recent_audio)
     */
    private fun hasRecentAudio(): Boolean {
        val currentTime = System.currentTimeMillis()
        val timeSinceLastAudio = (currentTime - lastAudioTime.get()) / 1000.0
        return timeSinceLastAudio < silenceDurationSec
    }

    /**
     * Start the audio processing pipeline (matching desktop start method)
     * FIXED: Now ensures VAD is fully initialized before starting
     */
    suspend fun start(): Boolean {
        if (isRunning.getAndSet(true)) {
            Log.w(TAG, "AudioProcessor already running")
            return false
        }

        // Initialize VAD first (if not already done)
        if (enableVAD && sileroVAD?.isInitialized() != true) {
            Log.i(TAG, "VAD not ready, initializing now...")
            initializeVAD()
        }

        // Reset timing and VAD buffer
        lastAudioTime.set(System.currentTimeMillis())
        vadFrameBuffer = ByteArray(0) // Clear any leftover frames from previous session

        // Create processing scope and channel
        processingScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        audioChannel = Channel(capacity = Channel.UNLIMITED)

        // Start the worker coroutine (replaces Python worker thread)
        processingJob = processingScope!!.launch {
            workerLoop()
        }

        Log.i(TAG, "AudioProcessor started (Continuous Mode)")
        return true
    }

    /**
     * Stop the audio processing pipeline (matching desktop stop method)
     */
    suspend fun stop() {
        if (!isRunning.get()) {
            return
        }

        Log.d(TAG, "Stopping AudioProcessor...")

        // Send stop signal to worker loop
        audioChannel?.send(AudioChunk.Stop)

        // Wait for processing to finish
        processingJob?.join()

        // Clean up
        audioChannel?.close()
        processingScope?.cancel()
        isRunning.set(false)

        Log.i(TAG, "AudioProcessor stopped")
    }

    /**
     * Add audio data to the processing pipeline (matching desktop add_audio method)
     */
    suspend fun addAudio(data: ByteArray) {
        if (isRunning.get() && data.isNotEmpty()) {
            audioChannel?.send(AudioChunk.Data(data))
            lastAudioTime.set(System.currentTimeMillis())
        }
    }

    /**
     * Determine if audio chunk is silent using VAD (matching desktop _is_silent method)
     * FIXED: Now buffers incomplete frames instead of discarding them
     *
     * This ensures:
     * - Zero data loss at chunk boundaries
     * - Proper VAD frame alignment (960 bytes)
     * - Accurate speech detection across arbitrary chunk sizes
     */
    suspend fun isSilent(audioData: ByteArray): Boolean {
        if (!enableVAD) {
            return false
        }

        val vad = sileroVAD
        if (vad?.isInitialized() != true) {
            Log.w(TAG, "VAD not initialized, assuming speech")
            return false
        }

        // VAD expects ~30ms frames (480 samples at 16kHz = 960 bytes)
        val vadFrameSize = vad.getFrameSizeBytes()

        // Combine buffered leftover bytes with new audio data
        val combined = vadFrameBuffer + audioData

        // If combined data is still too small for one frame, buffer it and assume speech
        // This prevents losing the first word when audio chunks are smaller than VAD frame size
        if (combined.size < vadFrameSize) {
            vadFrameBuffer = combined
            return false // Assume speech until we have enough data to make a proper decision
        }

        // Process all complete VAD frames
        var hasSpeech = false
        var offset = 0

        while (offset + vadFrameSize <= combined.size) {
            val frameBytes = combined.sliceArray(offset until offset + vadFrameSize)
            val isFrameSilent = vad.isSilent(frameBytes)
            if (!isFrameSilent) {
                hasSpeech = true
                break // Early exit on first speech detection
            }
            offset += vadFrameSize
        }

        // ✅ FIXED: Buffer remaining incomplete frame bytes for next call
        vadFrameBuffer = if (offset < combined.size) {
            combined.sliceArray(offset until combined.size)
        } else {
            ByteArray(0) // All frames processed cleanly
        }

        return !hasSpeech // Return true if silent (i.e., not speech)
    }

    /**
     * Main worker loop that processes audio chunks (port of desktop _worker_loop method)
     */
    private suspend fun workerLoop() {
        Log.i(TAG, "AudioProcessor worker loop started")

        var bufferState = BufferState()

        try {
            while (isRunning.get()) {
                // Use select with timeout to allow periodic checks (matching desktop timeout behavior)
                val chunk = withTimeoutOrNull(QUEUE_TIMEOUT_MS) {
                    audioChannel?.receive()
                }

                when (chunk) {
                    is AudioChunk.Stop -> {
                        Log.d(TAG, "Stop signal received in worker loop")
                        // Process any remaining data before stopping (matching desktop behavior)
                        if (bufferState.activeSpeechBuffer.size >= minChunkSizeBytes) {
                            Log.i(TAG, "Processing final remaining buffer chunk (${bufferState.activeSpeechBuffer.size} bytes) before stopping")
                            processAudioBuffer(bufferState.activeSpeechBuffer)
                        }
                        break
                    }

                    is AudioChunk.Data -> {
                        bufferState = processAudioChunk(bufferState, chunk.bytes)
                    }

                    null -> {
                        // Timeout occurred - check for inactivity processing (matching desktop timeout logic)
                        if (bufferState.activeSpeechBuffer.size >= minAudioLengthBytes && !hasRecentAudio()) {
                            Log.i(TAG, "Processing chunk: ${bufferState.activeSpeechBuffer.size} bytes (timeout)")
                            processAudioBuffer(bufferState.activeSpeechBuffer)
                            bufferState = bufferState.cleared()
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error in worker loop: ${e.message}", e)
        }

        Log.i(TAG, "AudioProcessor worker loop finished")
    }

    /**
     * Process a single audio chunk with VAD and buffering logic (extracted from desktop _worker_loop)
     */
    private suspend fun processAudioChunk(currentState: BufferState, audioChunk: ByteArray): BufferState {
        if (audioChunk.isEmpty()) return currentState

        try {
            // Check VAD on the incoming chunk (matching desktop logic)
            val isChunkSilent = isSilent(audioChunk)
            val currentTime = System.currentTimeMillis()
            val timeSinceLastSpeech = (currentTime - currentState.lastSpeechTime) / 1000.0

            // PERFORMANCE: Minimal logging in hot path - only log major events

            return if (!isChunkSilent) {
                // Speech detected - use streaming optimization
                val newState = currentState.withSpeechAdded(audioChunk)

                // Process if buffer exceeds max duration/size (matching desktop logic)
                if (newState.activeSpeechBuffer.size >= maxChunkBytes) {
                    // PERFORMANCE: Reduced logging - only log when processing
                    Log.i(TAG, "Processing chunk: ${newState.activeSpeechBuffer.size} bytes (max size)")
                    processAudioBuffer(newState.activeSpeechBuffer.copyOfRange(0, maxChunkBytes))
                    retainOverlapWindow(newState, maxChunkBytes)
                } else {
                    newState
                }
            } else {
                // Silence detected - still process accumulated speech if significant
                if (currentState.activeSpeechBuffer.size >= minAudioLengthBytes &&
                    timeSinceLastSpeech >= silenceDurationSec) {
                    // Process buffer due to silence after speech
                    Log.i(TAG, "Processing chunk: ${currentState.activeSpeechBuffer.size} bytes (silence)")
                    processAudioBuffer(currentState.activeSpeechBuffer)
                    currentState.cleared()
                } else if (currentState.activeSpeechBuffer.isNotEmpty()) {
                    // Buffer some silence if speech just ended (helps context)
                    val newState = currentState.withSilenceAdded(audioChunk)

                    // Process if silence makes buffer exceed max size (matching desktop logic)
                    if (newState.activeSpeechBuffer.size >= maxChunkBytes) {
                        Log.i(TAG, "Processing chunk: ${newState.activeSpeechBuffer.size} bytes (max size silence)")
                        processAudioBuffer(newState.activeSpeechBuffer.copyOfRange(0, maxChunkBytes))
                        retainOverlapWindow(newState, maxChunkBytes)
                    } else {
                        newState
                    }
                } else {
                    currentState // No buffered speech, ignore silence
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error processing audio chunk: ${e.message}", e)
            return currentState.cleared() // Clear buffer on error to prevent reprocessing bad data
        }
    }

    private fun retainOverlapWindow(state: BufferState, processedBytes: Int): BufferState {
        val buffer = state.activeSpeechBuffer
        if (buffer.isEmpty()) {
            return state.cleared()
        }

        val overlapStart = if (overlapBytes > 0) {
            max(0, processedBytes - overlapBytes)
        } else {
            processedBytes
        }
        val retained = if (overlapStart < buffer.size) {
            buffer.copyOfRange(overlapStart, buffer.size)
        } else {
            ByteArray(0)
        }

        return state.copy(
            activeSpeechBuffer = retained,
            totalProcessedBytes = retained.size
        )
    }

    /**
     * Process a complete buffer of audio data (port of desktop _process_audio_buffer method)
     */
    private suspend fun processAudioBuffer(audioData: ByteArray) {
        val bufferLen = audioData.size
        if (bufferLen < minChunkSizeBytes) {
            Log.d(TAG, "Skipping transcription for small buffer chunk ($bufferLen bytes < $minChunkSizeBytes min bytes)")
            return
        }

        Log.i(TAG, "Sending buffer chunk (${"%.1f".format(bufferLen / 1024.0)} KB) to transcription engine")

        try {
            // Transcribe the audio (matching desktop transcription call)
            val result = transcriptionEngine.transcribe(audioData)

            // Check if the result contains meaningful text
            val text = result.text.trim()

            if (text.isNotEmpty()) {
                Log.d(TAG, "AudioProcessor received transcription result: '${text.take(50)}...'")

                onRawText(text)
                val filteredText = if (transcriptionEngine.needsHallucinationFilter) {
                    textProcessor.filterHallucinations(text)
                } else {
                    text
                }

                if (filteredText.isNotEmpty()) {
                    // Create final result with filtered text
                    val finalResult = result.copy(text = filteredText)

                    // Send the processed result via callback
                    try {
                        onResult(finalResult)
                    } catch (e: Exception) {
                        Log.e(TAG, "Error in onResult callback: ${e.message}", e)
                    }
                } else {
                    Log.d(TAG, "Text was filtered out as hallucination")
                }
            } else {
                Log.d(TAG, "AudioProcessor received empty transcription result")
            }

        } catch (e: Exception) {
            Log.e(TAG, "Error during transcription call: ${e.message}", e)
        }
    }

    /**
     * Update settings from new configuration (matching desktop update_settings method)
     */
    fun updateSettings(newConfig: AppConfig) {
        Log.d(TAG, "Updating AudioProcessor settings from config")

        // Update VAD settings
        sileroVAD?.updateSettings(newConfig)

        // Update configuration values
        config = newConfig
        updateConfigurationValues()
    }

    /**
     * Get current processing status
     */
    fun isRunning(): Boolean = isRunning.get()
    suspend fun close() {
        stop() // Signal the processor to stop
        sileroVAD?.close() // Clean up VAD resources
        Log.d(TAG, "AudioProcessor closed")
    }
}
