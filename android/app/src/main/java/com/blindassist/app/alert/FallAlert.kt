package com.blindassist.app.alert

/**
 * Fall alerts from the glasses. When the MPU6050 on the glasses sees a sudden change, the glasses
 * send a UDP datagram "FALL" (optionally followed by the size of the change in g, e.g. "FALL 0.85")
 * to the phone on [PORT]. They send each alert to several addresses (the phone as hotspot, the
 * subnet broadcast and 255.255.255.255) so it gets through on any network, so the same fall
 * usually arrives two or three times within a few milliseconds.
 *
 * The glasses only run fall detection while the app is listening: once a second they send
 * [HELLO] to the phone on the same port and the app answers [ACK] to the sender.
 */
object FallAlert {
    const val PORT = 8890
    const val HELLO = "HELLO"
    const val ACK = "ACK"
    private const val PREFIX = "FALL"

    /** True for the glasses' "are you there?" ping. */
    fun isHello(text: String): Boolean = text.trim() == HELLO

    /** Returns the size of the change in g (0 if not given), or null if [text] is not a fall alert. */
    fun parse(text: String): Float? {
        val parts = text.trim().split(Regex("\\s+"))
        if (parts.isEmpty() || parts[0] != PREFIX || parts.size > 2) return null
        if (parts.size == 1) return 0f
        return parts[1].toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f }
    }
}

/**
 * Lets one alert through per fall: the copies of the same alert (and any other alert) arriving
 * within [minGapMs] of the last accepted one are dropped. Not thread-safe; use from one thread.
 */
class FallAlertFilter(private val minGapMs: Long = 1_500) {
    private var lastAccepted = Long.MIN_VALUE

    /** True if [text] is a fall alert that should be announced now. */
    fun accept(text: String, nowMs: Long): Boolean {
        FallAlert.parse(text) ?: return false
        if (lastAccepted != Long.MIN_VALUE && nowMs - lastAccepted < minGapMs) return false
        lastAccepted = nowMs
        return true
    }
}
