package com.blindassist.app.speech

import android.speech.SpeechRecognizer

/**
 * Decides whether a failed recognition should silently be tried again.
 *
 * In the 2026-10-22 screen recording the built-in recogniser failed twice
 * ("語音辨識失敗，請再試一次") before the third attempt worked. A user who cannot see the
 * screen should not have to notice that and press the button again, so transient failures
 * are retried automatically a couple of times. Errors that retrying cannot fix (no permission,
 * no network, recogniser busy) are reported straight away.
 */
object VoiceRetryPolicy {
    /** Automatic retries after the first failed attempt. */
    const val MAX_RETRIES = 2

    /** Pause before restarting, so the recogniser has finished tearing down the failed session. */
    const val RETRY_DELAY_MS = 350L

    fun shouldRetry(error: Int, retriesLeft: Int): Boolean {
        if (retriesLeft <= 0) return false
        return when (error) {
            SpeechRecognizer.ERROR_NO_MATCH,
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
            SpeechRecognizer.ERROR_CLIENT,
            SpeechRecognizer.ERROR_SERVER,
            SpeechRecognizer.ERROR_AUDIO,
            -> true
            else -> false
        }
    }
}
