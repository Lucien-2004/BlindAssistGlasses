package com.blindassist.app.guide

import android.graphics.Bitmap
import android.os.SystemClock
import com.blindassist.app.camera.FrameSink
import com.blindassist.app.detect.Detection
import com.blindassist.app.detect.YoloDetector
import com.blindassist.app.speech.Speaker
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 功能一 obstacle thread: frame → YOLO → distance fusion → spoken warning.
 * Frames arrive faster than inference, so only the newest pending frame is processed.
 */
class ObstacleMonitor(
    private val detector: YoloDetector?,
    private val speaker: Speaker,
    private val listener: Listener,
) : FrameSink {

    interface Listener {
        /** Called on the worker thread. [frame] is the processed image. */
        fun onResult(frame: Bitmap, detections: List<Detection>, obstacles: List<Obstacle>, inferenceMs: Long)
        fun onStatus(message: String)
        /** An urgent warning came up while [voiceMuted] was on; signal it without speaking. */
        fun onUrgentWhileMuted() {}
    }

    private val fuser = ObstacleFuser()
    private val announcer = ObstacleAnnouncer()
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "obstacle-monitor") }
    private val pending = AtomicReference<Bitmap?>()
    private val busy = AtomicBoolean(false)

    @Volatile private var ultrasonic: IntArray? = null
    @Volatile private var ultrasonicAt = 0L
    @Volatile private var lastFrameAt = 0L
    @Volatile private var lastLowLightWarning = 0L
    @Volatile var lastObstacles: List<Obstacle> = emptyList()
        private set
    private val recent = RecentObstacles()

    /** Warnings stay quiet while this is true (e.g. while the user is speaking a command). */
    @Volatile var paused = false

    /**
     * While true (e.g. waiting for the AI's answer) only urgent warnings (closer than 1 m) are
     * spoken, so the user is not talked over but still hears 「請停下」.
     */
    @Volatile var urgentOnly = false

    /**
     * While true (the AI's spoken answer is playing) no warning is spoken at all, so the answer is
     * never talked over; an urgent one goes to [Listener.onUrgentWhileMuted] (a vibration) instead.
     */
    @Volatile var voiceMuted = false

    /**
     * True once the glasses themselves send obstacle alerts (esp32-cam firmware, 「前方有障礙物，請小心」
     * every ≥ 3 s). Sonar-only warnings from here are then left out so the same obstacle is not
     * announced twice; obstacles the camera recognised (e.g. 「前方1.2公尺有椅子」) are still spoken.
     */
    @Volatile var glassesWarnSonar = false

    override fun onFrame(frame: Bitmap) {
        pending.set(frame)
        schedule()
    }

    override fun onUltrasonic(distancesCm: IntArray) {
        ultrasonic = distancesCm
        ultrasonicAt = now()
        // In the dark / without camera frames the sonar alone still has to warn.
        if (now() - lastFrameAt > 1000) worker.execute { evaluate(emptyList(), lowLight = true) }
    }

    override fun onStatus(message: String) = listener.onStatus(message)

    /** Uses the last moment, not only the newest frame, because detections flicker between frames. */
    fun describeScene(): String = ObstacleAnnouncer.describe(recent.forDescription(now()))

    fun shutdown() {
        worker.shutdownNow()
        // Let an in-flight inference finish before the caller closes the detector.
        worker.awaitTermination(1, java.util.concurrent.TimeUnit.SECONDS)
    }

    private fun schedule() {
        if (busy.compareAndSet(false, true)) worker.execute(::drain)
    }

    private fun drain() {
        try {
            while (true) {
                val frame = pending.getAndSet(null) ?: break
                process(frame)
            }
        } catch (e: Exception) {
            listener.onStatus("辨識錯誤：${e.message}")
        } finally {
            busy.set(false)
            if (pending.get() != null) schedule()
        }
    }

    private fun process(frame: Bitmap) {
        lastFrameAt = now()
        val start = now()
        val detections = detector?.detect(frame).orEmpty()
        val elapsed = now() - start

        val lowLight = (detector?.lastMeanLuma ?: 1f) < LOW_LIGHT_LUMA
        if (lowLight && now() - lastLowLightWarning > 60_000) {
            lastLowLightWarning = now()
            speaker.speak("環境昏暗，影像辨識可能不準確", Speaker.Priority.NORMAL)
        }

        val obstacles = evaluate(detections, lowLight)
        listener.onResult(frame, detections, obstacles, elapsed)
    }

    private fun evaluate(detections: List<Detection>, lowLight: Boolean): List<Obstacle> {
        val sonar = ultrasonic?.takeIf { now() - ultrasonicAt < 1500 }
        val obstacles = fuser.fuse(detections, sonar, lowLight)
        lastObstacles = obstacles
        recent.update(obstacles, now())
        if (!paused) {
            val toAnnounce = if (glassesWarnSonar) obstacles.filter { it.box != null } else obstacles
            announcer.evaluate(toAnnounce, now())?.let {
                if (voiceMuted) {
                    if (it.urgent) listener.onUrgentWhileMuted()
                } else if (it.urgent) speaker.speak(it.text, Speaker.Priority.URGENT)
                else if (!urgentOnly) speaker.speak(it.text, Speaker.Priority.LOW)
            }
        }
        return obstacles
    }

    private fun now() = SystemClock.elapsedRealtime()

    companion object {
        private const val LOW_LIGHT_LUMA = 0.12f
    }
}
