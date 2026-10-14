package com.blindassist.app.speech

import android.content.Context
import android.speech.tts.TextToSpeech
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

    /** While true (e.g. listening to the microphone) everything except URGENT is suppressed. */
    @Volatile var suppressed = false

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) return
        val r = tts.setLanguage(Locale.TAIWAN)
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
            tts.setLanguage(Locale.CHINESE)
        }
        tts.setSpeechRate(1.15f)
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

    fun stop() = tts.stop()

    fun shutdown() = tts.shutdown()

    private fun say(text: String, mode: Int) {
        tts.speak(text, mode, null, "u${ids.incrementAndGet()}")
    }
}
