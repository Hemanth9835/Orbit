package com.praxis.orbit.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class PhaseEVoiceTest {

    @Test
    fun `normalizes Hinglish and spoken rupee phrases`() {
        assertEquals("Paid ₹500 tomorrow", VoiceTranscriptNormalizer.normalize("Paid rupees 500 kal"))
        assertEquals("Set alarm today", VoiceTranscriptNormalizer.normalize("Set alarm aaj"))
    }
}
