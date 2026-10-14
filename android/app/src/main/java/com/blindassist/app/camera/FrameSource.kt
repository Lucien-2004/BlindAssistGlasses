package com.blindassist.app.camera

import android.graphics.Bitmap

/** Receives everything the glasses (or the phone camera standing in for them) produce. */
interface FrameSink {
    /** Called on the source's own thread; the sink must not block for long. */
    fun onFrame(frame: Bitmap)

    /** Ultrasonic distances in cm, ordered left → right. -1 means no echo. */
    fun onUltrasonic(distancesCm: IntArray)

    fun onStatus(message: String)
}

interface FrameSource {
    fun start(sink: FrameSink)
    fun stop()
}
