package com.voiceinput.core

/**
 * Minimal batch-compatible transcription engine boundary.
 *
 * AudioProcessor still owns VAD and buffering; engines only handle initialized
 * model inference for a complete PCM segment.
 */
interface TranscriptionEngine {
    val engineId: String

    suspend fun initialize(): Boolean

    suspend fun transcribe(audioData: ByteArray): TranscriptionResult

    fun getModelInfo(): ModelInfo

    fun release()
}