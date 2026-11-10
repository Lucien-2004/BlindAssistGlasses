package com.blindassist.app

import com.blindassist.app.ask.AiServerClient
import com.blindassist.app.ask.SpeechEndDetector
import com.blindassist.app.ask.SpeechEndDetector.State
import com.blindassist.app.ask.WavEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AskLogicTest {

    // --- WAV ------------------------------------------------------------------------------------

    @Test
    fun wavHeaderMatchesWhatWhisperExpects() {
        val pcm = shortArrayOf(0, 1000, -1000, 32767, -32768)
        val wav = WavEncoder.encode(pcm, 16_000)
        val b = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(44 + pcm.size * 2, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals(36 + pcm.size * 2, b.getInt(4))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals(1, b.getShort(20).toInt())        // PCM
        assertEquals(1, b.getShort(22).toInt())        // mono
        assertEquals(16_000, b.getInt(24))
        assertEquals(32_000, b.getInt(28))
        assertEquals(16, b.getShort(34).toInt())
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
        assertEquals(pcm.size * 2, b.getInt(40))
        assertEquals(-32768, b.getShort(44 + 4 * 2).toInt())
    }

    @Test
    fun wavUsesOnlyTheRecordedPart() {
        val wav = WavEncoder.encode(ShortArray(100), 16_000, length = 10)
        assertEquals(44 + 20, wav.size)
    }

    // --- End of speech -------------------------------------------------------------------------

    private fun SpeechEndDetector.feedFor(ms: Int, rms: Double): State {
        var s = state
        repeat(ms / 100) { s = feed(rms) }
        return s
    }

    @Test
    fun stopsAfterTheUserFinishesTalking() {
        val d = SpeechEndDetector()
        d.feedFor(300, 100.0)                       // quiet room
        assertEquals(State.SPEAKING, d.feedFor(1500, 3000.0))
        assertEquals(State.SPEAKING, d.feedFor(500, 100.0))   // short pause between words
        assertEquals(State.SPEAKING, d.feedFor(500, 3000.0))
        assertEquals(State.DONE, d.feedFor(1000, 100.0))
        assertTrue(d.heardSpeech)
    }

    @Test
    fun givesUpWhenNobodySpeaks() {
        val d = SpeechEndDetector()
        assertEquals(State.NO_SPEECH, d.feedFor(4000, 100.0))
        assertFalse(d.heardSpeech)
    }

    @Test
    fun noisyRoomRaisesTheBar() {
        val d = SpeechEndDetector()
        d.feedFor(300, 500.0)                       // traffic noise
        assertEquals(1500.0, d.threshold, 1e-9)
        assertEquals(State.WAITING, d.feedFor(500, 900.0))   // noise, not speech
        assertEquals(State.SPEAKING, d.feedFor(100, 4000.0))
    }

    @Test
    fun talkingDuringCalibrationIsStillHeard() {
        val d = SpeechEndDetector()
        d.feedFor(300, 5000.0)                      // user started immediately
        assertEquals(2000.0, d.threshold, 1e-9)     // capped
        assertEquals(State.SPEAKING, d.feedFor(100, 5000.0))
    }

    @Test
    fun neverRecordsLongerThanTheLimit() {
        val d = SpeechEndDetector(maxMs = 7000)
        d.feedFor(300, 100.0)
        assertEquals(State.DONE, d.feedFor(6700, 3000.0))
    }

    @Test
    fun rmsOfASquareWave() {
        assertEquals(1000.0, SpeechEndDetector.rms(shortArrayOf(1000, -1000, 1000, -1000), 4), 1e-9)
        assertEquals(0.0, SpeechEndDetector.rms(ShortArray(0), 0), 1e-9)
    }

    // --- Server address and errors -------------------------------------------------------------

    @Test
    fun bareIpGetsSchemeAndDefaultPort() {
        assertEquals("http://192.168.43.20:8765", AiServerClient.normalizeBaseUrl(" 192.168.43.20 "))
        assertEquals("http://192.168.43.20:9000", AiServerClient.normalizeBaseUrl("192.168.43.20:9000/"))
        assertEquals("http://laptop.local:8765", AiServerClient.normalizeBaseUrl("http://laptop.local:8765/"))
        assertEquals("", AiServerClient.normalizeBaseUrl("  "))
    }

    @Test
    fun locationBodyMatchesTheUnifiedServerApi() {
        assertEquals(
            "{\"latitude\":24.9907820,\"longitude\":121.3465250,\"source\":\"android-app\"}",
            AiServerClient.locationJson(24.990782, 121.346525),
        )
        // Decimal point, never a comma, whatever the phone's language.
        val saved = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY)
            assertEquals(
                "{\"latitude\":-1.5000000,\"longitude\":2.2500000,\"source\":\"android-app\"}",
                AiServerClient.locationJson(-1.5, 2.25),
            )
        } finally {
            java.util.Locale.setDefault(saved)
        }
    }

    @Test
    fun serverErrorsBecomeSpokenMessages() {
        assertEquals(
            AiServerClient.MSG_NO_FRAME,
            AiServerClient.messageForStatus(404, """{"status": false, "message": "No last image is available yet. Call /api/videoframe first."}"""),
        )
        assertEquals(AiServerClient.MSG_REJECTED, AiServerClient.messageForStatus(400, "Content-Type must be audio/wav"))
        assertEquals(AiServerClient.MSG_FAILED, AiServerClient.messageForStatus(500, "Ollama timeout"))
    }
}
