package com.blindassist.app

import com.blindassist.app.camera.Esp32PacketReader
import com.blindassist.app.camera.Esp32Protocol
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Fall and IMU packets from the glasses over the existing TCP link. */
class FallPacketTest {
    private fun packet(type: Int, payload: ByteArray): ByteArray {
        val b = ByteBuffer.allocate(7 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put(0xBA.toByte()).put(0xC1.toByte()).put(type.toByte()).putInt(payload.size).put(payload)
        return b.array()
    }
    private fun floats(vararg v: Float): ByteArray {
        val b = ByteBuffer.allocate(4 * v.size).order(ByteOrder.LITTLE_ENDIAN)
        v.forEach { b.putFloat(it) }
        return b.array()
    }

    @Test fun fallPacketCarriesTheSize() {
        val reader = Esp32PacketReader(ByteArrayInputStream(packet(Esp32Protocol.TYPE_FALL, floats(0.85f))))
        val p = reader.next()
        assertEquals(Esp32Protocol.TYPE_FALL, p.type)
        assertEquals(0.85f, Esp32Protocol.decodeFall(p.payload), 1e-6f)
    }

    @Test fun emptyOrBadFallPayloadStillMeansAFall() {
        assertEquals(0f, Esp32Protocol.decodeFall(ByteArray(0)), 0f)
        assertEquals(0f, Esp32Protocol.decodeFall(floats(Float.NaN)), 0f)
        assertEquals(0f, Esp32Protocol.decodeFall(floats(-1f)), 0f)
    }

    @Test fun imuPacketsBetweenFallsAreReadPastCleanly() {
        val stream = packet(Esp32Protocol.TYPE_IMU, floats(0.1f, 0.9f)) +
            packet(Esp32Protocol.TYPE_FALL, floats(1.2f))
        val reader = Esp32PacketReader(ByteArrayInputStream(stream))
        assertEquals(Esp32Protocol.TYPE_IMU, reader.next().type)
        val fall = reader.next()
        assertEquals(Esp32Protocol.TYPE_FALL, fall.type)
        assertEquals(1.2f, Esp32Protocol.decodeFall(fall.payload), 1e-6f)
    }
}
