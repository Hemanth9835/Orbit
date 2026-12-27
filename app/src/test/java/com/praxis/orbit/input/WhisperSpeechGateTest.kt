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
    @Test fun rejectBreathDescriptionsOnlyInsideLabels() {
        assertEquals("", WhisperNoiseLabels.strip("(breathing deeply)"))
        assertEquals("Nearly done.", WhisperNoiseLabels.strip("(breathing heavily) Nearly done."))
        assertEquals("I am breathing deeply", WhisperNoiseLabels.strip("I am breathing deeply"))
    }

    @Test fun weakArticleButNotShortReplies() {
        assertTrue(DirectSpeech.fragment("The.", 9))
        for (word in listOf("No", "Yes", "Stop", "7", "Nearly done", "The bus"))
            assertFalse(DirectSpeech.fragment(word, 6))
    }
    @Test fun suppressRumbleAndPreserveLiveAudio() {
        val pcm = FloatArray(36 * 1536) { 0.2f }
        val out = DirectSpeech.prepare(pcm, 18)
        assertEquals(27 * 1536, out.size)
        assertTrue(out.all { it == 0f })
        assertTrue(pcm.all { it == 0.2f })
        val speech = DirectSpeech.prepare(FloatArray(16000) { kotlin.math.sin(it * 0.1).toFloat() }, 0)
        assertTrue(speech.any { it > 0.6f })
        assertTrue(speech.all { kotlin.math.abs(it) <= 0.98f })
    }
    @Test fun numericAgreement() {
        assertEquals("407", DirectSpeech.sensitive("Bus four zero seven."))
        assertEquals("407", DirectSpeech.sensitive("Bus 407."))
        assertNotEquals("407", DirectSpeech.sensitive("1,4,0,7"))
        assertNotEquals(DirectSpeech.sensitive("six fifteen"), DirectSpeech.sensitive("six fifty"))
    }
    @Test fun preserveNegationAndCorrection() {
        assertNotEquals(DirectSpeech.sensitive("not the report"), DirectSpeech.sensitive("the report"))
        assertNotEquals(DirectSpeech.sensitive("Thursday, sorry, Tuesday"), DirectSpeech.sensitive("Thursday"))
        assertEquals("", DirectSpeech.sensitive("The garden looks peaceful today."))
    }
    @Test fun preferSupportedNameOnlyWithStableContext() {
        val good = "I ran into Shreya near the metro"
        val bad = "I ran into Straya near the metro"
        assertTrue(DirectReview.review(bad))
        assertEquals(good, DirectReview.choose(bad, good))
        assertEquals(bad, DirectReview.choose(bad, "I saw Shreya at the cinema"))
        assertEquals(good, DirectReview.choose(good, bad))
    }
    @Test fun preservePronounsAndRestoreDroppedSubject() {
        val full = "Arjun shared his notes with Vaishnavi"
        assertEquals(full, DirectReview.choose("shared his notes with Vaishnavi", full))
        assertEquals("I met Nehaa yesterday", DirectReview.choose("I met Nehaa yesterday", "I met Neha yesterday"))
        val pronoun = "He shared his notes with Vaishnavi"
        assertEquals(pronoun, DirectReview.choose(pronoun, full))
        assertEquals("I met Mira yesterday", DirectReview.choose("I met Mira yesterday", "I met Meera yesterday"))
    }
    @Test fun rejectAgreementOnSuspiciousNumbers() {
        for (s in listOf("Go 8", "Platform for, actually platform 6", "My code is", "1,4,0,7")) {
            assertTrue(DirectReview.review(s))
            assertNull(DirectReview.choose(s, s))
        }
    }
    @Test fun allowEquivalentAndRejectDifferentNumbers() {
        assertEquals("Room 208", DirectReview.choose("Room 208", "Room two zero eight"))
        assertNull(DirectReview.choose("Room 208", "Room 28"))
        assertNull(DirectReview.choose("Room 208", "208"))
        assertNull(DirectReview.choose("Cost 3.50", "Cost 350"))
        assertEquals("I waited for you", DirectReview.choose("I waited for you", "I waited for you"))
    }
    @Test fun retainCorrectionAndNegation() {
        assertNull(DirectReview.choose("We need 15, not 50", "We need 15, 50"))
        assertNull(DirectReview.choose("I meant Monday", "Monday"))
        assertNull(DirectReview.choose("I didn’t go", "I did go"))
        assertFalse(DirectReview.review("The sun is shining."))
    }
    @Test fun distinguishRejectionReasons() {
        assertEquals("same_words", DirectReview.compare("I met Kavya", "I met Kavya.").reason)
        assertEquals("value_agreement", DirectReview.compare("Bus 407", "Bus four zero seven").reason)
        assertEquals("value_conflict", DirectReview.compare("Bus 407", "Bus 47").reason)
        assertEquals("no_single_name", DirectReview.compare("I met Shreya", "I met a friend").reason)
    }
    @Test fun recognizeNameAfterAnExtraArticle() {
        val good = "I spoke with Vaishnavi"
        assertEquals(good, DirectReview.choose("I spoke with the Vaishnam", good))
        assertEquals("name_match", DirectReview.compare("Meet with Straya", "Meet with Shreya").reason)
    }
    @Test fun retryOnlyNameContexts() {
        assertTrue(DirectReview.retryName("I ran it to Strayer near the metro"))
        assertFalse(DirectReview.retryName("Kavya and Nikhil met today"))
        assertFalse(DirectReview.retryName("I met him at 7"))
        assertFalse(DirectReview.retryName("I shared my room number"))
    }
    @Test fun slowerClipPreservesSourceAndBounds() {
        val pcm = floatArrayOf(0f, 1f, -1f, 0f, 0.8f, 0f, -1f, 0f, 1f, 0f, 0f, 0f, 0f)
        val slow = DirectReview.slower(pcm)
        assertTrue(slow.size > pcm.size)
        assertTrue(slow.all { it in -1f..1f })
        assertEquals(1f, pcm[1], 0f)
    }
    @Test fun doNotReplaceKnownNameOrPronoun() {
        assertEquals("protected_word", DirectReview.compare("I met Aditi today", "I met Arjun today").reason)
        assertEquals("protected_word", DirectReview.compare("I saw him today", "I saw Kiran today").reason)
    }
}
