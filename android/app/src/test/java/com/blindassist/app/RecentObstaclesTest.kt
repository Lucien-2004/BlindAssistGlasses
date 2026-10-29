package com.blindassist.app

import com.blindassist.app.guide.Obstacle
import com.blindassist.app.guide.RecentObstacles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecentObstaclesTest {
    private val chair = Obstacle("椅子", 1.5f, 0.5f)
    private val person = Obstacle("人", 2.0f, 0.3f)

    @Test
    fun newestNonEmptyFrameWins() {
        val r = RecentObstacles(holdMs = 1000)
        r.update(listOf(chair), 0)
        r.update(listOf(person), 100)
        assertEquals(listOf(person), r.forDescription(150))
    }

    @Test
    fun aFlickeringEmptyFrameDoesNotHideWhatWasJustSeen() {
        val r = RecentObstacles(holdMs = 1000)
        r.update(listOf(chair), 0)
        r.update(emptyList(), 100)
        assertEquals(listOf(chair), r.forDescription(900))
    }

    @Test
    fun oldResultsExpire() {
        val r = RecentObstacles(holdMs = 1000)
        r.update(listOf(chair), 0)
        r.update(emptyList(), 100)
        assertTrue(r.forDescription(1500).isEmpty())
    }

    @Test
    fun nothingSeenMeansNothingReported() {
        assertTrue(RecentObstacles().forDescription(0).isEmpty())
    }
}
