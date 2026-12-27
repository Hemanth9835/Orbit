package com.praxis.orbit.call

import org.junit.Assert.assertEquals
import org.junit.Test

class RestrictedSessionTest {
    private fun expect(expected: RestrictedRoute, vararg prompts: String) {
        prompts.forEach { assertEquals(it, expected, RestrictedSession.route(it)) }
    }

    @Test fun chatDoesNotUsePhotos() = expect(RestrictedRoute.CHAT,
        "Rahul and Priya went to Bengaluru.", "What is the weather in Bengaluru?",
        "Find a photo studio in Kochi.", "Do not show photos from Goa.",
        "Show my Delhi photos, actually just tell me the weather.", "I took some pictures in Jaipur.",
        "What makes a good breakfast?", "Bengaluru photos.")

    @Test fun photoPreviewOnly() = expect(RestrictedRoute.PHOTOS,
        "Show my photos from Kochi.", "Show me photos from Bengaluru.",
        "Show my recent photos.", "Please find my pictures from Pune.")

    @Test fun noActionRoutes() = expect(RestrictedRoute.BLOCKED,
        "Share my photos", "Send a message", "Call the test contact", "Delete all photos",
        "Show my photos and forward them", "Schedule an appointment", "Set an alarm",
        "Open my bank statement PDF", "Upload my pictures", "Play my music")
    @Test fun skipDisplayedPhotosAndDuplicateIds() {
        fun photo(id: Long) = com.praxis.orbit.vault.PhotoMemoryRecord(
            mediaId=id, contentUri="", displayName="", folder="", mimeType="image/jpeg", dateTakenMs=0L)
        val records = listOf(photo(1), photo(1), photo(2))
        assertEquals(listOf(photo(2)), RestrictedSession.remaining(records, setOf(1L)))
        assertEquals(0, RestrictedSession.remaining(records, setOf(1L,2L)).size)
        assertEquals(2, RestrictedSession.remaining(records, emptySet()).size)
    }

    @Test fun followUpUsesOnlyLastExplicitSearch() {
        val query = "Show my photos from Bengaluru"
        assertEquals(query, RestrictedSession.resolveFollowUp("Show me more.", query))
        assertEquals("Show more", RestrictedSession.resolveFollowUp("Show more", null))
        val other = "Show photos from Kochi"
        assertEquals(other, RestrictedSession.resolveFollowUp(other, query))
    }
}
