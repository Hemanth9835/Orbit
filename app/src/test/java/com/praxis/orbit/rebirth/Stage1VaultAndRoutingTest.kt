package com.praxis.orbit.rebirth

import com.praxis.orbit.execution.ContactMatch
import com.praxis.orbit.execution.InnerCircleContactCorrector
import com.praxis.orbit.intelligence.FastIntentRouter
import com.praxis.orbit.intelligence.LiteRtGpuSLMEngine
import com.praxis.orbit.retrieval.PhoneContextQueryEngine
import com.praxis.orbit.retrieval.PhoneQueryKind
import com.praxis.orbit.vault.ConfidentialVaultService
import com.praxis.orbit.vault.GalleryDocumentIndexer
import com.praxis.orbit.vault.VaultIngestResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Stage1VaultAndRoutingTest {

    @Test
    fun parsesIndianInsuranceRcAndEwayBillDocuments() {
        val insuranceText = """
            HDFC ERGO General Insurance
            Two Wheeler Package Policy
            Policy No: 2312 2004 5512 00
            Vehicle No: MH12AB1234
            Period of Insurance:
            01/01/2026 to 31/12/2026
            IDV: ₹68,500
        """.trimIndent()

        val ins = ConfidentialVaultService.analyzeDocumentFields("bike_ins.jpg", insuranceText, "Gallery")
        assertEquals("Insurance Policy", ins.category)
        assertTrue(ins.highlights.any { it.first == "Vehicle" && it.second == "MH12AB1234" })
        assertTrue(ins.highlights.any { it.first == "Expiry / Valid Till" && it.second == "31/12/2026" })
        assertTrue(ins.highlights.any { it.first == "IDV" && it.second == "₹68,500" })

        val ewayText = """
            E-Way Bill System
            E-Way Bill No: 451234567890
            Valid Until: 22/12/2026
            Vehicle No: KA01CD9876
        """.trimIndent()
        val eway = ConfidentialVaultService.analyzeDocumentFields("1000227232.jpg", ewayText, "Photo OCR")
        assertEquals("E-Way Bill", eway.category)
        assertTrue(eway.highlights.any { it.first == "E-Way Bill" && it.second == "451234567890" })
        assertTrue(eway.highlights.any { it.first == "Valid Until" && it.second == "22/12/2026" })

        val explanation = ConfidentialVaultService.buildAutoExplanation(
            VaultIngestResult(
                entityId = "id1",
                title = "1000227232.jpg",
                category = eway.category,
                summary = eway.summary,
                highlights = eway.highlights,
                extractedCharCount = ewayText.length,
                sensitivity = eway.sensitivity,
                sourceUri = "content://media/external/images/media/1"
            ),
            ewayText
        )
        assertTrue(explanation.contains("E-Way Bill"))
        assertTrue(explanation.contains("22/12/2026"))
        assertTrue(explanation.contains("Tap Open"))

        val rcText = """
            Certificate of Registration
            Regn. No: KA05MN4321
            Owner Name: Rahul Sharma
            Chassis No: ME4KC09123456
            Regn Validity: 15/08/2035
        """.trimIndent()
        val rc = ConfidentialVaultService.analyzeDocumentFields("IMG_9981.jpg", rcText, "Gallery")
        assertEquals("Vehicle RC", rc.category)
        assertTrue(rc.highlights.any { it.first == "Regn Validity" && it.second == "15/08/2035" })
    }

    @Test
    fun classifiesNaturalRcGalleryAndInsuranceExpiryQueries() {
        assertEquals(
            PhoneQueryKind.VAULT_SEARCH,
            PhoneContextQueryEngine.classifyQuery("I want RC image in my gallery could you fetch that")
        )
        assertEquals(
            PhoneQueryKind.VAULT_SEARCH,
            PhoneContextQueryEngine.classifyQuery("when is the last date of the bike insurance")
        )
        assertEquals(
            PhoneQueryKind.VAULT_SEARCH,
            PhoneContextQueryEngine.classifyQuery("explain this screenshot")
        )
        assertEquals(
            PhoneQueryKind.VAULT_SEARCH,
            PhoneContextQueryEngine.classifyQuery("check my e-way bill")
        )
    }

    @Test
    fun rejectsHinglishComplaintAndPreventsAbhiContactPoisoning() {
        assertNull(
            FastIntentRouter.routeOrNull(
                "are Nishu Nahin bola maine aaj ke abhi-abhi kaun se meeting Pade Hain bevkuf"
            )
        )
        val contacts = listOf(ContactMatch("Abhi Garg", "9999911111"))
        val res = InnerCircleContactCorrector.correctTranscriptWithContacts(
            "kya-kya today ki schedule hai mere Abhi",
            contacts
        )
        assertEquals("kya-kya today ki schedule hai mere Abhi", res.correctedText)
        assertTrue(res.resolvedContacts.isEmpty())
    }

    @Test
    fun galleryDocumentFilterKeepsDocsAndSkipsShortNoise() {
        assertTrue(GalleryDocumentIndexer.looksLikeDocumentText("Valid Until 22/12/2026 E-Way Bill No 1234567890"))
        assertFalse(GalleryDocumentIndexer.looksLikeDocumentText("Happy birthday!"))
    }

    @Test
    fun commitmentsDigestPreservesActiveDocumentAndRecentVaultDocs() {
        val context = """
            Active Document: 1000227232.jpg (E-Way Bill) [Valid Until: 22/12/2026]
            Recent Vault Docs:
            - bike_ins.jpg (Insurance Policy) [Expiry / Valid Till: 31/12/2026]
            Today's Calendar: No events.
        """.trimIndent()
        val digest = LiteRtGpuSLMEngine.extractCommitmentsDigest(context)
        assertTrue(digest.contains("Active Document: 1000227232.jpg"))
        assertTrue(digest.contains("Recent Vault Docs:"))
        assertTrue(digest.contains("bike_ins.jpg"))
    }
}
