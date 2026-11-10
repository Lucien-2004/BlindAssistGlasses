package com.blindassist.app

import com.blindassist.app.ask.FrameForwarder
import com.blindassist.app.ask.UploadGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

class FrameForwarderTest {

    // --- UploadGate -----------------------------------------------------------------------------

    @Test
    fun defaultIsOneUploadEveryThreeSeconds() {
        assertEquals(3_000L, UploadGate.MIN_INTERVAL_MS)
    }

    @Test
    fun glassesAtTenFpsSendOneFrameEveryThreeSeconds() {
        val gate = UploadGate()
        var sent = 0
        // 10 s of glasses frames, ~99 ms apart; each upload finishes quickly.
        for (i in 0 until 101) {
            val t = i * 99L
            if (gate.tryStart(t)) {
                sent++
                gate.finish(t + 20, success = true)
            }
        }
        assertEquals(4, sent)   // ~0 s, ~3 s, ~6 s, ~9 s
    }

    @Test
    fun framesAreDroppedWhileAnUploadIsInFlight() {
        val gate = UploadGate(minIntervalMs = 100)
        assertTrue(gate.tryStart(0))
        assertFalse(gate.tryStart(500))   // still uploading: drop, don't queue
        gate.finish(600, success = true)
        assertTrue(gate.tryStart(600))
    }

    @Test
    fun waitsAfterAFailureBeforeTryingAgain() {
        val gate = UploadGate(minIntervalMs = 100, retryAfterFailureMs = 2_000)
        assertTrue(gate.tryStart(0))
        gate.finish(4_000, success = false)    // e.g. connect timeout
        assertFalse(gate.tryStart(5_999))
        assertTrue(gate.tryStart(6_000))
    }

    @Test
    fun aFailureNeverShortensTheNormalInterval() {
        val gate = UploadGate(minIntervalMs = 3_000, retryAfterFailureMs = 2_000)
        assertTrue(gate.tryStart(0))
        gate.finish(10, success = false)       // fails fast, e.g. connection refused
        assertFalse(gate.tryStart(2_500))
        assertTrue(gate.tryStart(3_000))
    }

    // --- FrameForwarder -------------------------------------------------------------------------

    private class ManualExecutor : Executor {
        val tasks = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) { tasks.addLast(command) }
        fun runAll() { while (tasks.isNotEmpty()) tasks.removeFirst().run() }
    }

    @Test
    fun uploadsTheEncodedFrameAndOnlyTheNewestWhileBusy() {
        var now = 0L
        val exec = ManualExecutor()
        val uploaded = mutableListOf<String>()
        val fwd = FrameForwarder<String>(
            encode = { it.toByteArray() },
            upload = { uploaded += String(it) },
            executor = exec,
            nowMs = { now },
            gate = UploadGate(minIntervalMs = 100),
        )
        assertTrue(fwd.offer("a"))
        now = 150
        assertFalse(fwd.offer("b"))          // "a" not finished yet → dropped
        exec.runAll()
        now = 300
        assertTrue(fwd.offer("c"))
        exec.runAll()
        assertEquals(listOf("a", "c"), uploaded)
    }

    @Test
    fun failuresAreReportedAndBackOff() {
        var now = 0L
        val exec = ManualExecutor()
        val errors = mutableListOf<Exception>()
        val fwd = FrameForwarder<String>(
            encode = { it.toByteArray() },
            upload = { throw IOException("unreachable") },
            executor = exec,
            nowMs = { now },
            gate = UploadGate(minIntervalMs = 100, retryAfterFailureMs = 2_000),
            onError = { errors += it },
        )
        assertTrue(fwd.offer("a"))
        exec.runAll()
        assertEquals(1, errors.size)
        now = 1_000
        assertFalse(fwd.offer("b"))
        now = 2_000
        assertTrue(fwd.offer("c"))
    }

    @Test
    fun stoppedExecutorDoesNotLeaveTheGateBusy() {
        var now = 0L
        var rejecting = true
        val exec = Executor { if (rejecting) throw RejectedExecutionException() else it.run() }
        val fwd = FrameForwarder<String>(
            encode = { it.toByteArray() },
            upload = {},
            executor = exec,
            nowMs = { now },
            gate = UploadGate(minIntervalMs = 100, retryAfterFailureMs = 2_000),
        )
        assertFalse(fwd.offer("a"))
        rejecting = false
        now = 2_000
        assertTrue(fwd.offer("b"))
    }
}
