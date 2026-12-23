package com.praxis.orbit.rebirth

import com.praxis.orbit.retrieval.PhoneContextQueryEngine
import com.praxis.orbit.retrieval.PhoneQueryKind
import com.praxis.orbit.security.NetworkEgressInterceptor
import com.praxis.orbit.security.SilentByokSanitizer
import com.praxis.orbit.vault.ConfidentialVaultService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RebirthOneBrainCompatibilityTest {

    @Test
    fun `reversible PII shield masks Indian identifiers and restores originals losslessly`() {
        val raw = "Hi Vinayak (+91 98772 93235), send ₹4,85,000 to chirag@okhdfcbank or HDFC0001234. PAN ABCDE1234F, email chirag@example.com."
        val scrubbed = SilentByokSanitizer.scrubForExternalShare(raw, knownNames = listOf("Vinayak", "Chirag"))

        assertFalse("Name must be masked: ${scrubbed.scrubbedText}", scrubbed.scrubbedText.contains("Vinayak"))
        assertFalse("PAN must be masked: ${scrubbed.scrubbedText}", scrubbed.scrubbedText.contains("ABCDE1234F"))
        assertFalse("UPI must be masked: ${scrubbed.scrubbedText}", scrubbed.scrubbedText.contains("chirag@okhdfcbank"))
        assertFalse("IFSC must be masked: ${scrubbed.scrubbedText}", scrubbed.scrubbedText.contains("HDFC0001234"))
        assertFalse("Email must be masked: ${scrubbed.scrubbedText}", scrubbed.scrubbedText.contains("chirag@example.com"))
        assertFalse("Amount must be masked: ${scrubbed.scrubbedText}", scrubbed.scrubbedText.contains("4,85,000"))
        assertTrue("Expected >= 6 masked items, got ${scrubbed.redactedCount}", scrubbed.redactedCount >= 6)

        val restored = scrubbed.restoreOriginals()
        assertEquals(raw, restored)
    }

    @Test
    fun `confidential vault extracts structured fields for insurance, wifi screenshot, and NDA`() {
        val ins = ConfidentialVaultService.analyzeDocumentFields(
            title = "Car_Insurance_2026.pdf",
            text = "Policy No: HDFC-MOT-8841 Vehicle KA-01-MX-4821 Valid till 14 Mar 2027 Premium ₹14,250",
            sourceLabel = "PDF"
        )
        assertEquals("Insurance Policy", ins.category)
        assertTrue(ins.highlights.any { it.first == "Policy No." && it.second.contains("HDFC-MOT-8841") })
        assertTrue(ins.highlights.any { it.first == "Vehicle" && it.second.contains("KA-01-MX-4821") })
        assertTrue(ins.highlights.any { it.first == "Expiry / Valid Till" })

        val wifi = ConfidentialVaultService.analyzeDocumentFields(
            title = "Screenshot_wifi.png",
            text = "WiFi: Praxis_Studio_5G Password: Orbit#Safe2026",
            sourceLabel = "Photo OCR"
        )
        assertEquals("Wi-Fi / Screenshot", wifi.category)
        assertTrue(wifi.highlights.any { it.first == "Network" && it.second == "Praxis_Studio_5G" })
        assertTrue(wifi.highlights.any { it.first == "Password" && it.second == "Orbit#Safe2026" })

        val nda = ConfidentialVaultService.analyzeDocumentFields(
            title = "Advisory_NDA.pdf",
            text = "This agreement includes a 24-month non-compete clause and an auto-renew lock-in period.",
            sourceLabel = "PDF"
        )
        assertEquals("Contract & Legal", nda.category)
        assertTrue(nda.highlights.any { it.first == "Clauses Flagged" && it.second.contains("non-compete") })
    }

    @Test
    fun `vault queries route cleanly to instant VAULT_SEARCH without hijacking reminders`() {
        assertEquals(PhoneQueryKind.VAULT_SEARCH, PhoneContextQueryEngine.classifyQuery("Find studio Wi-Fi password"))
        assertEquals(PhoneQueryKind.VAULT_SEARCH, PhoneContextQueryEngine.classifyQuery("When does my insurance expire?"))
        assertEquals(PhoneQueryKind.VAULT_SEARCH, PhoneContextQueryEngine.classifyQuery("Search my private vault"))
        assertEquals(PhoneQueryKind.VAULT_SEARCH, PhoneContextQueryEngine.classifyQuery("Check my blood report"))
        assertTrue(PhoneContextQueryEngine.classifyQuery("Remind me at 6 pm to send insurance") == null)
    }

    @Test
    fun `egress audit guarantees zero personal bytes sent`() {
        val audit = NetworkEgressInterceptor.snapshotAudit()
        assertEquals(0L, audit.personalBytesSent)
    }
}
