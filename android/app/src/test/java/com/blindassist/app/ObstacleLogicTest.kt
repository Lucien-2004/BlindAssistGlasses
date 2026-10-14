package com.blindassist.app

import com.blindassist.app.detect.Box
import com.blindassist.app.detect.Detection
import com.blindassist.app.detect.YoloPostProcessor
import com.blindassist.app.guide.Obstacle
import com.blindassist.app.guide.ObstacleAnnouncer
import com.blindassist.app.guide.ObstacleFuser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ObstacleLogicTest {

    private fun person(score: Float, cx: Float, h: Float) =
        Detection(0, score, Box(cx - 0.05f, 0.5f - h / 2, cx + 0.05f, 0.5f + h / 2))

    @Test
    fun postProcessorDecodesAndSuppressesOverlaps() {
        // 84 channels x 3 anchors: two overlapping "person" boxes and one empty anchor.
        val out = Array(84) { FloatArray(3) }
        fun set(i: Int, cx: Float, cy: Float, w: Float, h: Float, cls: Int, s: Float) {
            out[0][i] = cx; out[1][i] = cy; out[2][i] = w; out[3][i] = h; out[4 + cls][i] = s
        }
        set(0, 0.5f, 0.5f, 0.2f, 0.4f, 0, 0.9f)
        set(1, 0.51f, 0.5f, 0.2f, 0.4f, 0, 0.6f)
        val dets = YoloPostProcessor().process(out, 320)
        assertEquals(1, dets.size)
        assertEquals(0.9f, dets[0].score, 1e-6f)
        assertEquals(0.4f, dets[0].box.left, 1e-5f)
    }

    @Test
    fun postProcessorNormalisesPixelCoordinates() {
        val out = Array(84) { FloatArray(1) }
        out[0][0] = 160f; out[1][0] = 160f; out[2][0] = 64f; out[3][0] = 64f; out[4 + 2][0] = 0.8f
        val d = YoloPostProcessor().process(out, 320).single()
        assertEquals(0.4f, d.box.left, 1e-5f)
        assertEquals(0.6f, d.box.bottom, 1e-5f)
    }

    @Test
    fun monocularDistanceFromPersonHeight() {
        // With a 60° vertical FOV, a 1.65 m person filling half the frame is ~2.86 m away.
        val d = ObstacleFuser().monocularDistance(person(0.9f, 0.5f, 0.5f))!!
        assertEquals(2.86f, d, 0.02f)
    }

    @Test
    fun sonarWinsWhenItAgreesAndNearestWinsWhenNot() {
        val fuser = ObstacleFuser()
        val det = person(0.9f, 0.5f, 0.5f) // ~2.86 m by camera
        val agree = fuser.fuse(listOf(det), intArrayOf(-1, 270, -1), lowLight = false).single()
        assertEquals(2.7f, agree.distanceM!!, 1e-4f)
        val disagree = fuser.fuse(listOf(det), intArrayOf(-1, 80, -1), lowLight = false).single()
        assertEquals(0.8f, disagree.distanceM!!, 1e-4f)
    }

    @Test
    fun lowConfidenceIsNotNamed() {
        val o = ObstacleFuser().fuse(listOf(person(0.4f, 0.5f, 0.5f)), null, lowLight = false).single()
        assertNull(o.label)
    }

    @Test
    fun sonarOnlyObstacleIsReported() {
        val obstacles = ObstacleFuser().fuse(emptyList(), intArrayOf(-1, 120, 400), lowLight = true)
        val o = obstacles.single()
        assertNull(o.label)
        assertEquals(1.2f, o.distanceM!!, 1e-4f)
        assertEquals(0.5f, o.centerX, 1e-4f)
    }

    @Test
    fun announcementTextAndThrottling() {
        val a = ObstacleAnnouncer()
        val car = Obstacle("機車", 1.2f, 0.35f)
        val first = a.evaluate(listOf(car), 10_000)!!
        assertEquals("前方1.2公尺有機車，請稍向右", first.text)
        assertTrue(first.text.length <= 20)
        assertNull("same obstacle is not repeated immediately", a.evaluate(listOf(car), 11_000))
        assertNotNull("repeated after the cool-down", a.evaluate(listOf(car), 15_000))
    }

    @Test
    fun urgentWhenVeryClose() {
        val ann = ObstacleAnnouncer().evaluate(listOf(Obstacle(null, 0.6f, 0.5f)), 0)!!
        assertTrue(ann.urgent)
        assertEquals("前方0.6公尺有障礙物，請停下", ann.text)
    }

    @Test
    fun distanceFormatting() {
        assertEquals("0.8", ObstacleAnnouncer.formatDistance(0.84f))
        assertEquals("3", ObstacleAnnouncer.formatDistance(2.97f))
        assertEquals("4", ObstacleAnnouncer.formatDistance(3.6f))
    }

    @Test
    fun sideObstaclesFarAwayAreIgnored() {
        assertNull(ObstacleAnnouncer().evaluate(listOf(Obstacle("人", 3f, 0.05f)), 0))
    }
}
