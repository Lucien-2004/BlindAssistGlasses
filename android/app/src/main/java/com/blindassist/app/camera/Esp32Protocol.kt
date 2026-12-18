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
    /** The middle sonar saw something close (esp32-cam firmware). Payload: uint16 LE distance in cm. */
    const val TYPE_OBSTACLE = 0x22
    /**
     * Facing direction from the glasses' compass (esp32-cam firmware), about twice a second.
     * Payload: float32 LE degrees (0 = north, 90 = east, 180 = south, 270 = west) + uint8 index
     * into [DIRECTIONS].
     */
    const val TYPE_HEADING = 0x23

    // ---- Phone → glasses (same framing, sent the other way on the same TCP connection) ----
    /** Speech for the glasses' speaker: PCM 16-bit LE, mono, [AUDIO_SAMPLE_RATE] Hz. */
    const val TYPE_AUDIO = 0x30
    /** Stop: the glasses drop all audio not yet played (an urgent message interrupts). No payload. */
    const val TYPE_AUDIO_STOP = 0x31
    /** Turn the glasses' microphone on: they start sending [TYPE_MIC]. No payload. */
    const val TYPE_MIC_START = 0x32
    /** Turn the glasses' microphone off. No payload. */
    const val TYPE_MIC_STOP = 0x33
    /** Glasses → phone: microphone audio, PCM 16-bit LE mono [AUDIO_SAMPLE_RATE] Hz, 100 ms per packet. */
    const val TYPE_MIC = 0x40
    const val AUDIO_SAMPLE_RATE = 16_000

    /** Header + payload of one packet, ready to write. */
    fun encode(type: Int, payload: ByteArray, offset: Int = 0, length: Int = payload.size - offset): ByteArray {
        val out = ByteArray(7 + length)
        out[0] = MAGIC_0.toByte(); out[1] = MAGIC_1.toByte(); out[2] = type.toByte()
        out[3] = length.toByte(); out[4] = (length shr 8).toByte()
        out[5] = (length shr 16).toByte(); out[6] = (length shr 24).toByte()
        System.arraycopy(payload, offset, out, 7, length)
        return out
    }

    /** North, east, south, west, as the glasses number them in [TYPE_HEADING]. */
    val DIRECTIONS = arrayOf("北", "東", "南", "西")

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

    private fun le32(p: ByteArray, at: Int): Int =
        (p[at].toInt() and 0xFF) or ((p[at + 1].toInt() and 0xFF) shl 8) or
            ((p[at + 2].toInt() and 0xFF) shl 16) or ((p[at + 3].toInt() and 0xFF) shl 24)

    /** Distance in a [TYPE_OBSTACLE] payload in cm; -1 when the payload carries none. */
    fun decodeObstacle(payload: ByteArray): Int {
        if (payload.size < 2) return -1
        val v = (payload[0].toInt() and 0xFF) or ((payload[1].toInt() and 0xFF) shl 8)
        return if (v == NO_ECHO) -1 else v
    }

    /** Heading in degrees (0 until 360) from a [TYPE_HEADING] payload; null when it is unusable. */
    fun decodeHeading(payload: ByteArray): Float? {
        if (payload.size < 4) return null
        val deg = Float.fromBits(le32(payload, 0))
        if (!deg.isFinite()) return null
        return ((deg % 360f) + 360f) % 360f
    }

    /** 北 / 東 / 南 / 西 for a heading in degrees (nearest of the four). */
    fun directionName(degrees: Float): String = DIRECTIONS[(((degrees + 45f) / 90f).toInt() % 4 + 4) % 4]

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
