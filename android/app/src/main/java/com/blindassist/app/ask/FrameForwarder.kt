package com.blindassist.app.ask

import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

/**
 * Decides when the next frame may be uploaded. Thread-safe; times are in milliseconds.
 *
 * - At most one upload in flight: frames that arrive meanwhile are dropped, because only the newest
 *   frame matters and queued uploads would make the live view lag further and further behind.
 * - At least [minIntervalMs] between upload starts.
 * - After a failure, wait [retryAfterFailureMs] so an unreachable server is not hammered.
 */
class UploadGate(
    val minIntervalMs: Long = MIN_INTERVAL_MS,
    val retryAfterFailureMs: Long = RETRY_AFTER_FAILURE_MS,
) {
    private var busy = false
    private var nextAllowedAt = Long.MIN_VALUE

    /** True if an upload may start now; the caller must then call [finish] exactly once. */
    @Synchronized
    fun tryStart(nowMs: Long): Boolean {
        if (busy || nowMs < nextAllowedAt) return false
        busy = true
        nextAllowedAt = nowMs + minIntervalMs
        return true
    }

    @Synchronized
    fun finish(nowMs: Long, success: Boolean) {
        busy = false
        if (!success) nextAllowedAt = maxOf(nextAllowedAt, nowMs + retryAfterFailureMs)
    }

    companion object {
        /**
         * Up to 30 frames per second (team decision, 2026-11-10), matching the dashboard's 30 FPS
         * polling. The glasses only produce ~10 FPS, so with them every frame goes through; the
         * phone camera is capped near 30. 30 ms, not 33: a 30 FPS camera delivers frames ~33 ms
         * apart with jitter, and a 33 ms gate would drop every other one.
         * Being busy with the previous upload still drops frames.
         */
        const val MIN_INTERVAL_MS = 30L
        const val RETRY_AFTER_FAILURE_MS = 2_000L
    }
}

/**
 * Keeps the AI server's "last frame" fresh (POST /api/videoframe) while a server is configured, so the
 * team's web frontend, which polls GET /api/image, shows a live view (at most one frame every
 * [UploadGate.MIN_INTERVAL_MS]). 問問題 still sends its own frame right before the question.
 * Generic, so the same rules also drive the location upload.
 *
 * Silent by design: it runs in the background without the user asking, so failures are only reported
 * to [onError] (logged), never spoken.
 */
class FrameForwarder<F>(
    private val encode: (F) -> ByteArray,
    private val upload: (ByteArray) -> Unit,
    private val executor: Executor,
    private val nowMs: () -> Long,
    private val gate: UploadGate = UploadGate(),
    private val onError: (Exception) -> Unit = {},
) {
    /** Offers the newest frame; returns true if it was accepted for upload. Safe from any thread. */
    fun offer(frame: F): Boolean {
        if (!gate.tryStart(nowMs())) return false
        try {
            executor.execute {
                var ok = false
                try {
                    upload(encode(frame))
                    ok = true
                } catch (e: Exception) {
                    onError(e)
                } finally {
                    gate.finish(nowMs(), ok)
                }
            }
        } catch (e: RejectedExecutionException) {
            // Stopped while a frame was arriving.
            gate.finish(nowMs(), false)
            return false
        }
        return true
    }
}
