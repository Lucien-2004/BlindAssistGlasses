package com.blindassist.app

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class FrameAssemblerTest {
    private val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 1, 2, 3, 0xff.toByte(), 0xd9.toByte())
    private fun header(id: Int = 7, size: Int = jpeg.size, width: Short = 320): ByteArray =
        ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .put(0xba.toByte()).put(1).put(0).put(0).putInt(id).putInt(size)
            .putShort(width).putShort(240).array()
    private fun chunk(offset: Int = 0, data: ByteArray = jpeg, id: Int = 7): ByteArray =
        ByteBuffer.allocate(12 + data.size).order(ByteOrder.LITTLE_ENDIAN)
            .put(0xba.toByte()).put(1).put(1).put(0).putInt(id).putInt(offset).put(data).array()

    @Test fun reconstructsSplitFrame() {
        val receiver = FrameAssembler()
        assertNull(receiver.accept(header(), 0))
        assertNull(receiver.accept(chunk(data = jpeg.copyOfRange(0, 3)), 10))
        val result = receiver.accept(chunk(3, jpeg.copyOfRange(3, jpeg.size)), 20)!!
        assertArrayEquals(jpeg, result.jpeg)
        assertEquals(320, result.width)
        assertEquals(240, result.height)
    }
    @Test fun rejectsMissingChunkAndRecoversOnNextHeader() {
        val receiver = FrameAssembler()
        receiver.accept(header(), 0)
        assertNull(receiver.accept(chunk(3, jpeg.copyOfRange(3, jpeg.size)), 1))
        assertNull(receiver.accept(chunk(), 2))
        receiver.accept(header(8), 3)
        assertNotNull(receiver.accept(chunk(id = 8), 4))
    }
    @Test fun ignoresStaleFrameId() {
        val receiver = FrameAssembler()
        receiver.accept(header(8), 0)
        assertNull(receiver.accept(chunk(), 1))
        assertNotNull(receiver.accept(chunk(id = 8), 2))
    }
    @Test fun dropsTimedOutFrame() {
        val receiver = FrameAssembler()
        receiver.accept(header(), 0)
        assertNull(receiver.accept(chunk(), 3001))
    }
    @Test fun rejectsOversizedAndUnsignedLengths() {
        val receiver = FrameAssembler()
        for (length in listOf(-1, 262145, 0, 3)) {
            receiver.accept(header(size = length), 0)
            assertNull(receiver.accept(chunk(), 1))
        }
    }
    @Test fun rejectsUnexpectedResolution() {
        val receiver = FrameAssembler()
        receiver.accept(header(width = 640), 0)
        assertNull(receiver.accept(chunk(), 1))
    }
    @Test fun rejectsBadJpegMarkers() {
        val receiver = FrameAssembler()
        receiver.accept(header(), 0)
        assertNull(receiver.accept(chunk(data = jpeg.copyOf().apply { this[0] = 0 }), 1))
    }
    @Test fun rejectsTruncatedOversizedAndDuplicateChunks() {
        val receiver = FrameAssembler()
        receiver.accept(header(), 0)
        assertNull(receiver.accept(chunk(data = jpeg + 0), 1))
        receiver.accept(header(), 2)
        assertNull(receiver.accept(chunk(data = jpeg.copyOfRange(0, 3)), 3))
        assertNull(receiver.accept(chunk(data = jpeg.copyOfRange(0, 3)), 4))
        assertNull(receiver.accept(chunk(3, jpeg.copyOfRange(3, jpeg.size)), 5))
        receiver.accept(header(), 6)
        assertNull(receiver.accept(byteArrayOf(0xba.toByte(), 1, 1, 0), 7))
        assertNull(receiver.accept(chunk(), 8))
    }
    @Test fun newHeaderReplacesIncompleteFrame() {
        val receiver = FrameAssembler()
        receiver.accept(header(), 0)
        receiver.accept(chunk(data = jpeg.copyOfRange(0, 3)), 1)
        receiver.accept(header(9), 2)
        assertNotNull(receiver.accept(chunk(id = 9), 3))
    }
    @Test fun resetDiscardsPendingFrame() {
        val receiver = FrameAssembler()
        receiver.accept(header(), 0)
        receiver.reset()
        assertNull(receiver.accept(chunk(), 1))
    }
}
