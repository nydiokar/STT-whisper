package com.voiceinput.core

import com.voiceinput.config.TranscriptionEngineType
import com.voiceinput.data.RecordingArchive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class EngineSelectionTest {

    @Test
    fun `every engine type has exactly one provider with distinct models`() {
        val providers = TranscriptionEngineFactory.providers
        assertEquals(TranscriptionEngineType.values().toSet(), providers.map { it.type }.toSet())
        assertEquals(providers.size, providers.distinctBy { it.type }.size)
        providers.forEach { p -> assertEquals(p.models.size, p.models.distinctBy { it.id }.size) }
    }

    @Test
    fun `the language decides the model unless the preferred one speaks it`() {
        assertEquals("en-ru-uk.tzf", TinyAsrProvider.modelFor("en", null)?.id)
        assertEquals("bg-sr-hr-bs-sl-mk.tzf", TinyAsrProvider.modelFor("bg", "en-ru-uk.tzf")?.id)
        assertEquals("en-ru-uk.tzf", TinyAsrProvider.modelFor("en", "no-such-model")?.id)
        assertNull(TinyAsrProvider.modelFor("de", "en-ru-uk.tzf"))
        assertEquals("whisper-small-int8", WhisperProvider.modelFor("bg", null)?.id)
    }

    @Test
    fun `word lists become text`() {
        fun line(json: String) = TinyAsrText.line(json.toByteArray())
        assertEquals("Здравей, свят.", line("""[{"text":"Здравей"},{"text":",","join":true},{"text":"свят."}]"""))
        assertEquals("Thank you", line("""[{"text":"Thank"},{"text":"you..."}]"""))
        assertEquals("", line("[]"))
    }

    @Test
    fun `archived audio is a valid wav`() {
        val pcm = byteArrayOf(1, 2, 3, 4)
        val wav = ByteBuffer.wrap(RecordingArchive.wav(pcm, 16000)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(48, wav.capacity())
        assertEquals(40, wav.getInt(4))
        assertEquals(16000, wav.getInt(24))
        assertEquals(32000, wav.getInt(28))
        assertEquals(4, wav.getInt(40))
        assertArrayEquals(pcm, wav.array().copyOfRange(44, 48))
    }
}
