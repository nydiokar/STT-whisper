package com.voiceinput.core

import android.content.Context
import com.voiceinput.config.ConfigRepository
import com.voiceinput.config.PreferencesManager
import com.voiceinput.config.TranscriptionEngineType
import java.io.File

/** One set of weights an engine can run, and the languages it recognizes (app language codes). */
data class EngineModel(val id: String, val displayName: String, val languages: List<String>)

/**
 * Everything the app needs to know about a speech engine without knowing which one it is.
 *
 * To add an engine: implement [TranscriptionEngine] (or [StreamingTranscriptionEngine] if it segments speech
 * itself), describe it here, add its [TranscriptionEngineType] and list it in [TranscriptionEngineFactory.providers].
 */
interface EngineProvider {
    val type: TranscriptionEngineType
    val displayName: String
    val models: List<EngineModel>

    /** Whether the engine listens for [com.voiceinput.config.PreferencesManager.personalWords]. */
    val usesPersonalWords: Boolean get() = false

    fun isInstalled(context: Context, model: EngineModel): Boolean
    fun create(context: Context, model: EngineModel, language: String): TranscriptionEngine

    /** The preferred model if it speaks [language], else the first one that does. */
    fun modelFor(language: String, preferredId: String?): EngineModel? {
        val speaking = models.filter { language in it.languages }
        return speaking.firstOrNull { it.id == preferredId } ?: speaking.firstOrNull()
    }
}

object WhisperProvider : EngineProvider {
    override val type = TranscriptionEngineType.WHISPER
    override val displayName = "Whisper"
    override val models = listOf(
        EngineModel("whisper-small-int8", "Small INT8 (multilingual)", WhisperEngine.LANGUAGE_TOKENS.keys.toList())
    )

    override fun isInstalled(context: Context, model: EngineModel): Boolean =
        context.assets.list("models").orEmpty().contains("Whisper_encoder.onnx")

    override fun create(context: Context, model: EngineModel, language: String): TranscriptionEngine =
        WhisperEngine(context = context, language = language)
}

object MoonshineProvider : EngineProvider {
    override val type = TranscriptionEngineType.MOONSHINE
    override val displayName = "Moonshine"
    override val models = listOf(
        EngineModel(TranscriptionEngineFactory.MOONSHINE_MODEL_DIR, "Medium Streaming (English)", listOf("en"))
    )

    private fun modelDir(context: Context, model: EngineModel) = File(ConfigRepository(context).getModelsDir(), model.id)

    override fun isInstalled(context: Context, model: EngineModel): Boolean = modelDir(context, model).isDirectory

    override fun create(context: Context, model: EngineModel, language: String): TranscriptionEngine =
        MoonshineTranscriptionEngine(modelDir = modelDir(context, model), language = language)
}

object TinyAsrProvider : EngineProvider {
    override val type = TranscriptionEngineType.TINYASR
    override val displayName = "TinyASR"
    override val usesPersonalWords = true
    override val models = listOf(
        EngineModel("en-ru-uk.tzf", "English, Russian, Ukrainian", listOf("en", "ru", "uk")),
        EngineModel(
            "bg-sr-hr-bs-sl-mk.tzf",
            "Bulgarian and South Slavic",
            listOf("bg", "sr", "hr", "bs", "sl", "mk")
        )
    )

    override fun isInstalled(context: Context, model: EngineModel): Boolean {
        val store = TinyAsrModelStore(context)
        return store.isAvailable(model.id) && store.isAvailable(TinyAsrModelStore.VAD)
    }

    override fun create(context: Context, model: EngineModel, language: String): TranscriptionEngine =
        PreferencesManager(context).let { prefs ->
            TinyAsrEngine(TinyAsrModelStore(context), model, language) { prefs.personalWords }
        }
}
