package com.blindassist.app.camera

import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/**
 * Wire format of the XIAO ESP32S3 → phone Wi-Fi (TCP) link. See docs/esp32_protocol.md.
 *
 *   0xBA 0xC1 | type (1 byte) | payload length (uint32 little-endian) | payload
 */
object Esp32Protocol {
    const val MAGIC_0 = 0xBA
    const val MAGIC_1 = 0xC1

    const val TYPE_JPEG_LEFT = 0x01
    /** Reserved for the second stereo camera; not consumed yet. */
    const val TYPE_JPEG_RIGHT = 0x02
    const val TYPE_ULTRASONIC = 0x10
    /** Possible fall seen by the glasses' MPU6050. Payload: float32 LE change in g (may be empty). */
    const val TYPE_FALL = 0x20
    /** MPU6050 x, y in g (2 × float32 LE), sent about 10 times a second; also keeps the link alive. */
    const val TYPE_IMU = 0x21

    const val MAX_PAYLOAD = 512 * 1024
    const val NO_ECHO = 0xFFFF

    class Packet(val type: Int, val payload: ByteArray)

    /** Size of the change in a [TYPE_FALL] payload; 0 when the payload carries none. */
    fun decodeFall(payload: ByteArray): Float {
        if (payload.size < 4) return 0f
        val bits = (payload[0].toInt() and 0xFF) or ((payload[1].toInt() and 0xFF) shl 8) or
            ((payload[2].toInt() and 0xFF) shl 16) or ((payload[3].toInt() and 0xFF) shl 24)
        return Float.fromBits(bits).takeIf { it.isFinite() && it >= 0f } ?: 0f
    }

    /** Decodes uint16 little-endian centimetre readings; NO_ECHO becomes -1. */
    fun decodeUltrasonic(payload: ByteArray): IntArray {
        val n = payload.size / 2
        return IntArray(n) { i ->
            val v = (payload[2 * i].toInt() and 0xFF) or ((payload[2 * i + 1].toInt() and 0xFF) shl 8)
            if (v == NO_ECHO) -1 else v
        }
    }
}

/** Reads packets from a byte stream, resynchronising on the magic bytes after corruption. */
class Esp32PacketReader(private val input: InputStream) {

    /** Blocks until the next valid packet. Throws [EOFException] when the stream ends. */
    fun next(): Esp32Protocol.Packet {
        while (true) {
            syncToMagic()
            val type = readByte()
            val length = readByte() or (readByte() shl 8) or (readByte() shl 16) or (readByte() shl 24)
            if (length < 0 || length > Esp32Protocol.MAX_PAYLOAD) continue // garbage header, resync
            val payload = ByteArray(length)
            readFully(payload)
            return Esp32Protocol.Packet(type, payload)
        }
    }

    private fun syncToMagic() {
        var prev = readByte()
        while (true) {
            val cur = readByte()
            if (prev == Esp32Protocol.MAGIC_0 && cur == Esp32Protocol.MAGIC_1) return
            prev = cur
        }
    }

    private fun readByte(): Int {
        val b = input.read()
        if (b < 0) throw EOFException("glasses stream closed")
        return b
    }

    private fun readFully(buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n < 0) throw IOException("glasses stream closed mid-packet")
            off += n
        }
    }
}
