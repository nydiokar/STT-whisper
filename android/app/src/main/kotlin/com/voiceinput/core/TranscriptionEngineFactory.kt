package com.voiceinput.core

import android.content.Context
import android.util.Log
import com.voiceinput.config.ConfigRepository
import com.voiceinput.config.PreferencesManager
import com.voiceinput.config.TranscriptionEngineType

/** What the user chose. Compare two of them to know whether a loaded engine is still the right one. */
data class EngineSelection(
    val type: TranscriptionEngineType,
    val modelId: String?,
    val language: String
)

/**
 * Resolves the user's selection to an initialized engine, the same way for the IME, the voice service
 * and RecorderActivity.
 */
object TranscriptionEngineFactory {

    private const val TAG = "EngineFactory"

    /** On-disk model dir name for the active Moonshine build (single source of truth). */
    const val MOONSHINE_MODEL_DIR = "moonshine-medium-streaming"

    val providers: List<EngineProvider> = listOf(WhisperProvider, MoonshineProvider, TinyAsrProvider)

    data class Result(
        val engine: TranscriptionEngine,
        val requested: TranscriptionEngineType,
        val active: TranscriptionEngineType
    )

    fun provider(type: TranscriptionEngineType): EngineProvider = providers.first { it.type == type }

    fun currentSelection(context: Context): EngineSelection {
        val prefs = PreferencesManager(context)
        val type = prefs.transcriptionEngine
        val language = ConfigRepository(context).load().transcription.language
        return EngineSelection(type, provider(type).modelFor(language, prefs.engineModel(type))?.id, language)
    }

    /**
     * Create and initialize the selected engine. When it cannot run (model files missing or damaged, or no
     * model for the language), Whisper takes over so dictation still works; [Result.active] says what loaded.
     *
     * @return the initialized engine, or null if Whisper failed too.
     */
    suspend fun create(context: Context, selection: EngineSelection = currentSelection(context)): Result? {
        val chosen = provider(selection.type)
        for (provider in listOf(chosen, WhisperProvider).distinct()) {
            // Whisper as the last resort runs whatever the language setting says.
            val model = provider.modelFor(selection.language, selection.modelId)
                ?: provider.models.first().takeIf { provider === WhisperProvider }
            if (model == null || !provider.isInstalled(context, model)) {
                Log.w(TAG, "${provider.displayName}: no installed model for '${selection.language}'")
                continue
            }
            val engine = provider.create(context, model, selection.language)
            if (engine.initialize()) {
                Log.i(TAG, "Using ${engine.engineId} (requested ${selection.type}, language ${selection.language})")
                return Result(engine, selection.type, provider.type)
            }
            engine.release()
            Log.w(TAG, "${provider.displayName} failed to initialize")
        }
        return null
    }
}
