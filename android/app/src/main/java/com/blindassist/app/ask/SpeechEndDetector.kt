package com.blindassist.app.ask

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Decides when a spoken question is finished, so a blind user does not have to find the button
 * again to stop recording. Fed one loudness value per [frameMs] of audio.
 *
 * The first [calibrationMs] measure the room's background noise; speech is anything clearly
 * louder than that. Recording ends after [endSilenceMs] of quiet following speech, gives up if
 * nobody speaks within [noSpeechTimeoutMs], and never runs longer than [maxMs].
 */
class SpeechEndDetector(
    private val frameMs: Int = 100,
    private val calibrationMs: Int = 300,
    private val minThreshold: Double = 400.0,
    private val maxThreshold: Double = 2000.0,
    private val noiseMultiplier: Double = 3.0,
    private val endSilenceMs: Int = 1000,
    private val noSpeechTimeoutMs: Int = 4000,
    private val maxMs: Int = 7000,
) {
    enum class State { CALIBRATING, WAITING, SPEAKING, DONE, NO_SPEECH }

    var state = State.CALIBRATING
        private set
    var threshold = minThreshold
        private set

    private var elapsedMs = 0
    private var noiseSum = 0.0
    private var noiseFrames = 0
    private var silenceMs = 0

    val finished get() = state == State.DONE || state == State.NO_SPEECH

    fun feed(rms: Double): State {
        if (finished) return state
        elapsedMs += frameMs
        when (state) {
            State.CALIBRATING -> {
                noiseSum += rms
                noiseFrames++
                if (elapsedMs >= calibrationMs) {
                    // Capped, so someone who starts talking straight away is still heard as speech.
                    threshold = min(maxThreshold, max(minThreshold, noiseSum / noiseFrames * noiseMultiplier))
                    state = State.WAITING
                }
            }
            State.WAITING -> when {
                rms >= threshold -> { state = State.SPEAKING; silenceMs = 0 }
                elapsedMs >= noSpeechTimeoutMs -> state = State.NO_SPEECH
            }
            State.SPEAKING -> if (rms >= threshold) {
                silenceMs = 0
            } else {
                silenceMs += frameMs
                if (silenceMs >= endSilenceMs) state = State.DONE
            }
            State.DONE, State.NO_SPEECH -> {}
        }
        if (!finished && elapsedMs >= maxMs) {
            state = if (state == State.SPEAKING) State.DONE else State.NO_SPEECH
        }
        return state
    }

    /** Whether anything louder than the noise floor was heard (used when the user stops early). */
    val heardSpeech get() = state == State.SPEAKING || state == State.DONE

    companion object {
        fun rms(samples: ShortArray, count: Int): Double {
            if (count <= 0) return 0.0
            var sum = 0.0
            for (i in 0 until count) {
                val s = samples[i].toDouble()
                sum += s * s
            }
            return sqrt(sum / count)
        }
    }
}
