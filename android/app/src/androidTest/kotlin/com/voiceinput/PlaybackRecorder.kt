package com.voiceinput

import com.voiceinput.core.AudioRecorder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.ByteArrayOutputStream

/** A microphone that plays [pcm], for driving the live path with known audio. */
class PlaybackRecorder(
    private val pcm: ByteArray,
    private val chunkBytes: Int = 2048,
    private val realtime: Boolean = false
) : AudioRecorder() {

    private val heard = ByteArrayOutputStream()
    private var played = CompletableDeferred<Unit>()

    @Volatile
    private var on = false

    suspend fun awaitPlayed() = played.await()

    override fun start(): Boolean {
        if (on) return false
        heard.reset()
        played = CompletableDeferred()
        on = true
        return true
    }

    override fun audioStream(): Flow<ByteArray> = flow {
        for (at in pcm.indices step chunkBytes) {
            if (!on) return@flow
            val chunk = pcm.copyOfRange(at, minOf(at + chunkBytes, pcm.size))
            if (realtime) delay(chunk.size / 32L)
            heard.write(chunk)
            emit(chunk)
        }
        played.complete(Unit)
        while (on) delay(5)
    }

    override fun stop(): ByteArray {
        on = false
        return heard.toByteArray()
    }

    override fun release() {
        on = false
    }
}
