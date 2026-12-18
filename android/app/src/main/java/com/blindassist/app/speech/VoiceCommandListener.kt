package com.blindassist.app.speech

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Speech-to-text for voice commands, using Android's built-in recogniser for now.
 * The proposal targets on-device Whisper tiny; this is the stand-in until that is integrated.
 * Must be created and used on the main thread.
 */
class VoiceCommandListener(
    private val context: Context,
    private val callback: Callback,
) {
    interface Callback {
        fun onListeningChanged(listening: Boolean)
        fun onText(text: String)
        fun onFailure(message: String)
    }

    private var recognizer: SpeechRecognizer? = createRecognizer()

    /**
     * Prefers the Google app's (online) recogniser. On some phones the default is Google's on-device
     * "Speech Recognition & Synthesis" (com.google.android.tts), which fails with ERROR_CLIENT (5)
     * when its zh-TW language pack is not downloaded (logcat: SodaSpeechRecognizer "Failed to get
     * language pack of required locale: error 12"). Falls back to the phone's default.
     */
    private fun createRecognizer(): SpeechRecognizer? {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) return null
        val google = try {
            context.packageManager
                .queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
                .map { it.serviceInfo }
                .firstOrNull { it.packageName == GOOGLE_APP }
                ?.let { ComponentName(it.packageName, it.name) }
        } catch (e: Exception) {
            null
        }
        android.util.Log.i("ClearPath", "Speech recognizer: ${google ?: "phone default"}")
        return if (google != null) SpeechRecognizer.createSpeechRecognizer(context, google)
        else SpeechRecognizer.createSpeechRecognizer(context)
    }

    var listening = false
        private set

    private val handler = Handler(Looper.getMainLooper())
    private var retriesLeft = 0

    private val listener: RecognitionListener = object : RecognitionListener {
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
                android.util.Log.w("ClearPath", "Speech recognizer error $error (retries left $retriesLeft, listening $listening)")
                // After cancel() the recogniser still reports ERROR_CLIENT (5); the user stopped it on
                // purpose, so there is nothing to say.
                if (!listening) return
                if (listening && VoiceRetryPolicy.shouldRetry(error, retriesLeft)) {
                    retriesLeft--
                    // ERROR_CLIENT usually means the recogniser itself is stuck (e.g. after being cut
                    // off by other audio); cancelling it is not enough, a fresh one is needed.
                    scheduleRetry(fresh = error == SpeechRecognizer.ERROR_CLIENT)
                    return
                }
                setListening(false)
                callback.onFailure(
                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "沒有聽清楚，請再說一次"
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "語音辨識需要網路連線"
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "需要麥克風權限"
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "語音辨識忙碌中，請稍後再試"
                        // The code tells which failure it was (e.g. 5 client, 11 server disconnected).
                        else -> "語音辨識失敗（代碼 $error），請再試一次"
                    }
                )
            }
        }

    init {
        recognizer?.setRecognitionListener(listener)
    }

    fun start() {
        val r = recognizer ?: return callback.onFailure("這支手機沒有語音辨識服務")
        if (listening) return
        retriesLeft = VoiceRetryPolicy.MAX_RETRIES
        setListening(true)
        r.startListening(buildIntent())
    }

    /** Read end of the pipe that feeds [recognizeRecorded] audio to the recogniser. */
    private var audioPipe: ParcelFileDescriptor? = null

    /**
     * Recognises audio that was already recorded elsewhere (the glasses' microphone) instead of
     * listening to the phone's microphone. [pcm] is 16-bit LE mono at [sampleRate]. Needs Android 13+
     * (RecognizerIntent.EXTRA_AUDIO_SOURCE); the result arrives via onText / onFailure as usual.
     */
    fun recognizeRecorded(pcm: ByteArray, sampleRate: Int) {
        val r = recognizer ?: return callback.onFailure("這支手機沒有語音辨識服務")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return callback.onFailure("需要 Android 13 以上，才能辨識眼鏡錄到的聲音")
        }
        if (listening) return
        val (readEnd, writeEnd) = ParcelFileDescriptor.createPipe()
        audioPipe = readEnd
        retriesLeft = 0   // the audio can only be read once
        setListening(true)
        r.startListening(buildIntent().apply {
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readEnd)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, sampleRate)
        })
        Thread({
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use {
                    it.write(pcm)
                    it.write(ByteArray(sampleRate * 2))   // 1 s of silence: lets it hear the end of speech
                }
            } catch (e: Exception) {
                // The recogniser finished or was cancelled before reading everything.
            }
        }, "recorded-audio").start()
    }

    private fun closeAudioPipe() {
        try { audioPipe?.close() } catch (_: Exception) {}
        audioPipe = null
    }

    /**
     * The user says they have finished talking (pressed the button again): stop recording and
     * recognise what was said so far. Unlike [cancel], the result still arrives via onText.
     */
    fun finish() {
        if (!listening) return
        retriesLeft = 0
        handler.removeCallbacksAndMessages(null)
        recognizer?.stopListening()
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
    private fun scheduleRetry(fresh: Boolean = false) {
        handler.removeCallbacksAndMessages(null)
        if (fresh) {
            recognizer?.destroy()
            recognizer = createRecognizer()?.also { it.setRecognitionListener(listener) }
        } else {
            recognizer?.cancel()
        }
        handler.postDelayed({
            if (listening) recognizer?.startListening(buildIntent())
        }, VoiceRetryPolicy.RETRY_DELAY_MS)
    }

    private companion object {
        const val GOOGLE_APP = "com.google.android.googlequicksearchbox"
    }

    private fun setListening(value: Boolean) {
        if (!value) closeAudioPipe()
        if (listening == value) return
        listening = value
        callback.onListeningChanged(value)
    }
}
