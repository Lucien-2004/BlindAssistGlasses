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
    fun everyGlassesFrameGoesThroughAtTenFps() {
        val gate = UploadGate()
        var sent = 0
        // 10.1 FPS ≈ 99 ms apart; each upload finishes well before the next frame.
        for (i in 0 until 20) {
            val t = i * 99L
            if (gate.tryStart(t)) {
                sent++
                gate.finish(t + 20, success = true)
            }
        }
        assertEquals(20, sent)
    }

    @Test
    fun fastCameraIsCappedNearTenFps() {
        val gate = UploadGate()
        var sent = 0
        // 30 FPS for one second.
        for (i in 0 until 30) {
            val t = i * 33L
            if (gate.tryStart(t)) {
                sent++
                gate.finish(t + 5, success = true)
            }
        }
        assertTrue("sent $sent", sent in 9..12)
    }

    @Test
    fun framesAreDroppedWhileAnUploadIsInFlight() {
        val gate = UploadGate()
        assertTrue(gate.tryStart(0))
        assertFalse(gate.tryStart(500))   // still uploading: drop, don't queue
        gate.finish(600, success = true)
        assertTrue(gate.tryStart(600))
    }

    @Test
    fun waitsAfterAFailureBeforeTryingAgain() {
        val gate = UploadGate()
        assertTrue(gate.tryStart(0))
        gate.finish(4_000, success = false)                   // e.g. connect timeout
        assertFalse(gate.tryStart(4_000 + UploadGate.RETRY_AFTER_FAILURE_MS - 1))
        assertTrue(gate.tryStart(4_000 + UploadGate.RETRY_AFTER_FAILURE_MS))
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
        )
        assertTrue(fwd.offer("a"))
        now = 99
        assertFalse(fwd.offer("b"))          // "a" not finished yet → dropped
        exec.runAll()
        now = 198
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
            onError = { errors += it },
        )
        assertTrue(fwd.offer("a"))
        exec.runAll()
        assertEquals(1, errors.size)
        now = 1_000
        assertFalse(fwd.offer("b"))
        now = UploadGate.RETRY_AFTER_FAILURE_MS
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
        )
        assertFalse(fwd.offer("a"))
        rejecting = false
        now = UploadGate.RETRY_AFTER_FAILURE_MS
        assertTrue(fwd.offer("b"))
    }
}
