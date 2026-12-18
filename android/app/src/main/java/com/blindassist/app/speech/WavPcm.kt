package com.blindassist.app.speech

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Turns a WAV file (TextToSpeech output, the AI server's answers) into the glasses' audio format. */
object WavPcm {

    /**
     * 16-bit PCM WAV → 16-bit LE mono PCM at [targetRate] (channels mixed down, linearly resampled).
     * Returns null for anything that is not 16-bit PCM WAV.
     */
    fun toMonoPcm(wav: ByteArray, targetRate: Int): ByteArray? {
        if (wav.size < 12) return null
        val b = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        if (tag(wav, 0) != "RIFF" || tag(wav, 8) != "WAVE") return null
        var pos = 12
        var channels = 0; var rate = 0; var bits = 0; var format = 0
        var dataAt = -1; var dataLen = 0
        while (pos + 8 <= wav.size) {
            val id = tag(wav, pos)
            val len = b.getInt(pos + 4)
            val body = pos + 8
            if (id == "fmt " && body + 16 <= wav.size) {
                format = b.getShort(body).toInt()
                channels = b.getShort(body + 2).toInt()
                rate = b.getInt(body + 4)
                bits = b.getShort(body + 14).toInt()
            } else if (id == "data") {
                dataAt = body
                // Streaming writers leave the length 0 or too big: take what is there.
                dataLen = if (len <= 0 || body + len > wav.size) wav.size - body else len
                break
            }
            if (len < 0) return null
            pos = body + len + (len and 1)
        }
        if (dataAt < 0 || format != 1 || bits != 16 || channels < 1 || rate <= 0) return null

        val frames = dataLen / (2 * channels)
        val mono = ShortArray(frames) { f ->
            var sum = 0
            for (c in 0 until channels) sum += b.getShort(dataAt + (f * channels + c) * 2)
            (sum / channels).toShort()
        }
        val outFrames = if (rate == targetRate) frames else (frames.toLong() * targetRate / rate).toInt()
        val out = ByteBuffer.allocate(outFrames * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until outFrames) {
            val s: Int = if (rate == targetRate) mono[i].toInt() else {
                val x = i.toDouble() * rate / targetRate
                val i0 = x.toInt().coerceAtMost(frames - 1)
                val i1 = (i0 + 1).coerceAtMost(frames - 1)
                val t = x - i0
                (mono[i0] * (1 - t) + mono[i1] * t).toInt()
            }
            out.putShort(s.toShort())
        }
        return out.array()
    }

    private fun tag(a: ByteArray, at: Int) = String(a, at, 4, Charsets.US_ASCII)
}
