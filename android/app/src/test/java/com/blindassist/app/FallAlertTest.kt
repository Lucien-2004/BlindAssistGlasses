package com.blindassist.app

import com.blindassist.app.alert.FallAlert
import com.blindassist.app.alert.FallAlertFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "FALL" datagrams from the glasses (UDP 8890). */
class FallAlertTest {
    @Test fun parsesAlerts() {
        assertEquals(0f, FallAlert.parse("FALL"))
        assertEquals(0.85f, FallAlert.parse("FALL 0.85"))
        assertEquals(1.2f, FallAlert.parse("  FALL   1.20\n"))
    }

    @Test fun ignoresOtherDatagrams() {
        assertNull(FallAlert.parse(""))
        assertNull(FallAlert.parse("CLEARPATH 8888"))   // the glasses' discovery beacon
        assertNull(FallAlert.parse("fall"))
        assertNull(FallAlert.parse("FALL x"))
        assertNull(FallAlert.parse("FALL -1"))
        assertNull(FallAlert.parse("FALL 1 2"))
    }

    @Test fun helloIsAPingNotAnAlert() {
        assertTrue(FallAlert.isHello("HELLO"))
        assertTrue(FallAlert.isHello("HELLO\n"))
        assertFalse(FallAlert.isHello("FALL"))
        assertNull(FallAlert.parse("HELLO"))
        assertFalse(FallAlertFilter().accept("HELLO", 1_000))
    }

    @Test fun copiesOfOneAlertAreAnnouncedOnce() {
        val f = FallAlertFilter(minGapMs = 1_500)
        assertTrue(f.accept("FALL 0.9", 10_000))
        assertFalse(f.accept("FALL 0.9", 10_002))   // same alert via broadcast
        assertFalse(f.accept("FALL 0.9", 10_003))   // and via 255.255.255.255
        assertTrue(f.accept("FALL 0.7", 12_100))    // a new fall after the glasses' 2 s cooldown
    }

    @Test fun nonAlertsDoNotStartTheGap() {
        val f = FallAlertFilter(minGapMs = 1_500)
        assertFalse(f.accept("CLEARPATH 8888", 5_000))
        assertTrue(f.accept("FALL", 5_001))
    }
}
