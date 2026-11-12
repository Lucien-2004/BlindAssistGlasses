package com.blindassist.app.alert

import android.content.Context
import android.net.wifi.WifiManager
import android.os.SystemClock
import android.util.Log
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

/**
 * Listens for fall alerts from the glasses on UDP [FallAlert.PORT] while the app is open, and
 * answers the glasses' HELLO pings with ACK so they know the app is there (they detect falls only
 * then). [onFall] runs on the receiver's own thread, once per fall (copies are filtered out).
 * start() and stop() are called from the main thread.
 */
class FallAlertReceiver(context: Context, private val onFall: (sizeG: Float) -> Unit) {
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    @Volatile private var thread: Thread? = null
    @Volatile private var socket: DatagramSocket? = null

    fun start() {
        if (thread != null) return
        val t = Thread({ run() }, "fall-alert")
        t.isDaemon = true
        thread = t
        t.start()
    }

    fun stop() {
        val t = thread ?: return
        thread = null
        socket?.close()   // unblocks receive()
        t.interrupt()
    }

    private fun run() {
        val me = Thread.currentThread()
        // Some phones drop broadcast datagrams unless a multicast lock is held.
        val lock = wifi?.createMulticastLock("clearpath-fall-alert")?.apply {
            setReferenceCounted(false)
            try { acquire() } catch (e: RuntimeException) { Log.w(TAG, "No multicast lock", e) }
        }
        val filter = FallAlertFilter()
        try {
            while (thread === me) {
                try {
                    DatagramSocket(null).use { s ->
                        socket = s
                        s.reuseAddress = true
                        s.broadcast = true
                        s.soTimeout = 1_000   // wake up regularly to notice stop()
                        s.bind(InetSocketAddress(FallAlert.PORT))
                        Log.i(TAG, "Listening for fall alerts on UDP ${FallAlert.PORT}")
                        val buf = ByteArray(64)
                        while (thread === me) {
                            val packet = DatagramPacket(buf, buf.size)
                            try {
                                s.receive(packet)
                            } catch (_: SocketTimeoutException) {
                                continue
                            }
                            val text = String(packet.data, 0, packet.length, Charsets.US_ASCII)
                            if (FallAlert.isHello(text)) {
                                val ack = FallAlert.ACK.toByteArray(Charsets.US_ASCII)
                                try {
                                    s.send(DatagramPacket(ack, ack.size, packet.socketAddress))
                                } catch (e: IOException) {
                                    Log.d(TAG, "Could not answer the glasses' HELLO: ${e.message}")
                                }
                                continue
                            }
                            if (filter.accept(text, SystemClock.elapsedRealtime())) {
                                Log.i(TAG, "Fall alert from ${packet.address?.hostAddress}: $text")
                                onFall(FallAlert.parse(text) ?: 0f)
                            }
                        }
                    }
                } catch (e: IOException) {
                    if (thread !== me) break   // closed by stop()
                    // Port busy or network changing: try again shortly instead of giving up.
                    Log.w(TAG, "Fall alert socket failed, retrying", e)
                    try { Thread.sleep(2_000) } catch (_: InterruptedException) { break }
                } finally {
                    socket = null
                }
            }
        } finally {
            try { lock?.release() } catch (_: RuntimeException) {}
        }
    }

    private companion object {
        const val TAG = "ClearPath"
    }
}
