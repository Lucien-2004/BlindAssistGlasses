package com.blindassist.app.ask

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Wraps 16-bit mono PCM in a WAV header, the format the AI server's /api/recognize expects. */
object WavEncoder {
    private const val HEADER_BYTES = 44

    fun encode(pcm: ShortArray, sampleRate: Int, length: Int = pcm.size): ByteArray {
        require(length in 0..pcm.size) { "length out of range" }
        val dataBytes = length * 2
        val buf = ByteBuffer.allocate(HEADER_BYTES + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(Charsets.US_ASCII))
        buf.putInt(36 + dataBytes)
        buf.put("WAVE".toByteArray(Charsets.US_ASCII))
        buf.put("fmt ".toByteArray(Charsets.US_ASCII))
        buf.putInt(16)                // fmt chunk size
        buf.putShort(1)               // PCM
        buf.putShort(1)               // mono
        buf.putInt(sampleRate)
        buf.putInt(sampleRate * 2)    // byte rate
        buf.putShort(2)               // block align
        buf.putShort(16)              // bits per sample
        buf.put("data".toByteArray(Charsets.US_ASCII))
        buf.putInt(dataBytes)
        for (i in 0 until length) buf.putShort(pcm[i])
        return buf.array()
    }
}
