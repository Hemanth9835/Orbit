package com.praxis.orbit.execution

import com.praxis.orbit.companion.CallTriggerReason
import com.praxis.orbit.companion.ProactiveCompanionEngine
import com.praxis.orbit.input.ContactHotwordsManager
import com.praxis.orbit.voice.VoiceTranscriptNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactsAndProactiveCallTest {

    @Test
    fun `fuzzy contact scoring matches phonetic variants of Mredhul`() {
        val maridulScore = NativeContactsReader.contactSimilarityScore("Maridul", "Mredhul")
        val maritulScore = NativeContactsReader.contactSimilarityScore("Maritul", "Mredhul")
        val riddellScore = NativeContactsReader.contactSimilarityScore("Riddell", "Mredhul")
        val unrelatedScore = NativeContactsReader.contactSimilarityScore("Maridul", "Akhand")
        val canSachinScore = NativeContactsReader.contactSimilarityScore("can", "Sachin Praxis")

        assertTrue("Expected Maridul -> Mredhul >= 0.68, got $maridulScore", maridulScore >= 0.68)
        assertTrue("Expected Maritul -> Mredhul >= 0.68, got $maritulScore", maritulScore >= 0.68)
        assertTrue("Expected Riddell -> Mredhul >= 0.68, got $riddellScore", riddellScore >= 0.68)
        assertTrue("Expected Maridul -> Akhand < 0.68, got $unrelatedScore", unrelatedScore < 0.68)
        assertTrue("Expected 'can' -> Sachin Praxis < 0.68, got $canSachinScore", canSachinScore < 0.68)
    }

    @Test
    fun `normalizer fixes tomatoes and aitim ASR slips cleanly`() {
        val normalized = VoiceTranscriptNormalizer.normalize("buy potatoes to matos at aitim")
        assertTrue("Expected tomatoes in '$normalized'", normalized.contains("tomatoes", ignoreCase = true))
        assertTrue("Expected 8 pm in '$normalized'", normalized.contains("8 pm", ignoreCase = true))
    }

    @Test
    fun `proactive reminder call opener names event and contact`() {
        val opener = ProactiveCompanionEngine.buildCallOpener(
            userName = "Chirag",
            hourOfDay = 20,
            reason = CallTriggerReason.REMINDER_CALL,
            reminderTitle = "Call Mredhul",
            reminderTimeLabel = "8:00 PM",
            contactName = "Mredhul",
            contactNumber = "+919999999999"
        )
        assertTrue("Expected greeting to address Chirag: ${opener.spokenGreeting}", opener.spokenGreeting.contains("Chirag"))
        assertTrue("Expected greeting to name Mredhul: ${opener.spokenGreeting}", opener.spokenGreeting.contains("Mredhul"))
        assertTrue("Expected greeting to state 8:00 PM: ${opener.spokenGreeting}", opener.spokenGreeting.contains("8:00 PM"))
    }

    @Test
    fun `digit-only contacts never poison empty tokens and emojis strip cleanly`() {
        val digitScore = NativeContactsReader.contactSimilarityScore("call", "90361 1595")
        assertEquals("Digit-only contact must score 0.0 against spoken words", 0.0, digitScore, 0.0001)
        assertEquals("Maa", NativeContactsReader.cleanReadableName("Maa ❤️"))

        val contacts = listOf(
            ContactMatch("90361 1595", "903611595"),
            ContactMatch("Mredhul", "+919999999999")
        )
        val untouched = InnerCircleContactCorrector.correctTranscriptWithContacts("to call my friend", contacts)
        assertEquals("to call my friend", untouched.correctedText)

        val fixed = InnerCircleContactCorrector.correctTranscriptWithContacts("call my friend Riddell", contacts)
        assertEquals("call my friend Mredhul", fixed.correctedText)
    }

    @Test
    fun `contact hotwords manager strips digits and emojis cleanly for ASR biasing`() {
        val contacts = listOf(
            ContactMatch("90361 1595", "903611595"),
            ContactMatch("Maa ❤️", "+919111111111"),
            ContactMatch("Aman TVS", "+917777777777"),
            ContactMatch("Mredhul", "+919999999999")
        )
        val terms = ContactHotwordsManager.extractBiasingTerms(contacts)
        assertTrue("Digit-only entry must be excluded: $terms", terms.none { it.contains("90361") })
        assertTrue("Expected cleaned 'Maa' in $terms", "Maa" in terms)
        assertTrue("Expected 'Aman TVS' in $terms", "Aman TVS" in terms)
        assertTrue("Expected first token 'Aman' in $terms", "Aman" in terms)
        assertTrue("Expected 'Mredhul' in $terms", "Mredhul" in terms)

        val formatted = ContactHotwordsManager.formatSherpaHotwordsLines(terms, score = 3.2f)
        assertTrue(formatted.contains("MREDHUL : 3.2"))
        assertTrue(formatted.contains("AMAN TVS : 3.2"))
    }
}
