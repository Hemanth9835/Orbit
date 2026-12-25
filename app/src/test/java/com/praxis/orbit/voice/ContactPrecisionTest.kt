package com.praxis.orbit.voice

import com.praxis.orbit.execution.ContactMatch
import com.praxis.orbit.execution.InnerCircleContactCorrector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactPrecisionTest {
    private val contacts = listOf(ContactMatch("Test Office Bangalore", "123"),
        ContactMatch("Mredhul", "456"), ContactMatch("Priya Work", "789"))

    @Test
    fun `a contact label must never replace a destination or expand a name in ordinary prose`() {
        for (city in listOf("Bangalore", "Bengaluru")) {
            val text = "Rahul and Priya went to $city."
            val result = InnerCircleContactCorrector.correctTranscriptWithContacts(text, contacts, listOf(text))
            assertEquals(text, result.correctedText)
            assertTrue(result.resolvedContacts.isEmpty())
            assertTrue(result.phoneticHints.none { it.displayName.contains("Bangalore") })
        }
    }

    @Test
    fun `a direct contact request still resolves phonetic errors`() {
        for (phrase in listOf("call Maridul", "Check whether Maridul is there or not")) {
            val result = InnerCircleContactCorrector.correctTranscriptWithContacts(phrase, contacts)
            assertEquals(phrase.replace("Maridul", "Mredhul"), result.correctedText)
        }
    }
}
