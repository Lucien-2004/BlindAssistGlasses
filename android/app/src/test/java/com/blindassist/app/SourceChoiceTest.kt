package com.blindassist.app

import com.blindassist.app.speech.SourceChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Answers to 「要用眼鏡還是手機鏡頭？」. */
class SourceChoiceTest {
    @Test fun glasses() {
        assertEquals(true, SourceChoice.parse("眼鏡"))
        assertEquals(true, SourceChoice.parse("用眼鏡"))
        assertEquals(true, SourceChoice.parse("眼鏡的鏡頭"))
        assertEquals(true, SourceChoice.parse("Glasses"))
    }
    @Test fun phone() {
        assertEquals(false, SourceChoice.parse("手機"))
        assertEquals(false, SourceChoice.parse("手機鏡頭"))
        assertEquals(false, SourceChoice.parse("phone camera"))
    }
    @Test fun neither() {
        assertNull(SourceChoice.parse("帶我去全家"))
        assertNull(SourceChoice.parse(""))
    }
}
