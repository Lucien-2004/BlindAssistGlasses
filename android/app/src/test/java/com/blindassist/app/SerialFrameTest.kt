package com.blindassist.app

import org.junit.Assert.*
import org.junit.Test

class SerialFrameTest {
    private fun frame(header: String = "FF D8", size: Int = 12345) =
        "-------- New Frame --------\nResolution : 320 x 240\nJPEG size  : $size bytes\nJPEG header: $header\nJPEG end   : FF D9"

    @Test fun parsesFirmwareOutputWithStartupLogs() {
        val parsed = SerialFrame.parse("PSRAM found!\nCamera initialized!\n" + frame())
        assertEquals(320, parsed.width)
        assertEquals(240, parsed.height)
        assertEquals(12345, parsed.bytes)
        assertTrue(parsed.hasJpegMarkers)
    }

    @Test fun reportsBadJpegMarker() {
        assertFalse(SerialFrame.parse(frame("00 00")).hasJpegMarkers)
    }

    @Test fun acceptsLowercaseMarkers() {
        assertTrue(SerialFrame.parse(frame("ff d8")).hasJpegMarkers)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsIncompleteLatestFrame() {
        SerialFrame.parse(frame() + "\n-------- New Frame --------\nResolution : 320 x 240")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsImpossibleLength() { SerialFrame.parse(frame(size = 1)) }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsCameraErrorLogs() { SerialFrame.parse("Camera capture failed!") }
}
