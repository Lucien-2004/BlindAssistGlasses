package com.blindassist.app

import com.blindassist.app.ask.WavEncoder
import com.blindassist.app.camera.Esp32PacketReader
import com.blindassist.app.camera.Esp32Protocol
import com.blindassist.app.speech.WavPcm
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GlassesAudioFormatTest {

    private fun shorts(pcm: ByteArray): ShortArray {
        val b = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        return ShortArray(pcm.size / 2) { b.getShort(it * 2) }
    }

    @Test
    fun sameRateMonoPassesThrough() {
        val samples = shortArrayOf(0, 100, -100, 32767, -32768)
        val pcm = WavPcm.toMonoPcm(WavEncoder.encode(samples, 16_000), 16_000)!!
        assertArrayEquals(samples, shorts(pcm))
    }

    @Test
    fun resamples24kTo16k() {
        val samples = ShortArray(2400) { 1000 }   // 0.1 s at 24 kHz
        val pcm = WavPcm.toMonoPcm(WavEncoder.encode(samples, 24_000), 16_000)!!
        val out = shorts(pcm)
        assertEquals(1600, out.size)              // still 0.1 s
        assert(out.all { it.toInt() == 1000 })
    }

    @Test
    fun stereoIsMixedDown() {
        // Hand-built stereo WAV: frames (100, 300) and (-200, 0).
        val data = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(100).putShort(300).putShort(-200).putShort(0).array()
        val b = ByteBuffer.allocate(44 + data.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + data.size).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(2).putInt(16_000)
            .putInt(64_000).putShort(4).putShort(16)
        b.put("data".toByteArray()).putInt(data.size).put(data)
        val out = shorts(WavPcm.toMonoPcm(b.array(), 16_000)!!)
        assertArrayEquals(shortArrayOf(200, -100), out)
    }

    @Test
    fun rejectsNonWav() {
        assertNull(WavPcm.toMonoPcm(ByteArray(100), 16_000))
    }

    @Test
    fun audioPacketRoundTrips() {
        val payload = ByteArray(10) { it.toByte() }
        val bytes = Esp32Protocol.encode(Esp32Protocol.TYPE_AUDIO, payload, 2, 5)
        val p = Esp32PacketReader(ByteArrayInputStream(bytes)).next()
        assertEquals(Esp32Protocol.TYPE_AUDIO, p.type)
        assertArrayEquals(byteArrayOf(2, 3, 4, 5, 6), p.payload)
    }
}
