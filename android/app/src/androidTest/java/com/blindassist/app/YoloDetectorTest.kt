package com.blindassist.app

import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.blindassist.app.detect.YoloDetector
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Runs the bundled YOLOv8n model on the Ultralytics sample image (a bus with people). */
@RunWith(AndroidJUnit4::class)
class YoloDetectorTest {
    @Test
    fun detectsBusAndPeople() {
        val instr = InstrumentationRegistry.getInstrumentation()
        val bitmap = instr.context.assets.open("bus.jpg").use { BitmapFactory.decodeStream(it) }
        YoloDetector(instr.targetContext).use { detector ->
            val dets = detector.detect(bitmap)
            android.util.Log.i("YoloDetectorTest", dets.joinToString { "${it.label}:${"%.2f".format(it.score)}" })
            assertTrue("bus expected in $dets", dets.any { it.classId == 5 && it.score > 0.5f })
            assertTrue("people expected in $dets", dets.count { it.classId == 0 } >= 2)
        }
    }
}
