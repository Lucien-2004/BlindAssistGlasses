package com.blindassist.app.ask

import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.Locale

/**
 * Talks to the server in the BlindAssistDevice repo (unified_server.py, port 8787; the older
 * AiServer/test.py on 8765 still works if the port is typed), using its existing API unchanged:
 *   POST /api/videoframe  image/jpeg → {"status": true}   (stores the "last frame")
 *   POST /api/recognize   audio/wav  → audio/wav           (Whisper → Gemma on last frame → Piper)
 *     with Accept: application/x-ndjson the server streams one WAV per sentence instead (see [askStreaming])
 *   POST /api/location    JSON       → {"status": true}   (phone GPS + the glasses' compass heading)
 *   POST /api/telemetry   JSON       → {"status": true}   (position + the glasses' heading; the map arrow)
 *   POST /api/caution     JSON       → (any 2xx)          (the glasses saw a fall; see [cautionJson])
 *
 * Blocking; call from a background thread. Every failure becomes an [AiServerException] whose
 * [AiServerException.userMessage] can be spoken to the user as is.
 */
class AiServerClient(
    baseUrl: String,
    private val connectTimeoutMs: Int = 4000,
    // The first question after the server starts also loads Whisper and Gemma, which can be slow.
    private val readTimeoutMs: Int = 90_000,
) {
    val baseUrl: String = normalizeBaseUrl(baseUrl)

    @Volatile private var active: HttpURLConnection? = null
    @Volatile private var cancelled = false

    /** Aborts a request in progress from another thread; the waiting call fails right away. */
    fun cancel() {
        cancelled = true
        active?.disconnect()
    }

    class AiServerException(val userMessage: String, val detail: String, cause: Throwable? = null) :
        IOException("$userMessage ($detail)", cause)

    fun sendFrame(jpeg: ByteArray) {
        post("/api/videoframe", "image/jpeg", jpeg)
    }

    /**
     * Same as [sendFrame], for the live view (up to 30 a second). HttpURLConnection sends the headers
     * and the body as separate packets, and with Nagle's algorithm plus the server's delayed ACK
     * every upload then stalls ~40 ms (measured: 44 ms each vs. <1 ms server time), capping the
     * live view near 15 FPS. Here the request goes out in one write with TCP_NODELAY.
     * Plain http only; anything else falls back to [sendFrame].
     */
    fun sendLiveFrame(jpeg: ByteArray) {
        val url = try { URL("$baseUrl/api/videoframe") } catch (e: Exception) {
            throw AiServerException(MSG_BAD_URL, "bad url $baseUrl", e)
        }
        if (!url.protocol.equals("http", ignoreCase = true)) return sendFrame(jpeg)
        val port = if (url.port == -1) 80 else url.port
        val head = ("POST ${url.path} HTTP/1.1\r\n" +
            "Host: ${url.host}:$port\r\n" +
            "Content-Type: image/jpeg\r\n" +
            "Content-Length: ${jpeg.size}\r\n" +
            "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII)
        try {
            Socket().use { socket ->
                socket.tcpNoDelay = true
                socket.soTimeout = readTimeoutMs
                socket.connect(InetSocketAddress(url.host, port), connectTimeoutMs)
                val out = socket.getOutputStream()
                out.write(head + jpeg)
                out.flush()
                val response = socket.getInputStream().readBytes()   // server closes when done
                val statusLine = String(response, Charsets.ISO_8859_1).substringBefore("\r\n")
                val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull()
                    ?: throw AiServerException(MSG_FAILED, "bad response: $statusLine")
                if (code !in 200..299) {
                    val body = String(response, Charsets.UTF_8).substringAfter("\r\n\r\n", "")
                    throw AiServerException(messageForStatus(code, body), "HTTP $code /api/videoframe: $body")
                }
            }
        } catch (e: AiServerException) {
            throw e
        } catch (e: IOException) {
            throw AiServerException(MSG_UNREACHABLE, "live frame: ${e.message}", e)
        }
    }

    /**
     * Reports the phone's GPS position for the family dashboard: POST /api/location in the
     * BlindAssistDevice unified server (the glasses have no GPS, so the phone sends it).
     */
    fun sendLocation(latitude: Double, longitude: Double) {
        sendLocationJson(locationJson(latitude, longitude).toByteArray())
    }

    /** Same as [sendLocation], with a body already built by [locationJson]. */
    fun sendLocationJson(body: ByteArray) {
        post("/api/location", "application/json", body)
    }

    /**
     * Position plus the glasses' compass heading: POST /api/telemetry. The server stores it as the
     * latest location (the dashboard's map arrow turns with `heading`); body from [telemetryJson].
     */
    fun sendTelemetryJson(body: ByteArray) {
        post("/api/telemetry", "application/json", body)
    }

    /** Tells the server the user may have fallen: POST /api/caution with a body from [cautionJson]. */
    /** Returns the server's reply (for the log), so a wrong route that still answers 2xx shows up. */
    fun sendCaution(body: ByteArray): String =
        post("/api/caution", "application/json", body).toString(Charsets.UTF_8).take(300)

    /** Sends the recorded question; returns the spoken answer as WAV bytes. */
    fun ask(wav: ByteArray): ByteArray {
        val answer = post("/api/recognize", "audio/wav", wav)
        if (answer.isEmpty()) throw AiServerException(MSG_FAILED, "empty answer")
        return answer
    }

    /**
     * Sends the recorded question and hands back the spoken answer one sentence at a time, as soon
     * as the server has each one, so the user hears the start of the answer while Gemma is still
     * writing the rest (SharedProtocol/API.md, `Accept: application/x-ndjson`).
     *
     * [onSentence] runs on the calling (background) thread, once per sentence, in order. A server
     * without streaming answers with one plain WAV, which arrives as a single sentence.
     * Returns how many sentences arrived. Throws [AiServerException] if none did.
     */
    fun askStreaming(wav: ByteArray, onSentence: (Sentence) -> Unit): Int {
        var count = 0
        post("/api/recognize", "audio/wav", wav, accept = STREAM_ACCEPT) { contentType, input ->
            if (!contentType.startsWith(STREAM_CONTENT_TYPE)) {
                val whole = input.readBytes()
                if (whole.isEmpty()) throw AiServerException(MSG_FAILED, "empty answer")
                count = 1
                onSentence(Sentence(1, "", whole))
                return@post
            }
            val reader = BufferedReader(InputStreamReader(input, Charsets.UTF_8))
            while (true) {
                val line = reader.readLine() ?: break
                when (val event = parseStreamEvent(line)) {
                    null -> continue
                    is StreamEvent.Audio -> {
                        count++
                        onSentence(event.sentence)
                    }
                    is StreamEvent.Done -> break
                    is StreamEvent.Error -> {
                        // Sentences already played stay played; with none, it is a plain failure.
                        if (count == 0) throw AiServerException(MSG_FAILED, "stream error: ${event.message}")
                        break
                    }
                }
            }
        }
        if (count == 0) throw AiServerException(MSG_FAILED, "stream ended without audio")
        return count
    }

    class Sentence(val index: Int, val text: String, val wav: ByteArray)

    sealed class StreamEvent {
        class Audio(val sentence: Sentence) : StreamEvent()
        object Done : StreamEvent()
        class Error(val message: String) : StreamEvent()
    }

    private fun post(path: String, contentType: String, body: ByteArray): ByteArray {
        var result = ByteArray(0)
        post(path, contentType, body, accept = null) { _, input -> result = input.readBytes() }
        return result
    }

    private fun post(
        path: String,
        contentType: String,
        body: ByteArray,
        accept: String?,
        readBody: (contentType: String, input: java.io.InputStream) -> Unit,
    ) {
        if (baseUrl.isEmpty()) throw AiServerException(MSG_NO_URL, "no server url")
        if (cancelled) throw AiServerException(MSG_FAILED, "cancelled")
        var connected = false
        val conn = try {
            URL(baseUrl + path).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            throw AiServerException(MSG_BAD_URL, "bad url $baseUrl", e)
        }
        active = conn
        try {
            if (cancelled) throw AiServerException(MSG_FAILED, "cancelled")
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.setRequestProperty("Content-Type", contentType)
            if (accept != null) conn.setRequestProperty("Accept", accept)
            conn.setFixedLengthStreamingMode(body.size)
            conn.connect()
            connected = true
            // cancel() may have run before the connection existed, when disconnect() does nothing.
            if (cancelled) throw AiServerException(MSG_FAILED, "cancelled")
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val error = conn.errorStream?.use { it.readBytes() }?.toString(Charsets.UTF_8).orEmpty()
                throw AiServerException(messageForStatus(code, error), "HTTP $code $path: $error")
            }
            val responseType = conn.contentType.orEmpty().lowercase(Locale.ROOT)
            conn.inputStream.use { readBody(responseType, it) }
        } catch (e: AiServerException) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw AiServerException(if (connected) MSG_SLOW else MSG_UNREACHABLE, "timeout $path", e)
        } catch (e: ConnectException) {
            throw AiServerException(MSG_UNREACHABLE, "connect $path", e)
        } catch (e: NoRouteToHostException) {
            throw AiServerException(MSG_UNREACHABLE, "no route $path", e)
        } catch (e: UnknownHostException) {
            throw AiServerException(MSG_UNREACHABLE, "unknown host $path", e)
        } catch (e: IOException) {
            throw AiServerException(if (connected) MSG_FAILED else MSG_UNREACHABLE, "io $path: ${e.message}", e)
        } finally {
            active = null
            conn.disconnect()
        }
    }

    companion object {
        const val DEFAULT_PORT = 8787
        const val STREAM_CONTENT_TYPE = "application/x-ndjson"
        const val STREAM_ACCEPT = "application/x-ndjson, audio/wav"

        const val MSG_NO_URL = "還沒設定 AI 伺服器，請長按問問題設定"
        const val MSG_BAD_URL = "AI 伺服器位址格式不對"
        const val MSG_UNREACHABLE = "連不上 AI 伺服器，請確認筆電和手機在同一個網路"
        const val MSG_SLOW = "AI 伺服器回應太久，請再試一次"
        const val MSG_NO_FRAME = "AI 伺服器沒有收到畫面，請再試一次"
        const val MSG_REJECTED = "AI 伺服器不接受這個格式"
        const val MSG_FAILED = "AI 伺服器處理失敗，請再試一次"

        /**
         * "192.168.43.20" → "http://192.168.43.20:8787"; a scheme or port typed by the user is kept.
         * Blank stays blank (= not configured).
         */
        fun normalizeBaseUrl(input: String): String {
            var s = input.trim().trimEnd('/')
            if (s.isEmpty()) return ""
            val hasScheme = s.startsWith("http://", ignoreCase = true) || s.startsWith("https://", ignoreCase = true)
            if (!hasScheme) {
                val hostPart = s.substringBefore('/')
                if (!hostPart.contains(':')) s = s.replaceFirst(hostPart, "$hostPart:$DEFAULT_PORT")
                s = "http://$s"
            }
            return s
        }

        /**
         * Body for POST /api/location; field names follow the unified server's SharedProtocol/API.md.
         * [headingDeg] is the glasses' (ESP32) compass, never the phone's; left out when unknown.
         */
        fun locationJson(latitude: Double, longitude: Double, headingDeg: Float? = null): String {
            val base = String.format(Locale.US, "{\"latitude\":%.7f,\"longitude\":%.7f", latitude, longitude)
            val heading = headingDeg?.let {
                String.format(
                    Locale.US,
                    ",\"heading\":%.1f,\"direction\":\"%s\",\"headingSource\":\"esp32\"",
                    it,
                    com.blindassist.app.camera.Esp32Protocol.directionName(it),
                )
            }.orEmpty()
            return "$base$heading,\"source\":\"android-app\"}"
        }

        /**
         * Body for POST /api/telemetry (Backend/places_server.py): address, heading [0, 360) and
         * battery 0–100 are all required there; the server works out the 8-way direction itself.
         * [headingDeg] is the glasses' (ESP32) compass, never the phone's.
         */
        fun telemetryJson(
            latitude: Double,
            longitude: Double,
            address: String,
            headingDeg: Float,
            batteryPercent: Int,
        ): String {
            val heading = ((headingDeg % 360f) + 360f) % 360f
            val safeHeading = if (heading >= 360f) 0f else heading
            val addr = address.trim().ifEmpty { String.format(Locale.US, "%.6f, %.6f", latitude, longitude) }
            return String.format(
                Locale.US,
                "{\"latitude\":%.7f,\"longitude\":%.7f,\"address\":%s,\"heading\":%.1f," +
                    "\"battery\":%d,\"source\":\"android-app\"}",
                latitude, longitude, jsonQuote(addr.take(500)), safeHeading, batteryPercent.coerceIn(0, 100),
            )
        }

        /** A JSON string literal for [s]. */
        fun jsonQuote(s: String): String {
            val out = StringBuilder("\"")
            for (c in s) {
                when {
                    c == '"' -> out.append("\\\"")
                    c == '\\' -> out.append("\\\\")
                    c == '\n' -> out.append("\\n")
                    c == '\r' -> out.append("\\r")
                    c == '\t' -> out.append("\\t")
                    c < ' ' -> out.append(String.format(Locale.US, "\\u%04x", c.code))
                    else -> out.append(c)
                }
            }
            return out.append('"').toString()
        }

        /**
         * Body for POST /api/caution when the glasses report a fall, e.g.
         * `{"event":"fall","message":"使用者可能跌倒","sizeG":0.85,"time":1763000000000,
         *   "latitude":24.9907820,"longitude":121.3465250,"heading":92.0,"direction":"東",
         *   "source":"android-app","sensor":"esp32"}`.
         * Position and heading are null when not known yet.
         */
        fun cautionJson(
            sizeG: Float,
            timeMs: Long,
            latitude: Double?,
            longitude: Double?,
            headingDeg: Float?,
        ): String {
            val lat = latitude?.let { String.format(Locale.US, "%.7f", it) } ?: "null"
            val lng = longitude?.let { String.format(Locale.US, "%.7f", it) } ?: "null"
            val heading = headingDeg?.let { String.format(Locale.US, "%.1f", it) } ?: "null"
            val direction = headingDeg?.let {
                "\"" + com.blindassist.app.camera.Esp32Protocol.directionName(it) + "\""
            } ?: "null"
            return String.format(
                Locale.US,
                "{\"event\":\"fall\",\"message\":\"使用者可能跌倒\",\"sizeG\":%.2f,\"time\":%d," +
                    "\"latitude\":%s,\"longitude\":%s,\"heading\":%s,\"direction\":%s," +
                    "\"source\":\"android-app\",\"sensor\":\"esp32\"}",
                sizeG, timeMs, lat, lng, heading, direction,
            )
        }

        /**
         * One line of the streamed answer, e.g.
         * `{"type":"audio","index":1,"text":"前方有椅子。","contentType":"audio/wav","audio":"UklGR..."}`,
         * `{"type":"done","sentenceCount":3}` or `{"type":"error","error":"..."}`.
         * Returns null for blank or unknown lines, which are skipped.
         */
        fun parseStreamEvent(line: String): StreamEvent? {
            if (line.isBlank()) return null
            return when (jsonString(line, "type")) {
                "audio" -> {
                    val audio = jsonString(line, "audio") ?: return null
                    val wav = try { java.util.Base64.getDecoder().decode(audio) } catch (e: IllegalArgumentException) {
                        return null
                    }
                    if (wav.isEmpty()) return null
                    val index = Regex("\"index\"\\s*:\\s*(\\d+)").find(line)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    StreamEvent.Audio(Sentence(index, jsonString(line, "text").orEmpty(), wav))
                }
                "done" -> StreamEvent.Done
                "error" -> StreamEvent.Error(jsonString(line, "error").orEmpty())
                else -> null
            }
        }

        /**
         * The string value of a top-level key in a flat JSON object, with escapes undone. Small on
         * purpose: org.json is not available in plain unit tests, and the events are one level deep.
         */
        internal fun jsonString(json: String, key: String): String? {
            val start = Regex("\"" + Regex.escape(key) + "\"\\s*:\\s*\"").find(json) ?: return null
            val out = StringBuilder()
            var i = start.range.last + 1
            while (i < json.length) {
                val c = json[i]
                when {
                    c == '"' -> return out.toString()
                    c == '\\' && i + 1 < json.length -> {
                        val n = json[i + 1]
                        when (n) {
                            'n' -> out.append('\n')
                            't' -> out.append('\t')
                            'r' -> out.append('\r')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'u' -> {
                                if (i + 5 >= json.length) return null
                                out.append(json.substring(i + 2, i + 6).toInt(16).toChar())
                                i += 4
                            }
                            else -> out.append(n)
                        }
                        i += 2
                        continue
                    }
                    else -> out.append(c)
                }
                i++
            }
            return null
        }

        /** Maps the server's error responses (see AiServer/test.py) to something worth saying aloud. */
        fun messageForStatus(code: Int, body: String): String = when {
            code == 404 && body.contains("last image", ignoreCase = true) -> MSG_NO_FRAME
            code == 400 -> MSG_REJECTED
            else -> MSG_FAILED
        }
    }
}
