package com.praxis.orbit.input

import org.junit.Assert.*
import org.junit.Test

class WhisperSpeechGateTest {
    @Test fun quietModulationWaitsForSilero() {
        val g = WhisperSpeechGate()
        repeat(12) { g.observe(0.0004f, false) }
        for (rms in listOf(0.0020f, 0.0032f, 0.0022f)) g.observe(rms, false)
        assertFalse(g.started)
        g.observe(0.0022f, true)
        assertEquals("silero", g.onset)
    }

    @Test fun rejectNoiseClickAndConstantHum() {
        val g = WhisperSpeechGate()
        repeat(10) { g.observe(0.0004f, false) }
        g.observe(0.0416f, false)
        g.observe(0.0004f, false)
        repeat(90) { g.observe(0.003f, false) }
        assertFalse(g.started)
    }

    @Test fun immediateSpeechAndShortPause() {
        val g = WhisperSpeechGate()
        g.observe(0.001f, true)
        assertEquals("silero", g.onset)
        repeat(14) { g.observe(0f, false) }
        assertFalse(g.finished)
        repeat(21) { g.observe(0.004f, true) }
        repeat(6) { g.observe(0f, false) }
        assertFalse(g.finished)
        g.observe(0f, false)
        assertTrue(g.finished)
    }

    @Test fun fluctuatingNoiseCannotExtendConfirmedSpeech() {
        val g = WhisperSpeechGate()
        repeat(23) { g.observe(0.01f, true) }
        repeat(13) { g.observe(if (it % 2 == 0) 0.005f else 0.003f, false) }
        assertTrue(g.finished)
    }

    @Test fun guardedCallAllowsRepeatedPausesAndEndsOnSilence() {
        val g = WhisperSpeechGate(guardedCall = true)
        for (blocks in listOf(24, 12, 9)) {
            repeat(blocks) { g.observe(0.02f, true) }
            repeat(17) {
                g.observe(0f, false)
                assertFalse(g.finished)
            }
        }
        g.observe(0f, false)
        assertTrue(g.finished)
    }

    @Test fun singleSpeechBlockCannotHoldMicIndefinitely() {
        val g = WhisperSpeechGate()
        g.observe(0.02f, true)
        repeat(18) { g.observe(0f, false) }
        assertTrue(g.finished)
    }

    @Test fun shortFragmentSurvivesPauseAndResumes() {
        val g = WhisperSpeechGate()
        repeat(14) { g.observe(0.02f, true) }
        repeat(16) { g.observe(0f, false) }
        assertFalse(g.finished)
        repeat(12) { g.observe(0.02f, true) }
        repeat(7) { g.observe(0f, false) }
        assertTrue(g.finished)
    }

    @Test fun decoderGetsQuietTailWithoutExtraMicTime() {
        val g = WhisperSpeechGate()
        repeat(12) { g.observe(0.02f, true) }
        repeat(6) { g.observe(0f, false) }
        repeat(13) { g.observe(0.02f, true) }
        assertEquals(0, g.decoderPaddingSamples(16000))
        repeat(7) { g.observe(0f, false) }
        assertTrue(g.finished)
        assertEquals(3072, g.decoderPaddingSamples(16000))
        repeat(4) { g.observe(0f, false) }
        assertEquals(0, g.decoderPaddingSamples(16000))
    }

    @Test fun energyLeadInCannotShortenPauseForShortSpeech() {
        val g = WhisperSpeechGate()
        repeat(13) { g.observe(if (it % 2 == 0) 0.008f else 0.004f, false) }
        repeat(11) { g.observe(0.02f, true) }
        assertEquals(11, g.activeBlocks)
        repeat(14) { g.observe(0f, false) }
        assertFalse(g.finished)
        repeat(12) { g.observe(0.02f, true) }
        repeat(7) { g.observe(0f, false) }
        assertTrue(g.finished)
    }

    @Test fun modulatedBuzzDoesNotStartOrMaskSpeech() {
        val g = WhisperSpeechGate()
        repeat(235) { g.observe(if (it % 2 == 0) 0.02f else 0.004f, false) }
        assertFalse(g.started)
        repeat(24) { g.observe(0.015f, true) }
        repeat(13) { g.observe(0.008f, false) }
        assertTrue(g.finished)
        assertEquals(0, g.decoderPaddingSamples(16000))
    }

    @Test fun annotationsRemovedWithoutSuppressingSpeech() {
        for (label in listOf("(clippers buzzing)", "[SOUND]", "[static]", "[wind noise] (buzzing)")) {
            assertTrue(WhisperNoiseLabels.strip(label).isBlank())
        }
        assertEquals("call Maya", WhisperNoiseLabels.strip("[static] call Maya"))
        assertEquals("play music", WhisperNoiseLabels.strip("play music"))
        assertEquals("(call Maya)", WhisperNoiseLabels.strip("(call Maya)"))
    }

    @Test fun longClauseAlsoWaitsForASecondPhrase() {
        val g = WhisperSpeechGate()
        repeat(25) { g.observe(0.01f, true) }
        repeat(12) { g.observe(0f, false) }
        assertFalse(g.finished)
        repeat(18) { g.observe(0.01f, true) }
        repeat(7) { g.observe(0f, false) }
        assertTrue(g.finished)
    }

    @Test fun kitchenAndPriorFalseLabels() {
        listOf("(mumbling)", "[sound of a car]", "*Tires screech*", "(clears throat)",
            "*Door*", "*Intense Music*", "(sizzling)", "[dishes clattering]").forEach {
            assertTrue(WhisperNoiseLabels.strip(it).isBlank())
        }
        assertEquals("The soup is ready", WhisperNoiseLabels.strip("(sizzling) The soup is ready"))
    }

    @Test fun enrollmentAndInvalidVoiceVectors() {
        assertTrue(VoiceMatch.enrollment("Please learn my voice for this call."))
        assertFalse(VoiceMatch.enrollment("The TV is on"))
        val a = floatArrayOf(1f, 0f)
        assertTrue(VoiceMatch.score(a, a) > VoiceMatch.MIN_SCORE)
        for (b in listOf(floatArrayOf(0f, 1f), floatArrayOf(0f, 0f), floatArrayOf(Float.NaN, 2f), floatArrayOf())) {
            assertTrue(VoiceMatch.score(a, b) < VoiceMatch.MIN_SCORE)
        }
    }

    @Test fun boundedGainAndMissingSilero() {
        val g = WhisperSpeechGate()
        assertEquals(6f, g.gain(0.01f), 0.01f)
        assertEquals(1f, g.gain(0.95f), 0.01f)
        repeat(2) { g.observe(0.006f, null) }
        assertTrue(g.started)
    }
}
