package com.blindassist.app.camera

import android.graphics.Bitmap

/** Receives everything the glasses (or the phone camera standing in for them) produce. */
interface FrameSink {
    /** Called on the source's own thread; the sink must not block for long. */
    fun onFrame(frame: Bitmap)

    /** Ultrasonic distances in cm, ordered left → right. -1 means no echo. */
    fun onUltrasonic(distancesCm: IntArray)

    fun onStatus(message: String)

    /** The glasses' MPU6050 saw a sudden change (possible fall); [sizeG] is how big it was. */
    fun onFall(sizeG: Float) {}
}

interface FrameSource {
    fun start(sink: FrameSink)
    fun stop()
}
