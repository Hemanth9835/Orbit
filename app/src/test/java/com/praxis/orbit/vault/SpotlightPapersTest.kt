package com.praxis.orbit.vault

import org.junit.Assert.assertEquals
import org.junit.Test

class SpotlightPapersTest {

    @Test
    fun formatsCleanHumanTitlesInsteadOfRawFilenames() {
        assertEquals(
            "Vehicle RC · MH12AB1234",
            ConfidentialVaultService.formatHumanTitle("Vehicle RC", "IMG_20261210.jpg", listOf("Vehicle" to "MH12AB1234"))
        )
        assertEquals(
            "Insurance · MH12AB1234",
            ConfidentialVaultService.formatHumanTitle("Insurance Policy", "scan_8812.pdf", listOf("Vehicle" to "MH12AB1234", "Expiry / Valid Till" to "26/12/2026"))
        )
        assertEquals(
            "Insurance · 26/12/2026",
            ConfidentialVaultService.formatHumanTitle("Insurance Policy", "policy.pdf", listOf("Expiry / Valid Till" to "26/12/2026"))
        )
        assertEquals(
            "E-Way Bill · 22/12/2026",
            ConfidentialVaultService.formatHumanTitle("E-Way Bill", "1000227232.jpg", listOf("Valid Until" to "22/12/2026"))
        )
        assertEquals(
            "Wi-Fi · Praxis_Studio_5G",
            ConfidentialVaultService.formatHumanTitle("Wi-Fi / Screenshot", "Screenshot_1.png", listOf("Network" to "Praxis_Studio_5G"))
        )
        assertEquals(
            "Bill · ₹1,250",
            ConfidentialVaultService.formatHumanTitle("Finance & Bills", "receipt.jpg", listOf("Amount" to "₹1,250"))
        )
        assertEquals(
            "notes_draft.txt",
            ConfidentialVaultService.formatHumanTitle("Private Note", "notes_draft.txt", emptyList())
        )
    }
}
