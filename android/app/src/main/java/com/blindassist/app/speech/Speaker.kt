package com.blindassist.app.speech

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/** Text-to-speech output through the phone / Bluetooth earphone. Safe to call from any thread. */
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
    private val ids = AtomicInteger()
    @Volatile private var ready = false
    private val pending = ArrayList<String>()
    private val main = Handler(Looper.getMainLooper())
    /** Callbacks of [prompt]s still being spoken, by utterance id. */
    private val promptDone = HashMap<String, () -> Unit>()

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
            override fun onDone(utteranceId: String?) = finishPrompt(utteranceId)
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = finishPrompt(utteranceId)
            override fun onStop(utteranceId: String?, interrupted: Boolean) = finishPrompt(utteranceId)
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
            Priority.LOW -> if (!tts.isSpeaking) say(text, TextToSpeech.QUEUE_ADD)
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
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
        // Safety net: some engines never report the end of an utterance.
        main.postDelayed({ finishPrompt(id) }, PROMPT_TIMEOUT_MS)
    }

    private fun finishPrompt(id: String?) {
        val cb = synchronized(promptDone) { promptDone.remove(id ?: return) } ?: return
        cb()
    }

    fun stop() = tts.stop()

    fun shutdown() = tts.shutdown()

    private companion object {
        const val PROMPT_TIMEOUT_MS = 4_000L
    }

    private fun say(text: String, mode: Int) {
        tts.speak(text, mode, null, "u${ids.incrementAndGet()}")
    }
}
