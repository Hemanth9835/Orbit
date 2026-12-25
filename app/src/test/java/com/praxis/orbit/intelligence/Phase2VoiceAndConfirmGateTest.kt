package com.praxis.orbit.intelligence

import com.praxis.orbit.execution.ContactMatch
import com.praxis.orbit.execution.InnerCircleContactCorrector
import com.praxis.orbit.memory.PersonalMemoryLedger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Phase2VoiceAndConfirmGateTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `inner circle corrector rewrites phonetic Riddell and Maridul to real contact Mredhul`() {
        val contacts = listOf(
            ContactMatch("Mredhul", "+919999999999"),
            ContactMatch("Hitesh Mech", "+918888888888")
        )
        val res1 = InnerCircleContactCorrector.correctTranscriptWithContacts(
            "By 8 I have to call my friend Riddell",
            contacts
        )
        assertTrue("Expected Mredhul in '${res1.correctedText}'", res1.correctedText.contains("Mredhul"))
        assertEquals("Mredhul", res1.resolvedContacts.firstOrNull()?.displayName)

        val res2 = InnerCircleContactCorrector.correctTranscriptWithContacts(
            "Check whether Maridul is there or not",
            contacts
        )
        assertTrue("Expected Mredhul in '${res2.correctedText}'", res2.correctedText.contains("Mredhul"))
    }

    @Test
    fun `confirm once gate captures open proposal and recognizes affirmative cues`() {
        val ledger = PersonalMemoryLedger(tempFolder.newFile("gate_ledger.json"))
        val contacts = listOf(ContactMatch("Mredhul", "+919999999999"))
        val proposal = ConfirmOnceActionGate.captureOpenProposalFromReply(
            reply = "Would you like me to call Mredhul at 8 PM?",
            matchedContacts = contacts,
            ledger = ledger
        )
        assertNotNull("Expected PendingActionProposal to be captured", proposal)
        assertEquals("Mredhul", proposal?.contactName)
        assertEquals(20, proposal?.hour24)
        assertTrue(ConfirmOnceActionGate.isAffirmative("You have to"))
        assertTrue(ConfirmOnceActionGate.isAffirmative("Yes please"))
        assertFalse(ConfirmOnceActionGate.isAffirmative("Cancel that"))
        assertTrue(ConfirmOnceActionGate.isNegative("Cancel that"))
    }
}
