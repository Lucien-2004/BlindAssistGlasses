package com.blindassist.app.speech

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.blindassist.app.camera.Esp32Protocol
import com.blindassist.app.camera.GlassesAudio
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Text-to-speech output. Safe to call from any thread.
 *
 * While the glasses are connected the speech plays on the glasses' speaker: each utterance is
 * synthesized to a WAV file and sent over the glasses' link ([GlassesAudio]). Otherwise it plays
 * through the phone / Bluetooth earphone as before.
 */
class Speaker(context: Context) : TextToSpeech.OnInitListener {

    enum class Priority {
        /** Interrupts whatever is playing (imminent obstacle, SOS-style messages). */
        URGENT,
        /** Queued after the current utterance (navigation instructions, answers). */
        NORMAL,
        /** Dropped if something is already playing (routine obstacle updates). */
        LOW,
    }

    private val tts = TextToSpeech(context.applicationContext, this)
    private val cacheDir = context.applicationContext.cacheDir
    private val ids = AtomicInteger()
    @Volatile private var ready = false
    private val pending = ArrayList<String>()
    private val main = Handler(Looper.getMainLooper())
    /** Callbacks of [prompt]s still being spoken, by utterance id. */
    private val promptDone = HashMap<String, () -> Unit>()
    /** Utterances being synthesized for the glasses, by utterance id. */
    private val glassesFiles = ConcurrentHashMap<String, File>()
    /** elapsedRealtime until which this Speaker's own speech is playing on the glasses. */
    @Volatile private var glassesUntil = 0L

    /** While true (e.g. listening to the microphone) everything except URGENT is suppressed. */
    @Volatile var suppressed = false

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) return
        val r = tts.setLanguage(Locale.TAIWAN)
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
            tts.setLanguage(Locale.CHINESE)
        }
        tts.setSpeechRate(1.15f)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                if (!sendToGlasses(utteranceId)) finishPrompt(utteranceId)
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = abandon(utteranceId)
            override fun onStop(utteranceId: String?, interrupted: Boolean) = abandon(utteranceId)
        })
        synchronized(pending) {
            ready = true
            pending.forEach { say(it, TextToSpeech.QUEUE_ADD) }
            pending.clear()
        }
    }

    fun speak(text: String, priority: Priority = Priority.NORMAL) {
        if (suppressed && priority != Priority.URGENT) return
        synchronized(pending) {
            if (!ready) {
                if (priority != Priority.LOW) pending += text
                return
            }
        }
        when (priority) {
            Priority.URGENT -> say(text, TextToSpeech.QUEUE_FLUSH)
            Priority.NORMAL -> say(text, TextToSpeech.QUEUE_ADD)
            Priority.LOW -> if (!isSpeaking()) say(text, TextToSpeech.QUEUE_ADD)
        }
    }

    /**
     * Asks the user something (e.g. 「你想去哪裡？」), interrupting whatever is playing, and runs
     * [onDone] on the main thread once it has been said, so listening starts only after the question
     * (the microphone must not hear it). Also runs if speech fails, is stopped, or takes too long.
     */
    fun prompt(text: String, onDone: () -> Unit) {
        val id = "p${ids.incrementAndGet()}"
        var called = false
        val once: () -> Unit = { main.post { if (!called) { called = true; onDone() } } }
        if (!ready) { once(); return }
        synchronized(promptDone) { promptDone[id] = once }
        val onGlasses = GlassesAudio.connected
        if (onGlasses) sayOnGlasses(text, flush = true, id = id)
        else tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
        // Safety net: some engines never report the end of an utterance. The glasses add
        // synthesis + network time, so they get longer.
        main.postDelayed({ finishPrompt(id) }, if (onGlasses) GLASSES_PROMPT_TIMEOUT_MS else PROMPT_TIMEOUT_MS)
    }

    private fun finishPrompt(id: String?) {
        val cb = synchronized(promptDone) { promptDone.remove(id ?: return) } ?: return
        cb()
    }

    fun stop() {
        tts.stop()
        clearGlassesFiles()
        if (SystemClock.elapsedRealtime() < glassesUntil) {
            glassesUntil = 0L
            GlassesAudio.stop()
        }
    }

    fun shutdown() = tts.shutdown()

    private companion object {
        const val TAG = "ClearPath"
        const val PROMPT_TIMEOUT_MS = 4_000L
        const val GLASSES_PROMPT_TIMEOUT_MS = 10_000L
        /** After a prompt has played on the glasses, wait this much before listening (speaker tail). */
        const val GLASSES_PROMPT_MARGIN_MS = 200L
    }

    private fun isSpeaking(): Boolean =
        tts.isSpeaking || glassesFiles.isNotEmpty() || SystemClock.elapsedRealtime() < glassesUntil

    private fun say(text: String, mode: Int) {
        val id = "u${ids.incrementAndGet()}"
        if (GlassesAudio.connected) sayOnGlasses(text, flush = mode == TextToSpeech.QUEUE_FLUSH, id = id)
        else tts.speak(text, mode, null, id)
    }

    // ---- Glasses speaker ----------------------------------------------------------------------

    private fun sayOnGlasses(text: String, flush: Boolean, id: String) {
        if (flush) {
            tts.stop()                  // drop utterances still being synthesized
            clearGlassesFiles()
            glassesUntil = 0L
            GlassesAudio.stop()         // and whatever the glasses still have queued
        }
        val file = File(cacheDir, "tts_$id.wav")
        glassesFiles[id] = file
        if (tts.synthesizeToFile(text, null, file, id) != TextToSpeech.SUCCESS) {
            glassesFiles.remove(id)
            file.delete()
            finishPrompt(id)
        }
    }

    /** Synthesis of [id] finished: send it to the glasses. False if [id] was not for the glasses. */
    private fun sendToGlasses(id: String?): Boolean {
        val file = glassesFiles.remove(id ?: return false) ?: return false
        try {
            val pcm = WavPcm.toMonoPcm(file.readBytes(), Esp32Protocol.AUDIO_SAMPLE_RATE)
            val ms = if (pcm != null) GlassesAudio.play(pcm) else -1L
            if (ms < 0) {
                Log.w(TAG, "Could not play utterance on the glasses (format or link)")
                finishPrompt(id)
            } else {
                glassesUntil = maxOf(glassesUntil, SystemClock.elapsedRealtime() + ms)
                main.postDelayed({ finishPrompt(id) }, ms + GLASSES_PROMPT_MARGIN_MS)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not read synthesized speech", e)
            finishPrompt(id)
        } finally {
            file.delete()
        }
        return true
    }

    private fun abandon(id: String?) {
        glassesFiles.remove(id ?: return)?.delete()
        finishPrompt(id)
    }

    private fun clearGlassesFiles() {
        glassesFiles.values.forEach { it.delete() }
        glassesFiles.clear()
    }
}
