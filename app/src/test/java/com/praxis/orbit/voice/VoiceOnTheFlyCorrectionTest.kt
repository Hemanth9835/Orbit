package com.praxis.orbit.voice

import com.praxis.orbit.execution.ContactMatch
import com.praxis.orbit.execution.InnerCircleContactCorrector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceOnTheFlyCorrectionTest {

    private val realContacts = listOf(
        ContactMatch("Purnank Praxis", "+919800000001"),
        ContactMatch("Madhur Das", "+919800000002"),
        ContactMatch("Mredhul", "+919999999999"),
        ContactMatch("Vinayak", "+919811122233")
    )

    @Test
    fun `contact corrector never rewrites mid-sentence Park or Matri into unrelated contacts`() {
        val parkResult = InnerCircleContactCorrector.correctTranscriptWithContacts(
            transcript = "can you find whiteboard image in the gallery itself its almost 15 to 20 days Park click for Transformer architecture",
            knownContacts = realContacts
        )
        assertFalse(
            "Expected Park NOT to morph into Purnank Praxis: ${parkResult.correctedText}",
            parkResult.correctedText.contains("Purnank", ignoreCase = true)
        )

        val matriResult = InnerCircleContactCorrector.correctTranscriptWithContacts(
            transcript = "none of 10 Matri matches through that",
            knownContacts = realContacts
        )
        assertFalse(
            "Expected Matri NOT to morph into Madhur Das: ${matriResult.correctedText}",
            matriResult.correctedText.contains("Madhur", ignoreCase = true)
        )

        // Genuine cued and strong phonetic contact matches MUST keep working
        val cued = InnerCircleContactCorrector.correctTranscriptWithContacts(
            transcript = "call Riddell at 8 pm",
            knownContacts = realContacts
        )
        assertTrue("Expected Mredhul in '${cued.correctedText}'", cued.correctedText.contains("Mredhul"))

        val strongMidSentence = InnerCircleContactCorrector.correctTranscriptWithContacts(
            transcript = "Check whether Maridul is there or not",
            knownContacts = realContacts
        )
        assertTrue(
            "Expected Mredhul in '${strongMidSentence.correctedText}'",
            strongMidSentence.correctedText.contains("Mredhul")
        )
    }

    @Test
    fun `n-best beam reranker picks days back, images, and usually write over corrupted beam 1`() {
        val beams1 = listOf(
            "can you find whiteboard image on in the gallery itself its almost 15 to 20 days Park click for Transformer architecture or something notes around that",
            "can you find whiteboard image on in the gallery itself its almost 15 to 20 days Park click for Transformer architecture something notes around that",
            "can you find whiteboard image on in the gallery itself its almost 15 to 20 days back click for Transformer architecture something notes around that"
        )
        val picked1 = VoiceTranscriptNormalizer.selectBestBeam(beams1)
        assertTrue("Expected beam with 'days back', got: $picked1", picked1.contains("days back"))
        assertFalse(picked1.contains("days Park"))

        val beams2 = listOf(
            "no I went to that place for a trip so there will be almost near to 50 to 100 mhz I click in that similar place or location",
            "no I went to that place for a trip so there will be almost near to 50 to 100 images I click in that similar place or location"
        )
        assertTrue(VoiceTranscriptNormalizer.selectBestBeam(beams2).contains("50 to 100 images"))

        val beams3 = listOf(
            "it's about the whiteboard in which I usely right with the marker or something",
            "it's about the whiteboard in which I usually write with the marker or something"
        )
        assertTrue(VoiceTranscriptNormalizer.selectBestBeam(beams3).contains("usually write"))

        val beams4 = listOf(
            "yeah so help me with the photographs from the gallery and looking for I have went to Manali somehow around 11.5 us bag",
            "yeah so help me with the photographs from the gallery and looking for I have went to Manali somehow around 11.5 us back",
            "yeah so help me with the photographs from the gallery and looking for I have went to Manali somehow around 11.5 years back"
        )
        val picked4 = VoiceTranscriptNormalizer.normalizeFromBeams(beams4)
        assertTrue("Expected 'around 1.5 years back', got: $picked4", picked4.contains("around 1.5 years back"))
    }

    @Test
    fun `normalizer fixes real Indian-English ASR corruptions without harming valid prose`() {
        assertEquals(
            "it's not in the vault it's in the gallery itself",
            VoiceTranscriptNormalizer.normalize("it's not in the world it's in the gallery itself")
        )
        // Non-media sentence keeps "in the world" untouched
        assertEquals(
            "you are the best in the world",
            VoiceTranscriptNormalizer.normalize("you are the best in the world")
        )
        assertEquals(
            "no I don't need that access for now",
            VoiceTranscriptNormalizer.normalize("no I don't need that exercise of now")
        )
        assertEquals(
            "none of them match",
            VoiceTranscriptNormalizer.normalize("none of 10 Matri matches through that")
        )
        assertEquals(
            "15 to 20 days back",
            VoiceTranscriptNormalizer.normalize("15 to 20 days Park")
        )
        assertEquals(
            "I am going to gym at around 6 pm",
            VoiceTranscriptNormalizer.normalize("I am going to Jain act around 6 pm")
        )
        assertEquals(
            "could you show me daily recent photos through my camera",
            VoiceTranscriptNormalizer.normalize("could you show me Delhi a recent photos in my true camera")
        )
        assertEquals(
            "prep for ML and SQL deep learning interview",
            VoiceTranscriptNormalizer.normalize("prep for milliliters and equal deep learning interview")
        )
        assertEquals(
            "thank you bye take care",
            VoiceTranscriptNormalizer.normalize("thank you bye take a deep")
        )
        assertTrue(VoiceTranscriptNormalizer.isVisualMatchRejection("none of them match"))
        assertTrue(VoiceTranscriptNormalizer.isVisualMatchRejection("this is not one which I am looking for"))
        assertFalse(VoiceTranscriptNormalizer.isVisualMatchRejection("show me photos from Manali"))
    }
}
