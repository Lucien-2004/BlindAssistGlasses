package com.blindassist.app

import android.speech.SpeechRecognizer
import com.blindassist.app.speech.VoiceRetryPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceRetryPolicyTest {
    @Test
    fun transientErrorsAreRetried() {
        listOf(
            SpeechRecognizer.ERROR_NO_MATCH,
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
            SpeechRecognizer.ERROR_CLIENT,
            SpeechRecognizer.ERROR_SERVER,
            SpeechRecognizer.ERROR_AUDIO,
        ).forEach { assertTrue("error $it should retry", VoiceRetryPolicy.shouldRetry(it, 1)) }
    }

    @Test
    fun errorsRetryingCannotFixAreReportedAtOnce() {
        listOf(
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS,
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
        ).forEach { assertFalse("error $it should not retry", VoiceRetryPolicy.shouldRetry(it, 2)) }
    }

    @Test
    fun stopsWhenNoRetriesLeft() {
        assertFalse(VoiceRetryPolicy.shouldRetry(SpeechRecognizer.ERROR_NO_MATCH, 0))
    }
}
