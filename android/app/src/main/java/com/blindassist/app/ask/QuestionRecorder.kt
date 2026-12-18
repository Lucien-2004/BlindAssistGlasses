package com.blindassist.app.ask

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.blindassist.app.camera.GlassesAudio

/**
 * Records one spoken question as 16 kHz mono WAV — from the glasses' microphone while the glasses
 * are connected, otherwise from the phone microphone — and stops by itself
 * when the user finishes talking (see [SpeechEndDetector]). [stop] ends it early.
 * The result is delivered on the recorder's own thread, to the callback given to that [start].
 */
class QuestionRecorder {

    sealed interface Result {
        class Speech(val wav: ByteArray, val durationMs: Int) : Result
        data object NoSpeech : Result
        class Failed(val message: String) : Result
    }

    @Volatile private var stopRequested = false
    @Volatile private var cancelled = false
    @Volatile private var thread: Thread? = null

    val isRecording: Boolean get() = thread?.isAlive == true

    /**
     * Caller must hold the RECORD_AUDIO permission. Each recording reports to its own [onResult],
     * so a late result can always be told apart from the next question's.
     */
    fun start(onResult: (Result) -> Unit) {
        if (isRecording) return
        stopRequested = false
        cancelled = false
        thread = Thread({ record(onResult) }, "question-recorder").also { it.start() }
    }

    /** Ends recording now and sends what was said. */
    fun stop() {
        stopRequested = true
    }

    /** Ends recording and throws it away; no result is delivered (e.g. the app went to the background). */
    fun cancel() {
        cancelled = true
        stopRequested = true
    }

    private fun deliver(onResult: (Result) -> Unit, result: Result) {
        if (!cancelled) onResult(result)
    }

    @SuppressLint("MissingPermission")
    private fun record(onResult: (Result) -> Unit) {
        if (GlassesAudio.connected) return recordFromGlasses(onResult)
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return deliver(onResult, Result.Failed(MSG_MIC))
        val audio = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, FRAME_SAMPLES * 2 * 4),
            )
        } catch (e: Exception) {
            return deliver(onResult, Result.Failed(MSG_MIC))
        }
        if (audio.state != AudioRecord.STATE_INITIALIZED) {
            audio.release()
            return deliver(onResult, Result.Failed(MSG_MIC))
        }

        val detector = SpeechEndDetector(frameMs = FRAME_MS)
        val pcm = ShortArray(SAMPLE_RATE * MAX_SECONDS)
        val frame = ShortArray(FRAME_SAMPLES)
        var total = 0
        try {
            audio.startRecording()
            while (!stopRequested && !detector.finished && total + FRAME_SAMPLES <= pcm.size) {
                var got = 0
                while (got < FRAME_SAMPLES) {
                    val n = audio.read(frame, got, FRAME_SAMPLES - got)
                    if (n <= 0) break
                    got += n
                }
                if (got <= 0) break
                System.arraycopy(frame, 0, pcm, total, got)
                total += got
                detector.feed(SpeechEndDetector.rms(frame, got))
            }
        } catch (e: Exception) {
            return deliver(onResult, Result.Failed(MSG_MIC))
        } finally {
            try { audio.stop() } catch (_: Exception) {}
            audio.release()
        }
        finish(onResult, pcm, total, detector)
    }

    /** Same as the phone recording, but the audio comes from the glasses' built-in microphone. */
    private fun recordFromGlasses(onResult: (Result) -> Unit) {
        if (!GlassesAudio.micStart()) return deliver(onResult, Result.Failed(MSG_MIC))
        val detector = SpeechEndDetector(frameMs = FRAME_MS)
        val pcm = ShortArray(SAMPLE_RATE * MAX_SECONDS)
        val frame = ShortArray(FRAME_SAMPLES)
        var total = 0
        var heardGlasses = false
        try {
            while (!stopRequested && !detector.finished && total < pcm.size) {
                val block = GlassesAudio.micRead(GLASSES_TIMEOUT_MS) ?: break
                heardGlasses = true
                val n = minOf(block.size / 2, pcm.size - total, frame.size)
                for (i in 0 until n) {
                    frame[i] = ((block[2 * i].toInt() and 0xFF) or (block[2 * i + 1].toInt() shl 8)).toShort()
                }
                System.arraycopy(frame, 0, pcm, total, n)
                total += n
                detector.feed(SpeechEndDetector.rms(frame, n))
            }
        } finally {
            GlassesAudio.micStop()
        }
        if (!heardGlasses) return deliver(onResult, Result.Failed(MSG_GLASSES_MIC))
        finish(onResult, pcm, total, detector)
    }

    private fun finish(onResult: (Result) -> Unit, pcm: ShortArray, total: Int, detector: SpeechEndDetector) {
        val durationMs = total * 1000 / SAMPLE_RATE
        // Stopped by hand: send whatever was said, unless it was too short to be a question.
        val usable = if (stopRequested) durationMs >= MIN_MANUAL_MS else detector.heardSpeech
        deliver(onResult, if (usable) Result.Speech(WavEncoder.encode(pcm, SAMPLE_RATE, total), durationMs) else Result.NoSpeech)
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        private const val FRAME_MS = 100
        private const val FRAME_SAMPLES = SAMPLE_RATE * FRAME_MS / 1000
        private const val MAX_SECONDS = 8
        private const val MIN_MANUAL_MS = 500
        private const val MSG_MIC = "麥克風無法使用，請確認沒有其他程式在錄音"
        private const val MSG_GLASSES_MIC = "眼鏡的麥克風沒有聲音，請確認眼鏡韌體已更新"
        /** No microphone block from the glasses for this long: give up. */
        private const val GLASSES_TIMEOUT_MS = 1_500L
    }
}
