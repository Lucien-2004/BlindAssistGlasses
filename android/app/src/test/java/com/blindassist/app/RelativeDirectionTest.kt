package com.blindassist.app

import com.blindassist.app.nav.LatLng
import com.blindassist.app.nav.RelativeDirection
import com.blindassist.app.nav.RouteStep
import org.junit.Assert.assertEquals
import org.junit.Test

class RelativeDirectionTest {
    // A step heading due south (about 110 m).
    private val south = RouteStep("往南走上德明路", 110, LatLng(24.9860, 121.3414), LatLng(24.9850, 121.3414))

    @Test fun bearingOfSouthStep() {
        assertEquals(180.0, RelativeDirection.stepBearing(south), 1.0)
    }

    @Test fun compassWordsBecomeRelative() {
        assertEquals("往前走上德明路", RelativeDirection.localize(south.instruction, south, 180f))
        assertEquals("往後走上德明路", RelativeDirection.localize(south.instruction, south, 0f))
        assertEquals("往右走上德明路", RelativeDirection.localize(south.instruction, south, 90f))   // facing east
        assertEquals("往左走上德明路", RelativeDirection.localize(south.instruction, south, 270f))  // facing west
        assertEquals("往前走", RelativeDirection.localize("朝西南方走", south, 200f))
    }

    @Test fun unchangedWithoutHeadingOrCompassWords() {
        assertEquals("往南走上德明路", RelativeDirection.localize(south.instruction, south, null))
        assertEquals("左轉進入萬壽路", RelativeDirection.localize("左轉進入萬壽路", south, 90f))
    }

    @Test fun fiveSecondReminder() {
        val here = LatLng(24.9860, 121.3414)
        assertEquals("往前走，還有110公尺", RelativeDirection.reminder(here, south, 180f, 110))
        assertEquals("往右，還有110公尺", RelativeDirection.reminder(here, south, 90f, 110))
        assertEquals("請向後轉", RelativeDirection.reminder(here, south, 0f, 0))
        assertEquals(null, RelativeDirection.reminder(here, south, null, 110))
    }
}
