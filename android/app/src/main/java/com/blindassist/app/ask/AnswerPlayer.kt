package com.blindassist.app.ask

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.blindassist.app.camera.Esp32Protocol
import com.blindassist.app.camera.GlassesAudio
import com.blindassist.app.speech.WavPcm
import java.io.File

/**
 * Plays the AI server's spoken answer (WAV from Piper). Call from the main thread.
 *
 * The answer can arrive whole ([play]) or one sentence at a time while the server is still
 * writing the rest ([start], then [add] per sentence, then [endOfAnswer]). Sentences play back to
 * back in the order they were added; [done] runs once, after the last one or when stopped.
 * While the glasses are connected the answer plays on the glasses' speaker ([GlassesAudio]).
 */
class AnswerPlayer(context: Context) {
    private val file = File(context.cacheDir, "ai_answer.wav")
    private val handler = Handler(Looper.getMainLooper())
    private val queue = SentenceQueue()
    private var player: MediaPlayer? = null
    /** A sentence is playing on the glasses; [glassesDone] runs when it should have finished. */
    private var onGlasses = false
    private val glassesDone = Runnable {
        onGlasses = false
        playNext()
    }

    /** Something (phone or glasses) is playing a sentence right now. */
    private val busy: Boolean get() = player != null || onGlasses
    private var onDone: (() -> Unit)? = null

    /**
     * Safety net: some devices (seen on the Android 17 emulator) never report that playback
     * finished, which left the app stuck in 「AI 回答中…」. Give up on a sentence a little after its length.
     */
    private val watchdog = Runnable {
        Log.w(TAG, "No completion callback from MediaPlayer; moving on")
        releasePlayer()
        playNext()
    }

    /** True from [start] (or [play]) until the whole answer has played or [stop] ran. */
    val isPlaying: Boolean get() = onDone != null

    /**
     * Plays a complete answer. [done] runs once, when playback ends, fails or is stopped.
     * Returns false if the audio could not be played at all ([done] has then already run).
     */
    fun play(wav: ByteArray, done: () -> Unit): Boolean {
        start(done)
        add(wav)
        endOfAnswer()
        return isPlaying || playedAny
    }

    private var playedAny = false

    /** Begins an answer that will arrive in pieces; nothing plays until [add]. */
    fun start(done: () -> Unit) {
        stop()
        queue.reset()
        playedAny = false
        onDone = done
    }

    /** Queues the next sentence; plays right away if nothing is playing. */
    fun add(wav: ByteArray) {
        if (onDone == null) return   // stopped meanwhile
        queue.add(wav)
        if (!busy) playNext()
    }

    /** No more sentences are coming; [done] runs once the queued ones have played. */
    fun endOfAnswer() {
        if (onDone == null) return
        queue.end()
        if (!busy) playNext()
    }

    fun stop() {
        queue.reset()
        releasePlayer()
        finish()
    }

    private fun playNext() {
        when (val next = queue.next()) {
            is SentenceQueue.Next.Play -> if (!playNow(next.wav)) playNext()
            SentenceQueue.Next.Finished -> finish()
            SentenceQueue.Next.Wait -> Unit   // the next sentence is still on its way
        }
    }

    private fun playNow(wav: ByteArray): Boolean {
        if (GlassesAudio.connected) return playOnGlasses(wav)
        try {
            file.writeBytes(wav)
            val p = MediaPlayer()
            player = p
            p.setAudioAttributes(
                AudioAttributes.Builder()
                    // Same kind of output as the app's TextToSpeech, so if the warnings are audible so is this.
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            p.setDataSource(file.absolutePath)
            p.setOnCompletionListener {
                releasePlayer()
                playNext()
            }
            p.setOnErrorListener { _, what, extra ->
                Log.w(TAG, "MediaPlayer error what=$what extra=$extra")
                releasePlayer()
                playNext()
                true
            }
            p.prepare()
            p.start()
            playedAny = true
            val lengthMs = p.duration.takeIf { it > 0 } ?: UNKNOWN_LENGTH_MS
            handler.postDelayed(watchdog, lengthMs.toLong() + WATCHDOG_MARGIN_MS)
            return true
        } catch (e: Exception) {
            Log.w(TAG, "Could not play a sentence of the answer", e)
            releasePlayer()
            return false
        }
    }

    private fun playOnGlasses(wav: ByteArray): Boolean {
        val pcm = WavPcm.toMonoPcm(wav, Esp32Protocol.AUDIO_SAMPLE_RATE)
        val ms = if (pcm != null) GlassesAudio.play(pcm) else -1L
        if (ms < 0) {
            Log.w(TAG, "Could not play a sentence of the answer on the glasses")
            return false
        }
        onGlasses = true
        playedAny = true
        handler.postDelayed(glassesDone, ms)
        return true
    }

    private fun releasePlayer() {
        handler.removeCallbacks(watchdog)
        handler.removeCallbacks(glassesDone)
        if (onGlasses) {
            onGlasses = false
            GlassesAudio.stop()
        }
        player?.let {
            try { it.stop() } catch (_: Exception) {}
            it.release()
        }
        player = null
    }

    private fun finish() {
        onDone?.let { onDone = null; it() }
    }

    private companion object {
        const val TAG = "ClearPath"
        const val UNKNOWN_LENGTH_MS = 30_000
        const val WATCHDOG_MARGIN_MS = 1_500L
    }
}
