package com.blindassist.app.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

/** Opens one connection to the glasses. */
fun interface Esp32Connector {
    fun open(): Esp32Connection
}

class Esp32Connection(
    val input: InputStream,
    private val closeable: Closeable,
    /** Phone → glasses direction (speech for the glasses' speaker); null if the link has none. */
    val output: OutputStream? = null,
) : Closeable {
    override fun close() = closeable.close()
}

/**
 * Receives JPEG frames and ultrasonic readings from the ESP32 glasses and reconnects
 * automatically when the link drops.
 */
class Esp32StreamSource(
    private val connector: Esp32Connector,
    private val label: String,
    /** Turn the glasses' frames upright (their camera is mounted on its side, see [orient]). */
    private val upright: Boolean = false,
) : FrameSource {

    @Volatile private var running = false
    @Volatile private var connection: Esp32Connection? = null
    private var thread: Thread? = null

    override fun start(sink: FrameSink) {
        running = true
        thread = Thread({ loop(sink) }, "esp32-reader").apply { start() }
    }

    override fun stop() {
        running = false
        try { connection?.close() } catch (_: IOException) {}
        thread?.interrupt()
        thread = null
    }

    private fun loop(sink: FrameSink) {
        var announcedLoss = false
        while (running) {
            try {
                sink.onStatus("正在連線眼鏡（$label）…")
                connector.open().use { conn ->
                    connection = conn
                    // From now on the app's speech plays on the glasses' speaker.
                    conn.output?.let(GlassesAudio::attach)
                    sink.onStatus("眼鏡已連線（$label）")
                    announcedLoss = false
                    val reader = Esp32PacketReader(conn.input.buffered(64 * 1024))
                    while (running) {
                        val packet = reader.next()
                        when (packet.type) {
                            Esp32Protocol.TYPE_JPEG_LEFT ->
                                BitmapFactory.decodeByteArray(packet.payload, 0, packet.payload.size)
                                    ?.let { if (upright) orient(it) else it }
                                    ?.let(sink::onFrame)
                            Esp32Protocol.TYPE_ULTRASONIC ->
                                sink.onUltrasonic(Esp32Protocol.decodeUltrasonic(packet.payload))
                            Esp32Protocol.TYPE_FALL ->
                                sink.onFall(Esp32Protocol.decodeFall(packet.payload))
                            Esp32Protocol.TYPE_OBSTACLE ->
                                sink.onObstacleAlert(Esp32Protocol.decodeObstacle(packet.payload))
                            Esp32Protocol.TYPE_HEADING ->
                                Esp32Protocol.decodeHeading(packet.payload)?.let {
                                    sink.onHeading(it, Esp32Protocol.directionName(it))
                                }
                            Esp32Protocol.TYPE_MIC -> GlassesAudio.onMicPacket(packet.payload)
                            // TYPE_IMU and unknown types: nothing to do (they keep the link alive).
                        }
                    }
                }
            } catch (e: Exception) {
                if (!running) break
                if (!announcedLoss) {
                    sink.onStatus("眼鏡連線中斷：${e.message ?: "未知錯誤"}，重新連線中")
                    announcedLoss = true
                }
                // Short: the glasses accept a new connection at once, and every second without
                // frames is a second without obstacle warnings.
                try { Thread.sleep(RECONNECT_DELAY_MS) } catch (_: InterruptedException) { break }
            } finally {
                connection?.output?.let(GlassesAudio::detach)
                connection = null
            }
        }
    }

    companion object {
        const val DEFAULT_TCP_PORT = 8888

        /**
         * Fixed orientation for the glasses' camera, which sits on its side: turn 90° clockwise, then
         * mirror left↔right (turning alone left the picture mirrored). Done before YOLO, the screen
         * and the server, so all three see it upright.
         */
        fun orient(frame: Bitmap): Bitmap {
            val m = Matrix().apply {
                postRotate(90f)
                postScale(-1f, 1f)
            }
            val out = Bitmap.createBitmap(frame, 0, 0, frame.width, frame.height, m, true)
            if (out !== frame) frame.recycle()
            return out
        }
        const val RECONNECT_DELAY_MS = 500L

        /**
         * Wi-Fi: the XIAO ESP32S3 runs a TCP server and the phone connects to it.
         * With a blank [host] the glasses are found automatically via their UDP beacon.
         * (The XIAO ESP32S3 has BLE only, no Bluetooth Classic, and BLE is too slow for video.)
         */
        fun wifi(context: Context, host: String): Esp32StreamSource {
            val appContext = context.applicationContext
            val auto = host.isBlank()
            return Esp32StreamSource({
                val target = if (auto) Esp32Discovery.find(appContext)
                else Esp32Discovery.Endpoint(host, DEFAULT_TCP_PORT)
                val socket = Socket()
                try {
                    socket.connect(InetSocketAddress(target.host, target.port), 3000)
                    socket.tcpNoDelay = true
                    socket.soTimeout = 5000 // treat a stalled stream as a dropped link
                } catch (e: IOException) {
                    socket.close()
                    throw e
                }
                Esp32Connection(socket.getInputStream(), socket, socket.getOutputStream())
            }, if (auto) "Wi-Fi 自動" else "Wi-Fi $host", upright = true)
        }
    }
}
