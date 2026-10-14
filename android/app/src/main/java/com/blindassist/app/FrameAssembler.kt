package com.blindassist.app

/** BLE protocol v1, unsigned little-endian integers; packets never mix frames. */
class FrameAssembler {
    data class Frame(val jpeg: ByteArray, val width: Int, val height: Int)
    private var buffer: ByteArray? = null
    private var frameId = 0L
    private var offset = 0
    private var width = 0
    private var height = 0
    private var started = 0L

    @Synchronized fun reset() { buffer = null; offset = 0 }

    @Synchronized fun accept(packet: ByteArray, now: Long): Frame? {
        if (buffer != null && now - started > 3000) reset()
        if (packet.size < 4 || packet[0] != 0xBA.toByte() || packet[1] != 1.toByte()) return null
        fun uint(at: Int, count: Int): Long = (0 until count).fold(0L) { value, i ->
            value or ((packet[at + i].toLong() and 255) shl (8 * i))
        }
        if (packet[2] == 0.toByte()) {
            reset()
            if (packet.size != 16 || packet[3] != 0.toByte()) return null
            val length = uint(8, 4)
            width = uint(12, 2).toInt()
            height = uint(14, 2).toInt()
            if (length !in 4L..262144L || width != 320 || height != 240) return null
            frameId = uint(4, 4)
            buffer = ByteArray(length.toInt())
            started = now
        } else if (packet[2] == 1.toByte()) {
            val bytes = buffer ?: return null
            if (packet.size <= 12 || packet[3] != 0.toByte()) { reset(); return null }
            if (uint(4, 4) != frameId) return null
            val position = uint(8, 4)
            if (position != offset.toLong() || packet.size - 12 > bytes.size - offset) {
                reset(); return null
            }
            packet.copyInto(bytes, offset, 12)
            offset += packet.size - 12
            if (offset == bytes.size) {
                reset()
                if (bytes[0] != 0xff.toByte() || bytes[1] != 0xd8.toByte() ||
                    bytes[bytes.size - 2] != 0xff.toByte() || bytes.last() != 0xd9.toByte()) return null
                return Frame(bytes, width, height)
            }
        }
        return null
    }
}
