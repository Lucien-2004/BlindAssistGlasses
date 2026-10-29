package com.blindassist.app.ask

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import java.io.File

/** Plays the AI server's spoken answer (WAV from Piper). Call from the main thread. */
class AnswerPlayer(context: Context) {
    private val file = File(context.cacheDir, "ai_answer.wav")
    private var player: MediaPlayer? = null
    private var onDone: (() -> Unit)? = null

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
            player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(file.absolutePath)
                setOnCompletionListener { stop() }
                setOnErrorListener { _, _, _ -> stop(); true }
                prepare()
                start()
            }
        } catch (e: Exception) {
            stop()
            return false
        }
        return true
    }

    fun stop() {
        player?.let {
            try { it.stop() } catch (_: Exception) {}
            it.release()
        }
        player = null
        onDone?.let { onDone = null; it() }
    }
}
