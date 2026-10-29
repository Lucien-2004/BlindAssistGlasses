package com.blindassist.app.ask

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File

/** Plays the AI server's spoken answer (WAV from Piper). Call from the main thread. */
class AnswerPlayer(context: Context) {
    private val file = File(context.cacheDir, "ai_answer.wav")
    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var onDone: (() -> Unit)? = null

    /**
     * Safety net: some devices (seen on the Android 17 emulator) never report that playback
     * finished, which left the app stuck in 「AI 回答中…」. Give up a little after the answer's length.
     */
    private val watchdog = Runnable {
        Log.w(TAG, "No completion callback from MediaPlayer; ending playback")
        stop()
    }

    val isPlaying: Boolean get() = player != null

    /**
     * [done] runs once, when playback ends, fails or is stopped.
     * Returns false if the audio could not be played at all ([done] has then already run).
     */
    fun play(wav: ByteArray, done: () -> Unit): Boolean {
        stop()
        onDone = done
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
            p.setOnCompletionListener { stop() }
            p.setOnErrorListener { _, what, extra ->
                Log.w(TAG, "MediaPlayer error what=$what extra=$extra")
                stop()
                true
            }
            p.prepare()
            p.start()
            val lengthMs = p.duration.takeIf { it > 0 } ?: UNKNOWN_LENGTH_MS
            handler.postDelayed(watchdog, lengthMs.toLong() + WATCHDOG_MARGIN_MS)
        } catch (e: Exception) {
            Log.w(TAG, "Could not play the answer", e)
            stop()
            return false
        }
        return true
    }

    fun stop() {
        handler.removeCallbacks(watchdog)
        player?.let {
            try { it.stop() } catch (_: Exception) {}
            it.release()
        }
        player = null
        onDone?.let { onDone = null; it() }
    }

    private companion object {
        const val TAG = "ClearPath"
        const val UNKNOWN_LENGTH_MS = 30_000
        const val WATCHDOG_MARGIN_MS = 1_500L
    }
}
