package com.blindassist.app.nav

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class Place(val name: String, val address: String, val location: LatLng)

class MapsException(message: String) : IOException(message)

/**
 * Google Maps Platform over plain HTTPS: Places API (New) Text Search to find the
 * destination and Routes API computeRoutes (WALK) for the turn-by-turn steps.
 * Routes API is the successor to the Directions API named in the proposal.
 * Blocking; call from a background dispatcher.
 */
class MapsClient(private val apiKey: String) {

    val hasKey get() = apiKey.isNotBlank()

    fun searchPlace(query: String, near: LatLng, nearest: Boolean): Place? {
        val body = JSONObject()
            .put("textQuery", query)
            .put("languageCode", "zh-TW")
            .put("regionCode", "TW")
            .put("locationBias", JSONObject().put("circle", JSONObject()
                .put("center", latLngJson(near))
                .put("radius", if (nearest) 2000.0 else 20000.0)))
        if (nearest) body.put("rankPreference", "DISTANCE")
        val json = post(
            "https://places.googleapis.com/v1/places:searchText",
            "places.displayName,places.formattedAddress,places.location",
            body,
        )
        return parsePlaces(json).firstOrNull()
    }

    fun walkingRoute(origin: LatLng, destination: LatLng): Route {
        val body = JSONObject()
            .put("origin", waypoint(origin))
            .put("destination", waypoint(destination))
            .put("travelMode", "WALK")
            .put("languageCode", "zh-TW")
            .put("units", "METRIC")
        val json = post(
            "https://routes.googleapis.com/directions/v2:computeRoutes",
            "routes.distanceMeters,routes.duration,routes.legs.steps.distanceMeters," +
                "routes.legs.steps.navigationInstruction,routes.legs.steps.startLocation," +
                "routes.legs.steps.endLocation,routes.legs.steps.polyline",
            body,
        )
        return parseRoute(json) ?: throw MapsException("找不到步行路線")
    }

    private fun post(url: String, fieldMask: String, body: JSONObject): String {
        if (!hasKey) throw MapsException("尚未設定 Google Maps 金鑰")
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 8000
            conn.readTimeout = 10000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("X-Goog-Api-Key", apiKey)
            conn.setRequestProperty("X-Goog-FieldMask", fieldMask)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw MapsException("地圖服務錯誤 $code：${errorMessage(text)}")
            return text
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        fun parsePlaces(json: String): List<Place> {
            val places = JSONObject(json).optJSONArray("places") ?: return emptyList()
            return (0 until places.length()).mapNotNull { i ->
                val p = places.getJSONObject(i)
                val loc = p.optJSONObject("location") ?: return@mapNotNull null
                Place(
                    name = p.optJSONObject("displayName")?.optString("text").orEmpty(),
                    address = p.optString("formattedAddress"),
                    location = LatLng(loc.getDouble("latitude"), loc.getDouble("longitude")),
                )
            }
        }

        fun parseRoute(json: String): Route? {
            val route = JSONObject(json).optJSONArray("routes")?.optJSONObject(0) ?: return null
            val steps = ArrayList<RouteStep>()
            val legs = route.optJSONArray("legs") ?: JSONArray()
            for (l in 0 until legs.length()) {
                val legSteps = legs.getJSONObject(l).optJSONArray("steps") ?: continue
                for (s in 0 until legSteps.length()) {
                    val step = legSteps.getJSONObject(s)
                    val start = parseLatLng(step.getJSONObject("startLocation"))
                    val end = parseLatLng(step.getJSONObject("endLocation"))
                    val encoded = step.optJSONObject("polyline")?.optString("encodedPolyline").orEmpty()
                    val path = if (encoded.isNotEmpty()) Geo.decodePolyline(encoded) else listOf(start, end)
                    val instruction = step.optJSONObject("navigationInstruction")
                        ?.optString("instructions").orEmpty()
                        .replace('\n', '，')
                    steps += RouteStep(
                        instruction = instruction.ifBlank { "繼續前進" },
                        distanceMeters = step.optInt("distanceMeters"),
                        start = start,
                        end = end,
                        path = path,
                    )
                }
            }
            if (steps.isEmpty()) return null
            return Route(
                steps = steps,
                distanceMeters = route.optInt("distanceMeters"),
                durationSeconds = route.optString("duration").removeSuffix("s").toIntOrNull() ?: 0,
            )
        }

        private fun parseLatLng(o: JSONObject): LatLng {
            val ll = o.getJSONObject("latLng")
            return LatLng(ll.getDouble("latitude"), ll.getDouble("longitude"))
        }

        private fun latLngJson(p: LatLng) = JSONObject().put("latitude", p.lat).put("longitude", p.lng)

        private fun waypoint(p: LatLng) = JSONObject().put("location", JSONObject().put("latLng", latLngJson(p)))

        private fun errorMessage(body: String): String =
            runCatching { JSONObject(body).getJSONObject("error").getString("message") }.getOrDefault(body.take(120))
    }
}
