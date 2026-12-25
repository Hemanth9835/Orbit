package com.praxis.orbit.input

import com.praxis.orbit.call.OrbitCallController
import com.praxis.orbit.execution.ContactMatch
import com.praxis.orbit.execution.InnerCircleContactCorrector
import com.praxis.orbit.intelligence.ConfirmOnceActionGate
import com.praxis.orbit.intelligence.LiteRtGpuSLMEngine
import com.praxis.orbit.retrieval.PhoneContextQueryEngine
import com.praxis.orbit.retrieval.PhoneQueryKind
import com.praxis.orbit.voice.VoiceTranscriptNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AsrGerAndPhoneticTest {

    @Test
    fun `indian phonetic skeleton matches puffineet to Bhavneet and maridul to Mredhul`() {
        val bhavneet = InnerCircleContactCorrector.indianPhoneticSkeleton("Bhavneet")
        val puffineet = InnerCircleContactCorrector.indianPhoneticSkeleton("puffineet")
        assertEquals(bhavneet, puffineet)

        val mredhul = InnerCircleContactCorrector.indianPhoneticSkeleton("Mredhul")
        val maridul = InnerCircleContactCorrector.indianPhoneticSkeleton("Maridul")
        assertEquals(mredhul, maridul)

        val contacts = listOf(
            ContactMatch("Bhavneet Sandhu", "+919876543210"),
            ContactMatch("Vinayak", "+919811122233"),
            ContactMatch("Mredhul", "+919999999999")
        )
        val res = InnerCircleContactCorrector.correctTranscriptWithContacts(
            transcript = "not puffineet it is vinayak",
            knownContacts = contacts
        )
        assertTrue(
            "Expected Bhavneet Sandhu in phoneticHints: ${res.phoneticHints}",
            res.phoneticHints.any { it.displayName == "Bhavneet Sandhu" }
        )
        assertTrue(
            "Expected Vinayak in phoneticHints even when lowercase: ${res.phoneticHints}",
            res.phoneticHints.any { it.displayName == "Vinayak" }
        )
    }

    @Test
    fun `ger gate catches suspicious time 31, beam disagreement, and low confidence`() {
        val contacts = listOf(ContactMatch("Bhavneet Sandhu", "+919876543210"))
        val turn2 = AsrGerGate.assess(
            primaryText = "by 9:00 am I reach there so make me a reminder by 31 for that",
            alternatives = listOf(
                "by 9:00 am I reach there so make me a reminder by 31 for that",
                "by 9:00 am I reach there so make me a reminder by 8:30 for that"
            ),
            confidence = 0.54f,
            phoneticHints = contacts
        )
        assertTrue(turn2.shouldBypassBlindFastAction)
        assertTrue("suspicious_time_number" in turn2.triggers)
        assertTrue("beam_time_disagreement" in turn2.triggers)
        assertTrue("low_confidence" in turn2.triggers)

        val block = turn2.buildGerContextBlock()
        assertTrue(block.contains("N-Best ASR Beams:"))
        assertTrue(block.contains("by 8:30"))
        assertTrue(block.contains("Bhavneet Sandhu"))
    }

    @Test
    fun `clean high confidence single beam does not bypass fast path or bloat prompt`() {
        val clean = AsrGerGate.assess(
            primaryText = "Call Mredhul now",
            alternatives = listOf("Call Mredhul now"),
            confidence = 0.93f,
            phoneticHints = emptyList()
        )
        assertFalse(clean.shouldBypassBlindFastAction)
        assertTrue(clean.triggers.isEmpty())
        assertEquals("", clean.buildGerContextBlock())
    }

    @Test
    fun `contact corrector does not rewrite normal verbs after to and preserves unknown 0 confidence guard`() {
        val contacts = listOf(
            ContactMatch("Bhavneet Sandhu", "+919876543210"),
            ContactMatch("Prachi Keshri", "+919876543211"),
            ContactMatch("Vinayak", "+919811122233"),
            ContactMatch("Mredhul", "+919999999999")
        )
        val res1 = InnerCircleContactCorrector.correctTranscriptWithContacts(
            transcript = "by 8 have to send my RC and insurance papers to Vinayak",
            knownContacts = contacts
        )
        assertTrue("Expected 'to send' preserved, got: ${res1.correctedText}", res1.correctedText.contains("to send"))
        assertFalse(res1.correctedText.contains("Bhavneet"))

        val res2 = InnerCircleContactCorrector.correctTranscriptWithContacts(
            transcript = "who are not able to proceed what I was saying",
            knownContacts = contacts
        )
        assertTrue("Expected 'to proceed' preserved, got: ${res2.correctedText}", res2.correctedText.contains("to proceed"))
        assertFalse(res2.correctedText.contains("Prachi"))

        // True cued contact miss ("call maridul") still corrects cleanly
        val res3 = InnerCircleContactCorrector.correctTranscriptWithContacts(
            transcript = "call maridul at 4 pm",
            knownContacts = contacts
        )
        assertTrue("Expected Mredhul corrected, got: ${res3.correctedText}", res3.correctedText.contains("Mredhul"))

        // SpeechRecognizer 0.0f unavailable score should not trip low_confidence
        val unavailableScoreGate = AsrGerGate.assess(
            primaryText = "Call Mredhul now",
            alternatives = listOf("Call Mredhul now"),
            confidence = 0.0f
        )
        assertFalse("0.0f confidence must not force low_confidence", "low_confidence" in unavailableScoreGate.triggers)

        // LiteRT wedged ContextHandler detector matches overflow & locked-context exceptions
        assertTrue(LiteRtGpuSLMEngine.isEngineContextWedgedError("Status Code: 11. Already processed tokens: 3134 max tokens: 3072"))
        assertTrue(LiteRtGpuSLMEngine.isEngineContextWedgedError("Status Code: 13. !HasProcessedContext() The processed context is already set."))
        assertTrue(LiteRtGpuSLMEngine.isEngineContextWedgedError("Status Code: 3. Cannot rewind to time_step 0 from 3134"))
        assertFalse(LiteRtGpuSLMEngine.isEngineContextWedgedError("Socket timeout"))
    }

    @Test
    fun `latency speedup fixes remove backslash GER noise and handle confirm goodbye clear and schedule fast paths`() {
        val norm = VoiceTranscriptNormalizer.normalize("alright clear all the previous history you have for me\\\\")
        assertEquals("alright clear all the previous history you have for me", norm)

        val gateWithSlashes = AsrGerGate.assess(
            primaryText = "alright clear all the previous history you have for me",
            alternatives = listOf(
                "alright clear all the previous history you have for me",
                "alright clear all the previous history you have for me\\",
                "alright clear all the previous history you have for me\\\\\\"
            ),
            confidence = null
        )
        assertFalse("Duplicate backslash beams must not trigger GER", "beam_entity_disagreement" in gateWithSlashes.triggers)

        assertTrue(ConfirmOnceActionGate.isAffirmative("yeah just proactively call me for that"))
        assertFalse(ConfirmOnceActionGate.isAffirmative("yeah change it to 6 pm"))

        assertTrue(OrbitCallController.isGoodbyeUtterance("thank u take leave bye have a great day"))
        assertTrue(OrbitCallController.isClearHistoryUtterance("alright clear all the previous history you have for me"))

        assertEquals(
            PhoneQueryKind.SCHEDULE_LOOKUP,
            PhoneContextQueryEngine.classifyQuery("could you help me with the schedule what is up for the day")
        )
        assertEquals(
            PhoneQueryKind.SCHEDULE_LOOKUP,
            PhoneContextQueryEngine.classifyQuery("okay so what was the schedule for yesterday")
        )
        assertEquals(
            PhoneQueryKind.UPCOMING_BIRTHDAYS,
            PhoneContextQueryEngine.classifyQuery("any birthday next 7 days")
        )
    }
}
