package com.praxis.orbit.ui

import com.praxis.orbit.companion.CuriosityPreflightEngine
import com.praxis.orbit.retrieval.PhoneContextQueryEngine
import com.praxis.orbit.vault.VaultSearchHit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VisualAssistantFixesTest {

    @Test
    fun cleanVaultReplyNeverLeaksRawFilenamesOrGarbageOcrPairs() {
        val hit = VaultSearchHit(
            entityId = "doc1",
            title = "Screenshot_2026-11-10-09-43-16-783_com.linkedin.android.jpg",
            displayTitle = "LinkedIn Note",
            category = "ID Document",
            snippet = "Network: Ability · Password: Requirements:.",
            highlights = listOf("Network" to "Ability", "Password" to "Requirements:"),
            score = 0.85,
            sourceUri = "content://media/external/images/media/1"
        )
        val reply = PhoneContextQueryEngine.formatCleanVaultReply(listOf(hit))
        assertFalse(reply.contains("Screenshot_2026"))
        assertFalse(reply.contains("Password:"))
        assertFalse(reply.contains("Requirements:"))
        assertTrue(reply.contains("LinkedIn Note"))
    }

    @Test
    fun followUpMatcherCatchesElaborateAndWhenDownloadedPhrases() {
        assertTrue(isFollowUpAboutActiveDocument("could you elaborate"))
        assertTrue(isFollowUpAboutActiveDocument("that same image"))
        assertTrue(isFollowUpAboutActiveDocument("when was this downloaded or something can you elaborate it"))
        assertTrue(isFollowUpAboutActiveDocument("read more"))
        assertTrue(isFollowUpAboutActiveDocument("which folder is this saved in"))

        assertFalse(isFollowUpAboutActiveDocument("remind me tomorrow at 6am for gym"))
        assertFalse(isFollowUpAboutActiveDocument("what is my schedule for tomorrow"))
    }

    @Test
    fun preflightDoesNotAttachRandomScreenshotToGenericMeetingReminder() {
        val unrelatedDoc = VaultSearchHit(
            entityId = "d2",
            title = "Screenshot_2026-12-04-20-20-00-406_com.google.android.apps.tachyon.jpg",
            displayTitle = "Video Call Screenshot",
            category = "Private Gallery",
            snippet = "meeting notes",
            highlights = emptyList(),
            score = 0.5
        )
        assertFalse(CuriosityPreflightEngine.hasDocumentKeyword("Meeting Topic: New Use Cases & Latency"))
        assertTrue(CuriosityPreflightEngine.hasDocumentKeyword("Send bike RC and insurance papers"))

        val res = CuriosityPreflightEngine.evaluate(
            title = "Meeting Topic: New Use Cases & Latency",
            hour24 = 0,
            minute = 10,
            dateLabel = "Today",
            matchedContact = null,
            vaultHits = listOf(unrelatedDoc),
            existingCommitments = emptyList()
        )
        assertNull(res.attachedVaultTitle)
        assertNull(res.curiousFollowUp)
    }
}
