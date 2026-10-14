package com.blindassist.app.nav

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class LatLng(val lat: Double, val lng: Double)

object Geo {
    private const val EARTH_RADIUS_M = 6_371_000.0

    fun distanceM(a: LatLng, b: LatLng): Double {
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLng = Math.toRadians(b.lng - a.lng)
        val h = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLng / 2) * sin(dLng / 2)
        return 2 * EARTH_RADIUS_M * atan2(sqrt(h), sqrt(1 - h))
    }

    /** Distance from [p] to segment [a]-[b]; flat-earth projection is fine at walking scale. */
    fun distanceToSegmentM(p: LatLng, a: LatLng, b: LatLng): Double {
        val kx = EARTH_RADIUS_M * cos(Math.toRadians(p.lat)) * Math.PI / 180
        val ky = EARTH_RADIUS_M * Math.PI / 180
        val ax = (a.lng - p.lng) * kx; val ay = (a.lat - p.lat) * ky
        val bx = (b.lng - p.lng) * kx; val by = (b.lat - p.lat) * ky
        val dx = bx - ax; val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
        val cx = ax + t * dx; val cy = ay + t * dy
        return sqrt(cx * cx + cy * cy)
    }

    fun distanceToPolylineM(p: LatLng, line: List<LatLng>): Double = when (line.size) {
        0 -> Double.MAX_VALUE
        1 -> distanceM(p, line[0])
        else -> (0 until line.size - 1).minOf { distanceToSegmentM(p, line[it], line[it + 1]) }
    }

    /** Google encoded polyline algorithm format. */
    fun decodePolyline(encoded: String): List<LatLng> {
        val out = ArrayList<LatLng>()
        var index = 0
        var lat = 0
        var lng = 0
        while (index < encoded.length) {
            for (axis in 0..1) {
                var result = 0
                var shift = 0
                var b: Int
                do {
                    b = encoded[index++].code - 63
                    result = result or ((b and 0x1f) shl shift)
                    shift += 5
                } while (b >= 0x20)
                val delta = if (result and 1 != 0) (result shr 1).inv() else result shr 1
                if (axis == 0) lat += delta else lng += delta
            }
            out += LatLng(lat / 1e5, lng / 1e5)
        }
        return out
    }
}
