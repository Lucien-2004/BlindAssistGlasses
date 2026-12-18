package com.blindassist.app.camera

import android.os.SystemClock
import android.util.Log
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Sends the app's speech to the glasses' speaker (XIAO + MAX98357A) over the glasses' TCP link,
 * and receives the glasses' built-in microphone ([micStart] / [micRead] / [micStop]).
 * While no glasses are connected, [connected] is false and callers use the phone instead.
 *
 * Audio is PCM 16-bit mono at [Esp32Protocol.AUDIO_SAMPLE_RATE] in [Esp32Protocol.TYPE_AUDIO]
 * packets; the glasses buffer it and play clips back to back. Network writes happen on a
 * background thread, so every method is safe to call from any thread.
 */
object GlassesAudio {
    private const val TAG = "ClearPath"
    private const val CHUNK_BYTES = 4096          // 128 ms per packet
    /** Wi-Fi + buffering delay before the glasses start a clip. */
    private const val LATENCY_MS = 150L

    private val writer = Executors.newSingleThreadExecutor { Thread(it, "glasses-audio") }
    @Volatile private var out: OutputStream? = null
    /** Bumped by [stop]: chunks queued before it are not sent. */
    private val generation = AtomicInteger()
    /** elapsedRealtime when everything sent so far will have finished playing. */
    @Volatile private var playingUntil = 0L

    val connected: Boolean get() = out != null

    /** True while the glasses are (probably) still playing something. */
    val busy: Boolean get() = connected && SystemClock.elapsedRealtime() < playingUntil

    fun attach(stream: OutputStream) {
        out = stream
        playingUntil = 0L
    }

    fun detach(stream: OutputStream) {
        if (out === stream) out = null
    }

    /**
     * Queues [pcm] (16-bit LE mono, 16 kHz) after whatever is playing. Returns how many ms from
     * now until this clip has finished on the glasses, or -1 if no glasses are connected.
     */
    fun play(pcm: ByteArray): Long {
        val stream = out ?: return -1
        val now = SystemClock.elapsedRealtime()
        val durationMs = pcm.size / 2 * 1000L / Esp32Protocol.AUDIO_SAMPLE_RATE
        val start = maxOf(now + LATENCY_MS, playingUntil)
        playingUntil = start + durationMs
        val gen = generation.get()
        writer.execute {
            var off = 0
            while (off < pcm.size) {
                if (gen != generation.get()) return@execute   // stopped meanwhile
                val n = minOf(CHUNK_BYTES, pcm.size - off)
                if (!write(stream, Esp32Protocol.encode(Esp32Protocol.TYPE_AUDIO, pcm, off, n))) return@execute
                off += n
            }
        }
        return playingUntil - now
    }

    /** A short beep on the glasses (tells the user when to start talking). Returns ms until it ends. */
    fun beep(ms: Int = 150, hz: Int = 1000): Long {
        val rate = Esp32Protocol.AUDIO_SAMPLE_RATE
        val n = rate * ms / 1000
        val pcm = ByteArray(n * 2)
        for (i in 0 until n) {
            val v = (8000 * kotlin.math.sin(2 * Math.PI * hz * i / rate)).toInt()
            pcm[2 * i] = v.toByte(); pcm[2 * i + 1] = (v shr 8).toByte()
        }
        return play(pcm)
    }

    // ---- Microphone (glasses → phone) ----------------------------------------------------------

    private val micQueue = LinkedBlockingQueue<ByteArray>()
    @Volatile private var micOn = false

    /** Asks the glasses to start sending microphone audio. False if no glasses are connected. */
    fun micStart(): Boolean {
        val stream = out ?: return false
        micQueue.clear()
        micOn = true
        writer.execute { write(stream, Esp32Protocol.encode(Esp32Protocol.TYPE_MIC_START, ByteArray(0))) }
        return true
    }

    fun micStop() {
        micOn = false
        val stream = out ?: return
        writer.execute { write(stream, Esp32Protocol.encode(Esp32Protocol.TYPE_MIC_STOP, ByteArray(0))) }
    }

    /** Called by the glasses' reader thread for every [Esp32Protocol.TYPE_MIC] packet. */
    fun onMicPacket(pcm: ByteArray) {
        if (micOn) micQueue.offer(pcm)
    }

    /** Next block of microphone PCM (16-bit LE mono 16 kHz), or null if none came within [timeoutMs]. */
    fun micRead(timeoutMs: Long): ByteArray? = micQueue.poll(timeoutMs, TimeUnit.MILLISECONDS)

    /** Silences the glasses at once and drops everything not yet played. */
    fun stop() {
        val stream = out ?: return
        generation.incrementAndGet()
        playingUntil = 0L
        writer.execute { write(stream, Esp32Protocol.encode(Esp32Protocol.TYPE_AUDIO_STOP, ByteArray(0))) }
    }

    private fun write(stream: OutputStream, bytes: ByteArray): Boolean = try {
        stream.write(bytes)
        stream.flush()
        true
    } catch (e: IOException) {
        // The reader thread notices the broken link and reconnects; nothing to do here.
        Log.w(TAG, "Could not send audio to the glasses: ${e.message}")
        false
    }
}
