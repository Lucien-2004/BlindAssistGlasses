package com.blindassist.app.camera

import android.content.Context
import android.net.wifi.WifiManager
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

/**
 * Finds the glasses on the local network. The XIAO ESP32S3 joins the phone's hotspot (or a
 * shared router) with an IP nobody knows in advance, so it announces itself once a second with
 * a UDP datagram "CLEARPATH <tcpPort>" on [BEACON_PORT]; the sender address is the glasses' IP.
 */
object Esp32Discovery {
    const val BEACON_PORT = 8889
    private const val PREFIX = "CLEARPATH"

    data class Endpoint(val host: String, val port: Int)

    /** Parses a beacon payload; returns the advertised TCP port or null if it is not ours. */
    fun parseBeacon(text: String): Int? {
        val parts = text.trim().split(' ')
        if (parts.size != 2 || parts[0] != PREFIX) return null
        return parts[1].toIntOrNull()?.takeIf { it in 1..65535 }
    }

    /** Blocks up to [timeoutMs] waiting for a beacon. */
    fun find(context: Context, timeoutMs: Int = 4000): Endpoint {
        // Some phones drop broadcast packets unless a multicast lock is held.
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        val lock = wifi?.createMulticastLock("clearpath-discovery")?.apply {
            setReferenceCounted(false)
            acquire()
        }
        try {
            DatagramSocket(null).use { socket ->
                socket.reuseAddress = true
                socket.broadcast = true
                socket.bind(InetSocketAddress(BEACON_PORT))
                socket.soTimeout = timeoutMs
                val buf = ByteArray(64)
                val deadline = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < deadline) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        break
                    }
                    val port = parseBeacon(String(packet.data, 0, packet.length, Charsets.US_ASCII)) ?: continue
                    return Endpoint(packet.address.hostAddress ?: continue, port)
                }
            }
        } finally {
            lock?.release()
        }
        throw IOException("找不到眼鏡，請確認眼鏡已開機並連上手機熱點")
    }
}
