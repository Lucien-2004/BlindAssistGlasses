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

    /** The glasses' middle sonar saw something [distanceCm] away (-1 if not given): warn the user. */
    fun onObstacleAlert(distanceCm: Int) {}

    /** The glasses' compass: [degrees] 0 = north, 90 = east; [name] is 北 / 東 / 南 / 西. */
    fun onHeading(degrees: Float, name: String) {}
}

interface FrameSource {
    fun start(sink: FrameSink)
    fun stop()
}
