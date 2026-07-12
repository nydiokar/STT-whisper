package com.voiceinput.core

import android.content.Context
import android.util.Log
import com.voiceinput.config.ConfigRepository
import com.voiceinput.config.TranscriptionEngineType
import java.io.File

/**
 * Builds and initializes the transcription engine selected by the user.
 *
 * Centralizes the Moonshine-with-Whisper-fallback logic so the IME, the voice
 * service and RecorderActivity all resolve the engine the same way instead of
 * each hardcoding WhisperEngine.
 */
object TranscriptionEngineFactory {

    private const val TAG = "EngineFactory"

    /** On-disk model dir name for the active Moonshine build (single source of truth). */
    const val MOONSHINE_MODEL_DIR = "moonshine-medium-streaming"

    data class Result(
        val engine: TranscriptionEngine,
        val requested: TranscriptionEngineType,
        val active: TranscriptionEngineType
    )

    /**
     * Create and initialize the engine for [requested].
     *
     * Moonshine requires its model files in internal storage; when they are
     * missing or fail to load, this falls back to Whisper so the IME/service
     * still works. [active] reflects what actually loaded.
     *
     * @param whisperAssetPath asset prefix for Whisper models. The IME uses
     *   "models/"; [WhisperEngine.initialize] (asset prefix "") is used when null.
     * @return the initialized engine, or null if even the fallback failed.
     */
    suspend fun create(
        context: Context,
        requested: TranscriptionEngineType,
        language: String,
        whisperAssetPath: String? = null
    ): Result? {
        if (requested == TranscriptionEngineType.MOONSHINE) {
            val modelDir = File(ConfigRepository(context).getModelsDir(), MOONSHINE_MODEL_DIR)
            if (modelDir.isDirectory) {
                val moonshine = MoonshineTranscriptionEngine(modelDir = modelDir, language = language)
                if (moonshine.initialize()) {
                    Log.i(TAG, "Using Moonshine engine from ${modelDir.absolutePath}")
                    return Result(moonshine, requested, TranscriptionEngineType.MOONSHINE)
                }
                moonshine.release()
                Log.w(TAG, "Moonshine requested but failed to initialize; falling back to Whisper")
            } else {
                Log.w(TAG, "Moonshine requested but model dir missing at ${modelDir.absolutePath}; falling back to Whisper")
            }
        }

        val whisper = WhisperEngine(context = context, language = language)
        val initialized = if (whisperAssetPath != null) {
            whisper.initializeFromAssets(whisperAssetPath)
        } else {
            whisper.initialize()
        }
        return if (initialized) {
            Result(whisper, requested, TranscriptionEngineType.WHISPER)
        } else {
            whisper.release()
            null
        }
    }
}
