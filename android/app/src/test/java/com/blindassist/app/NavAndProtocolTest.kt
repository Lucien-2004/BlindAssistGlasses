package com.blindassist.app

import com.blindassist.app.camera.Esp32Discovery
import com.blindassist.app.camera.Esp32PacketReader
import com.blindassist.app.camera.Esp32Protocol
import com.blindassist.app.nav.Geo
import com.blindassist.app.nav.LatLng
import com.blindassist.app.nav.MapsClient
import com.blindassist.app.nav.Route
import com.blindassist.app.nav.RouteProgress
import com.blindassist.app.nav.RouteStep
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class NavAndProtocolTest {

    @Test
    fun decodesGoogleSamplePolyline() {
        val pts = Geo.decodePolyline("_p~iF~ps|U_ulLnnqC_mqNvxq`@")
        assertEquals(3, pts.size)
        assertEquals(38.5, pts[0].lat, 1e-5); assertEquals(-120.2, pts[0].lng, 1e-5)
        assertEquals(43.252, pts[2].lat, 1e-5); assertEquals(-126.453, pts[2].lng, 1e-5)
    }

    @Test
    fun parsesRoutesApiResponse() {
        val json = """
            {"routes":[{"distanceMeters":350,"duration":"280s","legs":[{"steps":[
              {"distanceMeters":200,"startLocation":{"latLng":{"latitude":25.0,"longitude":121.0}},
               "endLocation":{"latLng":{"latitude":25.0018,"longitude":121.0}},
               "navigationInstruction":{"maneuver":"DEPART","instructions":"往北走\n朝中山路"}},
              {"distanceMeters":150,"startLocation":{"latLng":{"latitude":25.0018,"longitude":121.0}},
               "endLocation":{"latLng":{"latitude":25.0018,"longitude":121.0015}},
               "navigationInstruction":{"maneuver":"TURN_RIGHT","instructions":"向右轉"}}
            ]}]}]}
        """.trimIndent()
        val route = MapsClient.parseRoute(json)!!
        assertEquals(2, route.steps.size)
        assertEquals("往北走，朝中山路", route.steps[0].instruction)
        assertEquals(280, route.durationSeconds)
    }

    @Test
    fun parsesPlacesResponse() {
        val json = """{"places":[{"displayName":{"text":"全家便利商店 銘傳店"},"formattedAddress":"台北市",
            "location":{"latitude":25.08,"longitude":121.52}}]}"""
        val p = MapsClient.parsePlaces(json).single()
        assertEquals("全家便利商店 銘傳店", p.name)
        assertEquals(121.52, p.location.lng, 1e-9)
    }

    private val route = Route(
        steps = listOf(
            RouteStep("往北走", 200, LatLng(25.0, 121.0), LatLng(25.0018, 121.0)),
            RouteStep("向右轉", 150, LatLng(25.0018, 121.0), LatLng(25.0018, 121.0015)),
        ),
        distanceMeters = 350, durationSeconds = 280,
    )

    @Test
    fun advancesStepsAndArrives() {
        val p = RouteProgress(route)
        assertNull(p.update(LatLng(25.0009, 121.0)))
        val next = p.update(LatLng(25.00178, 121.0)) as RouteProgress.Event.NextStep
        assertEquals("向右轉", next.step.instruction)
        assertEquals(RouteProgress.Event.Arrived, p.update(LatLng(25.0018, 121.00149)))
    }

    @Test
    fun detectsOffRouteAfterSeveralFixes() {
        val p = RouteProgress(route)
        val far = LatLng(25.0009, 121.001) // ~100 m east of the first step
        assertNull(p.update(far))
        assertNull(p.update(far))
        assertEquals(RouteProgress.Event.OffRoute, p.update(far))
    }

    @Test
    fun packetReaderResyncsAfterGarbage() {
        val bytes = ByteArrayOutputStream().apply {
            write(byteArrayOf(0x00, 0x12, 0xBA.toByte())) // junk, including a lone first magic byte
            writePacket(Esp32Protocol.TYPE_ULTRASONIC, byteArrayOf(0x78, 0x00, 0xFF.toByte(), 0xFF.toByte(), 0x2C, 0x01))
            writePacket(Esp32Protocol.TYPE_JPEG_LEFT, byteArrayOf(1, 2, 3))
        }.toByteArray()
        val reader = Esp32PacketReader(ByteArrayInputStream(bytes))

        val sonar = reader.next()
        assertEquals(Esp32Protocol.TYPE_ULTRASONIC, sonar.type)
        assertArrayEquals(intArrayOf(120, -1, 300), Esp32Protocol.decodeUltrasonic(sonar.payload))
        val jpeg = reader.next()
        assertEquals(Esp32Protocol.TYPE_JPEG_LEFT, jpeg.type)
        assertArrayEquals(byteArrayOf(1, 2, 3), jpeg.payload)
    }

    @Test
    fun certFingerprintIsUppercaseHexWithoutColons() {
        // SHA-1("abc"), the FIPS 180 test vector.
        assertEquals("A9993E364706816ABA3E25717850C26C9CD0D89D", MapsClient.certSha1Hex("abc".toByteArray()))
    }

    @Test
    fun parsesDiscoveryBeacon() {
        assertEquals(8888, Esp32Discovery.parseBeacon("CLEARPATH 8888"))
        assertEquals(8888, Esp32Discovery.parseBeacon("CLEARPATH 8888\n"))
        assertNull(Esp32Discovery.parseBeacon("SOMETHING 8888"))
        assertNull(Esp32Discovery.parseBeacon("CLEARPATH 99999"))
    }

    private fun ByteArrayOutputStream.writePacket(type: Int, payload: ByteArray) {
        write(Esp32Protocol.MAGIC_0); write(Esp32Protocol.MAGIC_1); write(type)
        val n = payload.size
        write(n and 0xFF); write((n shr 8) and 0xFF); write((n shr 16) and 0xFF); write((n shr 24) and 0xFF)
        write(payload)
    }
}
