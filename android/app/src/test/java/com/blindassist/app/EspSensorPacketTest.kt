package com.blindassist.app

import com.blindassist.app.ask.AiServerClient
import com.blindassist.app.camera.Esp32PacketReader
import com.blindassist.app.camera.Esp32Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Obstacle and heading packets from the esp32-cam firmware, and what the app sends on to the server. */
class EspSensorPacketTest {
    private fun packet(type: Int, payload: ByteArray): ByteArray {
        val b = ByteBuffer.allocate(7 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put(0xBA.toByte()).put(0xC1.toByte()).put(type.toByte()).putInt(payload.size).put(payload)
        return b.array()
    }

    @Test fun obstacleCarriesTheDistance() {
        val payload = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(85).array()
        val p = Esp32PacketReader(ByteArrayInputStream(packet(Esp32Protocol.TYPE_OBSTACLE, payload))).next()
        assertEquals(Esp32Protocol.TYPE_OBSTACLE, p.type)
        assertEquals(85, Esp32Protocol.decodeObstacle(p.payload))
        assertEquals(-1, Esp32Protocol.decodeObstacle(ByteArray(0)))
    }

    @Test fun headingIsDecodedAndNamed() {
        val payload = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN).putFloat(92f).put(1).array()
        val p = Esp32PacketReader(ByteArrayInputStream(packet(Esp32Protocol.TYPE_HEADING, payload))).next()
        val deg = Esp32Protocol.decodeHeading(p.payload)!!
        assertEquals(92f, deg, 1e-4f)
        assertEquals("東", Esp32Protocol.directionName(deg))
        assertEquals("北", Esp32Protocol.directionName(350f))
        assertEquals("南", Esp32Protocol.directionName(180f))
        assertEquals("西", Esp32Protocol.directionName(271f))
        assertNull(Esp32Protocol.decodeHeading(ByteArray(2)))
    }

    @Test fun locationCarriesTheGlassesHeading() {
        assertEquals(
            "{\"latitude\":24.9907820,\"longitude\":121.3465250,\"heading\":92.0,\"direction\":\"東\"," +
                "\"headingSource\":\"esp32\",\"source\":\"android-app\"}",
            AiServerClient.locationJson(24.990782, 121.346525, 92f),
        )
    }

    @Test fun cautionBody() {
        assertEquals(
            "{\"event\":\"fall\",\"message\":\"使用者可能跌倒\",\"sizeG\":0.85,\"time\":1763000000000," +
                "\"latitude\":24.9907820,\"longitude\":121.3465250,\"heading\":92.0,\"direction\":\"東\"," +
                "\"source\":\"android-app\",\"sensor\":\"esp32\"}",
            AiServerClient.cautionJson(0.85f, 1763000000000L, 24.990782, 121.346525, 92f),
        )
        assertEquals(
            "{\"event\":\"fall\",\"message\":\"使用者可能跌倒\",\"sizeG\":0.00,\"time\":1," +
                "\"latitude\":null,\"longitude\":null,\"heading\":null,\"direction\":null," +
                "\"source\":\"android-app\",\"sensor\":\"esp32\"}",
            AiServerClient.cautionJson(0f, 1L, null, null, null),
        )
    }

    @Test fun telemetryBodyMatchesTheServer() {
        assertEquals(
            "{\"latitude\":24.9850225,\"longitude\":121.3413665,\"address\":\"桃園市龜山區\\\"S\\\"樓\"," +
                "\"heading\":44.6,\"battery\":76,\"source\":\"android-app\"}",
            AiServerClient.telemetryJson(24.9850225, 121.3413665, "桃園市龜山區\"S\"樓", 44.6f, 76),
        )
        // Server needs 0 <= heading < 360, battery 0..100 and a non-empty address.
        assertEquals(
            "{\"latitude\":1.0000000,\"longitude\":2.0000000,\"address\":\"1.000000, 2.000000\"," +
                "\"heading\":0.0,\"battery\":100,\"source\":\"android-app\"}",
            AiServerClient.telemetryJson(1.0, 2.0, " ", 360f, 150),
        )
    }
}
