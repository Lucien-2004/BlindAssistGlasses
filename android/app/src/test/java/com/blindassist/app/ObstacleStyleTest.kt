package com.blindassist.app

import com.blindassist.app.guide.Obstacle
import com.blindassist.app.ui.ObstacleStyle
import org.junit.Assert.assertEquals
import org.junit.Test

/** The dashboard frames and the on-screen overlay share these, so they must stay as before. */
class ObstacleStyleTest {

    @Test
    fun colourFollowsDistance() {
        assertEquals(ObstacleStyle.RED, ObstacleStyle.colorFor(0.5f))
        assertEquals(ObstacleStyle.ORANGE, ObstacleStyle.colorFor(1.0f))
        assertEquals(ObstacleStyle.ORANGE, ObstacleStyle.colorFor(2.4f))
        assertEquals(ObstacleStyle.GREEN, ObstacleStyle.colorFor(2.5f))
        assertEquals(ObstacleStyle.GREEN, ObstacleStyle.colorFor(null))
    }

    @Test
    fun coloursMatchTheOriginalOverlay() {
        assertEquals(0xFFEF4444.toInt(), ObstacleStyle.RED)       // Color.rgb(239, 68, 68)
        assertEquals(0xFFF59E0B.toInt(), ObstacleStyle.ORANGE)    // Color.rgb(245, 158, 11)
        assertEquals(0xFF22C55E.toInt(), ObstacleStyle.GREEN)     // Color.rgb(34, 197, 94)
    }

    @Test
    fun labelIsNameAndDistance() {
        assertEquals("杯子 1.2m", ObstacleStyle.labelFor(Obstacle("杯子", 1.2f, 0.5f)))
        assertEquals("障礙物 3m", ObstacleStyle.labelFor(Obstacle(null, 3f, 0.5f)))
        assertEquals("蘋果", ObstacleStyle.labelFor(Obstacle("蘋果", null, 0.5f)))
    }
}
