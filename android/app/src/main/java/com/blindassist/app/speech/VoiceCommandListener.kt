package com.blindassist.app.speech

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Speech-to-text for voice commands, using Android's built-in recogniser for now.
 * The proposal targets on-device Whisper tiny; this is the stand-in until that is integrated.
 * Must be created and used on the main thread.
 */
class VoiceCommandListener(
    context: Context,
    private val callback: Callback,
) {
    interface Callback {
        fun onListeningChanged(listening: Boolean)
        fun onText(text: String)
        fun onFailure(message: String)
    }

    private val recognizer: SpeechRecognizer? =
        if (SpeechRecognizer.isRecognitionAvailable(context)) SpeechRecognizer.createSpeechRecognizer(context) else null

    var listening = false
        private set

    private val handler = Handler(Looper.getMainLooper())
    private var retriesLeft = 0

    init {
        recognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onResults(results: Bundle?) {
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (text.isNullOrBlank()) {
                    // An empty result is the same as "no match": try again before bothering the user.
                    if (listening && VoiceRetryPolicy.shouldRetry(SpeechRecognizer.ERROR_NO_MATCH, retriesLeft)) {
                        retriesLeft--
                        scheduleRetry()
                        return
                    }
                    setListening(false)
                    callback.onFailure("沒有聽清楚，請再說一次")
                } else {
                    setListening(false)
                    callback.onText(text)
                }
            }

            override fun onError(error: Int) {
                if (listening && VoiceRetryPolicy.shouldRetry(error, retriesLeft)) {
                    retriesLeft--
                    scheduleRetry()
                    return
                }
                setListening(false)
                callback.onFailure(
                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "沒有聽清楚，請再說一次"
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "語音辨識需要網路連線"
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "需要麥克風權限"
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "語音辨識忙碌中，請稍後再試"
                        else -> "語音辨識失敗，請再試一次"
                    }
                )
            }
        })
    }

    fun start() {
        val r = recognizer ?: return callback.onFailure("這支手機沒有語音辨識服務")
        if (listening) return
        retriesLeft = VoiceRetryPolicy.MAX_RETRIES
        setListening(true)
        r.startListening(buildIntent())
    }

    fun cancel() {
        // Stop any pending retry first, so the recogniser's own cancel callback cannot restart it.
        retriesLeft = 0
        handler.removeCallbacksAndMessages(null)
        recognizer?.cancel()
        setListening(false)
    }

    fun destroy() {
        handler.removeCallbacksAndMessages(null)
        recognizer?.destroy()
    }

    private fun buildIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-TW")
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
    }

    /** Restart listening after a short pause; the button keeps showing 「聆聽中…」 meanwhile. */
    private fun scheduleRetry() {
        handler.removeCallbacksAndMessages(null)
        recognizer?.cancel()
        handler.postDelayed({
            if (listening) recognizer?.startListening(buildIntent())
        }, VoiceRetryPolicy.RETRY_DELAY_MS)
    }

    private fun setListening(value: Boolean) {
        if (listening == value) return
        listening = value
        callback.onListeningChanged(value)
    }
}
