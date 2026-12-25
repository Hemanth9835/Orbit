package com.praxis.orbit.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TwoStageEndpointPolicyTest {
    @Test
    fun `two word prefixes allow a pause before the name or object`() {
        listOf("call my", "open the", "show me", "dial a").forEach {
            assertEquals(it, TwoStageEndpointPolicy.PATIENT_PAUSE_MS, TwoStageEndpointPolicy.requiredSilenceMs(it, 700L))
        }
        assertEquals(TwoStageEndpointPolicy.SHORT_PAUSE_MS, TwoStageEndpointPolicy.requiredSilenceMs("open maps", 700L))
    }


    @Test
    fun `cleanZipformerText formats all-caps streaming output and keeps acronyms`() {
        assertEquals(
            "Show my RC and PDF from the vault",
            TwoStageEndpointPolicy.cleanZipformerText("SHOW MY RC AND PDF FROM THE VAULT")
        )
        assertEquals(
            "I'm looking for ML and SQL notes",
            TwoStageEndpointPolicy.cleanZipformerText("I'M LOOKING FOR ML AND SQL NOTES")
        )
    }

    @Test
    fun `requiredSilenceMs adapts across quick commands, normal turns, and thinking pauses`() {
        assertEquals(TwoStageEndpointPolicy.SHORT_PAUSE_MS, TwoStageEndpointPolicy.requiredSilenceMs("cancel", 800L))
        assertEquals(TwoStageEndpointPolicy.SHORT_PAUSE_MS, TwoStageEndpointPolicy.requiredSilenceMs("call Mredhul", 1_100L))
        assertEquals(TwoStageEndpointPolicy.NORMAL_PAUSE_MS, TwoStageEndpointPolicy.requiredSilenceMs("show me Manali photos", 2_000L))
        assertEquals(TwoStageEndpointPolicy.PATIENT_PAUSE_MS, TwoStageEndpointPolicy.requiredSilenceMs("show me photos from around", 2_200L))
        assertEquals(TwoStageEndpointPolicy.PATIENT_PAUSE_MS, TwoStageEndpointPolicy.requiredSilenceMs("remind me tomorrow and", 2_400L))
    }

    @Test
    fun `needsWhisperRescore skips clear quick commands and rescues unclear or Hinglish turns`() {
        val quick = TwoStageEndpointPolicy.needsWhisperRescore("stop", speechDurationMs = 600L)
        assertFalse(quick.shouldRescore)

        val quickTwoWord = TwoStageEndpointPolicy.needsWhisperRescore("call Mredhul", speechDurationMs = 950L)
        assertFalse(quickTwoWord.shouldRescore)

        val multiWord = TwoStageEndpointPolicy.needsWhisperRescore(
            zipformerText = "show me recent photos from the gallery",
            speechDurationMs = 2_300L,
            ysProbs = floatArrayOf(-0.20f, -0.15f, -0.25f)
        )
        assertTrue(multiWord.shouldRescore)
        assertEquals("multi_word_indian_english", multiWord.reason)

        val shortLongSpeech = TwoStageEndpointPolicy.needsWhisperRescore(
            zipformerText = "hello there",
            speechDurationMs = 2_400L
        )
        assertTrue(shortLongSpeech.shouldRescore)
    }
}
