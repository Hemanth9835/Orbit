package com.praxis.orbit.input

import android.speech.SpeechRecognizer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechEndpointPolicyTest {

    @Test
    fun `salvages partial transcript on recoverable endpointing errors`() {
        assertTrue(SpeechInputManager.shouldSalvagePartialOnError(SpeechRecognizer.ERROR_NO_MATCH, "show Manali photos"))
        assertTrue(SpeechInputManager.shouldSalvagePartialOnError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT, "remind me at 8"))
        assertTrue(SpeechInputManager.shouldSalvagePartialOnError(SpeechRecognizer.ERROR_CLIENT, "call Vinayak"))
        assertTrue(SpeechInputManager.shouldSalvagePartialOnError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY, "what is left"))
    }

    @Test
    fun `does not salvage blank partials or fatal permission errors`() {
        assertFalse(SpeechInputManager.shouldSalvagePartialOnError(SpeechRecognizer.ERROR_NO_MATCH, "   "))
        assertFalse(SpeechInputManager.shouldSalvagePartialOnError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS, "hello"))
        assertFalse(SpeechInputManager.shouldSalvagePartialOnError(SpeechRecognizer.ERROR_AUDIO, "hello"))
    }

    @Test
    fun `client-side auto-stop timers prevent 33s listening hangs`() {
        assertTrue(SpeechInputManager.PARTIAL_SILENCE_STOP_MS in 1_000L..2_500L)
        assertTrue(SpeechInputManager.NO_SPEECH_TIMEOUT_MS in 4_000L..8_000L)
        assertTrue(SpeechInputManager.MAX_UTTERANCE_MS <= 20_000L)
        assertTrue(SpeechInputManager.STOP_WATCHDOG_MS <= 2_000L)
    }

    @Test
    fun `falls back to Whisper on server disconnect and dead silent NO_MATCH`() {
        // Code 11 = ERROR_SERVER_DISCONNECTED seen in live log
        assertTrue(SpeechInputManager.shouldFallbackToWhisper(11, 0, -10f, false))
        // Dead ON_DEVICE recognizer: code 7 with zero RMS & zero partials
        assertTrue(SpeechInputManager.shouldFallbackToWhisper(SpeechRecognizer.ERROR_NO_MATCH, 0, -10f, false))
        // Heard speech for 18s yet zero partials and code 7
        assertTrue(SpeechInputManager.shouldFallbackToWhisper(SpeechRecognizer.ERROR_NO_MATCH, 0, 5.0f, true))
        // Normal silence with valid RMS callbacks and no speech doesn't needlessly thrash
        assertFalse(SpeechInputManager.shouldFallbackToWhisper(SpeechRecognizer.ERROR_NO_MATCH, 0, 1.5f, false))
    }
}
