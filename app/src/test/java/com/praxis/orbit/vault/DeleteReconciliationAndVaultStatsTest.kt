package com.praxis.orbit.vault

import com.praxis.orbit.data.brain.BrainEntity
import com.praxis.orbit.data.brain.BrainEntityType
import com.praxis.orbit.ingestion.CallLogAnalyzer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeleteReconciliationAndVaultStatsTest {

    private fun doc(id: String, title: String, source: String, uri: String, category: String = "Vehicle RC") =
        BrainEntity(
            id = id,
            type = BrainEntityType.DOCUMENT,
            title = title,
            normalizedTitle = title.lowercase(),
            summary = "Sample text content",
            attributesJson = """{"source":"$source","sourceUri":"$uri","category":"$category","rawText":"sample body text"}""",
            lastAccessedAt = 1000L,
            createdAt = 1000L,
            updatedAt = 1000L
        )

    @Test
    fun formatsIndexSizeHumanReadably() {
        assertEquals("0 KB", ConfidentialVaultService.formatIndexSizeLabel(0L))
        assertEquals("42 KB", ConfidentialVaultService.formatIndexSizeLabel(42L * 1024L))
        assertEquals("512 KB", ConfidentialVaultService.formatIndexSizeLabel(512L * 1024L))
        assertEquals("2.0 MB", ConfidentialVaultService.formatIndexSizeLabel(2L * 1024L * 1024L))
    }

    @Test
    fun computesStatsAndExactCategories() {
        val docs = listOf(
            doc("d1", "rc.jpg", "Gallery", "content://media/external/images/media/1", "Vehicle RC"),
            doc("d2", "ins.pdf", "PDF Folder", "content://tree/doc/2", "Insurance Policy"),
            doc("d3", "rc2.jpg", "Gallery", "content://media/external/images/media/3", "Vehicle RC")
        )
        val stats = ConfidentialVaultService.computeIndexStats(docs)
        assertEquals(3, stats.docCount)
        assertEquals(2, stats.categoryCounts["Vehicle RC"])
        assertEquals(1, stats.categoryCounts["Insurance Policy"])
        assertTrue(stats.totalBytes in 1000L..10_000L)
        assertTrue(stats.formattedSizeLabel.endsWith("KB"))
    }

    @Test
    fun findsDeletedGalleryAndPdfDocsWithoutTouchingOtherSources() {
        val docs = listOf(
            doc("g1", "kept.jpg", "Gallery", "content://media/external/images/media/10"),
            doc("g2", "deleted.jpg", "Gallery", "content://media/external/images/media/20"),
            doc("p1", "deleted.pdf", "PDF Folder", "content://tree/doc/99"),
            doc("m1", "note.txt", "Note", "")
        )
        val deletedGallery = ConfidentialVaultService.findDeletedDocIds(
            docs = docs,
            sourceLabelFilter = "Gallery",
            liveUris = setOf("content://media/external/images/media/10")
        )
        assertEquals(listOf("g2"), deletedGallery)

        val deletedPdf = ConfidentialVaultService.findDeletedDocIds(
            docs = docs,
            sourceLabelFilter = "PDF Folder",
            liveUris = emptySet()
        )
        assertEquals(listOf("p1"), deletedPdf)
    }

    @Test
    fun reconcilesOnlyCallSyncedDeletedContactsAndKeepsUserSpokenPeople() {
        val people = listOf(
            BrainEntity(
                id = "c1",
                type = BrainEntityType.PERSON,
                title = "Removed Friend",
                normalizedTitle = "removed friend",
                summary = "Inner circle",
                attributesJson = """{"relationshipTag":"inner_circle","callCount":4}""",
                lastAccessedAt = 1000L,
                createdAt = 1000L,
                updatedAt = 1000L
            ),
            BrainEntity(
                id = "c2",
                type = BrainEntityType.PERSON,
                title = "Vinayak",
                normalizedTitle = "vinayak",
                summary = "Inner circle",
                attributesJson = """{"relationshipTag":"inner_circle","callCount":7}""",
                lastAccessedAt = 1000L,
                createdAt = 1000L,
                updatedAt = 1000L
            ),
            BrainEntity(
                id = "c3",
                type = BrainEntityType.PERSON,
                title = "Mom",
                normalizedTitle = "mom",
                summary = "Mentioned in conversation",
                attributesJson = """{}""",
                lastAccessedAt = 1000L,
                createdAt = 1000L,
                updatedAt = 1000L
            )
        )
        val staleIds = CallLogAnalyzer.findDeletedSyncedContactIds(people, setOf("vinayak"))
        assertEquals(listOf("c1"), staleIds)
    }
}
