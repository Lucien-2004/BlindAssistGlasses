package com.blindassist.app.nav

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** What the server said about a spoken destination. */
sealed interface SavedPlaceResult {
    /** Exactly one saved place matched: navigate straight to it, no Google search. */
    data class Match(val place: Place) : SavedPlaceResult

    /** Several saved places matched: never pick one; ask the user. */
    data class Ambiguous(val candidates: List<Place>) : SavedPlaceResult

    /** Not a saved place: search Google Places with [query] (or the original words). */
    data class NotFound(val query: String?) : SavedPlaceResult
}

/**
 * Looks a spoken destination up in the places the family saved on the web dashboard:
 * POST /api/navigation/resolve on the BlindAssistDevice unified server.
 *
 * Only Chinese and English are handled here. The app has already taken the destination out of
 * the sentence (「帶我去 home」 → "home"), so the server only matches names and aliases.
 * Blocking; call from a background thread. Returns null when no server is set or the request
 * fails, so the caller falls back to Google Places.
 */
class SavedPlaceResolver(
    private val baseUrl: () -> String,
    private val connectTimeoutMs: Int = 3_000,
    private val readTimeoutMs: Int = 3_000,
) {
    fun resolve(destination: String): SavedPlaceResult? {
        val base = baseUrl()
        if (base.isEmpty() || destination.isBlank()) return null
        return try {
            val conn = URL("$base/api/navigation/resolve").openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.connectTimeout = connectTimeoutMs
                conn.readTimeout = readTimeoutMs
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                val body = requestJson(destination).toByteArray(Charsets.UTF_8)
                conn.setFixedLengthStreamingMode(body.size)
                conn.outputStream.use { it.write(body) }
                if (conn.responseCode != 200) return null
                parse(conn.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8))
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            null
        }
    }

    companion object {
        /** "zh-TW" when the text has Chinese characters, "en-US" when it is plain Latin text. */
        fun languageFor(text: String): String =
            if (text.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }) "zh-TW"
            else if (text.any { it.isLetter() }) "en-US"
            else "zh-TW"

        fun requestJson(destination: String): String =
            JSONObject()
                .put("utterance", destination.trim())
                .put("language", languageFor(destination))
                .toString()

        /** Parses a 200 response; null for anything unexpected (treated like "server unavailable"). */
        fun parse(json: String): SavedPlaceResult? = runCatching {
            val o = JSONObject(json)
            when (o.optString("matchType")) {
                "saved_place" -> o.optJSONObject("destination")?.let(::placeOf)?.let { SavedPlaceResult.Match(it) }
                "ambiguous" -> {
                    val arr = o.optJSONArray("candidates") ?: return@runCatching null
                    val places = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::placeOf) }
                    if (places.isEmpty()) null else SavedPlaceResult.Ambiguous(places)
                }
                "not_found" -> SavedPlaceResult.NotFound(o.optString("query").takeIf { it.isNotBlank() })
                else -> null
            }
        }.getOrNull()

        private fun placeOf(o: JSONObject): Place? {
            if (!o.has("lat") || !o.has("lng")) return null
            val lat = o.optDouble("lat")
            val lng = o.optDouble("lng")
            if (lat.isNaN() || lng.isNaN()) return null
            return Place(o.optString("name"), o.optString("address"), LatLng(lat, lng))
        }

        /** What to say when several saved places match. Reads at most three names. */
        fun ambiguousPrompt(candidates: List<Place>): String {
            val names = candidates.take(3).joinToString("、") { it.name }
            return "找到${candidates.size}個常用地點：$names。請說「帶我去」加上完整名稱"
        }
    }
}
