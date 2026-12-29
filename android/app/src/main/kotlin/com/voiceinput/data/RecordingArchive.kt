package com.voiceinput.data

import android.content.Context
import android.util.Log
import com.google.gson.GsonBuilder
import com.voiceinput.config.PreferencesManager
import com.voiceinput.core.ModelInfo
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Opt-in archive of finished dictations: one WAV and one JSON with the engine, model and text that came out.
 *
 * Off unless [PreferencesManager.keepRecordings] is set. Files stay on the device, in the app's external
 * files directory, where `adb pull` can read them without root. Cancelled dictations are never kept.
 */
class RecordingArchive(private val context: Context) {

    data class Entry(
        val audio: String,
        val createdAt: Long,
        val appVersion: String,
        val engine: String,
        val engineType: String,
        val language: String,
        val rawText: String,
        val processedText: String
    )

    companion object {
        private const val TAG = "RecordingArchive"
        private const val DIR = "recordings"
        private const val MAX_TOTAL_BYTES = 1L shl 30
        private const val WAV_HEADER_BYTES = 44

        fun wav(pcm16: ByteArray, sampleRate: Int): ByteArray =
            ByteBuffer.allocate(WAV_HEADER_BYTES + pcm16.size).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".toByteArray()).putInt(WAV_HEADER_BYTES - 8 + pcm16.size).put("WAVE".toByteArray())
                .put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
                .putInt(sampleRate).putInt(sampleRate * 2).putShort(2).putShort(16)
                .put("data".toByteArray()).putInt(pcm16.size).put(pcm16)
                .array()
    }

    /** Never fails the dictation: a full disk or a full archive is logged and the recording is dropped. */
    fun save(pcm16: ByteArray, sampleRate: Int, model: ModelInfo, rawText: String, processedText: String) {
        if (pcm16.isEmpty() || !PreferencesManager(context).keepRecordings) return
        try {
            val dir = File(context.getExternalFilesDir(null) ?: throw IOException("no external storage"), DIR)
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("cannot create $dir")
            val used = dir.listFiles().orEmpty().sumOf { it.length() }
            if (used + pcm16.size > MAX_TOTAL_BYTES) throw IOException("archive is full ($used bytes); pull and clear it")

            val now = System.currentTimeMillis()
            val name = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date(now))
            val entry = Entry(
                audio = "$name.wav",
                createdAt = now,
                appVersion = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty(),
                engine = model.name,
                engineType = model.type,
                language = model.language,
                rawText = rawText,
                processedText = processedText
            )
            File(dir, entry.audio).writeBytes(wav(pcm16, sampleRate))
            File(dir, "$name.json").writeText(GsonBuilder().setPrettyPrinting().create().toJson(entry))
        } catch (e: IOException) {
            Log.w(TAG, "Recording not kept: ${e.message}")
        }
    }
}
