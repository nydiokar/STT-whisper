package com.voiceinput.core

/**
 * Minimal batch-compatible transcription engine boundary.
 *
 * AudioProcessor still owns VAD and buffering; engines only handle initialized
 * model inference for a complete PCM segment.
 */
interface TranscriptionEngine {
    val engineId: String

    /**
     * Whether this model writes stock phrases ("Thanks for watching") on silence, as Whisper does. Its text then
     * goes through [TextProcessor.filterHallucinations] and single words are treated as noise. An engine without
     * that failure must say false: the filter also deletes the same words when they were really spoken.
     */
    val needsHallucinationFilter: Boolean get() = true

    suspend fun initialize(): Boolean

    suspend fun transcribe(audioData: ByteArray): TranscriptionResult

    fun getModelInfo(): ModelInfo

    fun release()
}

/**
 * Optional capability for engines that own their own VAD, segmentation and
 * streaming state (e.g. Moonshine). When an engine implements this, the pipeline
 * feeds raw microphone audio straight through and lets the engine decide segment
 * boundaries, instead of pre-chunking with AudioProcessor's Whisper-shaped 30s
 * window + overlap. Committed lines are delivered as the engine finalizes them.
 *
 * Engines that do not implement this stay on the batch [TranscriptionEngine.transcribe]
 * path unchanged.
 */
interface StreamingTranscriptionEngine : TranscriptionEngine {

    /**
     * Begin a fresh streaming session. [onLineCompleted] is invoked (on an
     * engine-internal thread) once per finalized transcript line, in order. The
     * caller is responsible for marshalling to the UI thread.
     */
    suspend fun startStream(onLineCompleted: (String) -> Unit)

    /**
     * Feed a chunk of 16 kHz mono PCM16 audio. Safe to call with arbitrary chunk
     * sizes; ~100 ms chunks match the model's expected cadence.
     */
    suspend fun feedAudio(audioData: ByteArray)

    /**
     * Finalize the active session, flushing any remaining speech. Returns the
     * full committed transcript for this session.
     */
    suspend fun stopStream(): String
}