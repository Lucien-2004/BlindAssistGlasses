package com.blindassist.app.ask

import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

/**
 * Decides when the next frame may be uploaded. Thread-safe; times are in milliseconds.
 *
 * - At most one upload in flight: frames that arrive meanwhile are dropped, because only the newest
 *   frame matters and queued uploads would make the live view lag further and further behind.
 * - At least [minIntervalMs] between upload starts, so a fast phone camera cannot exceed ~10 FPS.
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
         * The glasses send about 10 FPS (~99 ms apart, with jitter). 90 ms lets every glasses frame
         * through while still capping the phone camera at ~11 FPS.
         */
        const val MIN_INTERVAL_MS = 90L
        const val RETRY_AFTER_FAILURE_MS = 2_000L
    }
}

/**
 * Keeps the AI server's "last frame" fresh (POST /api/videoframe) while a server is configured, so the
 * team's web frontend, which polls GET /api/image, shows a live view. SharedProtocol/API.md in the
 * BlindAssistDevice repo specifies 10 FPS. 問問題 still sends its own frame right before the question.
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
