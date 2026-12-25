package com.praxis.orbit.ingestion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateSignalsHelperTest {

    @Test
    fun returnsAccurateOemGuidanceForMajorAndroidBrands() {
        val xiaomi = PrivateSignalsHelper.getOemGuidance("Xiaomi")
        assertTrue(xiaomi.brandLabel.contains("Xiaomi"))
        assertTrue(xiaomi.steps.any { it.contains("Allow restricted settings") })
        assertTrue(xiaomi.steps.any { it.contains("Autostart") })

        val samsung = PrivateSignalsHelper.getOemGuidance("samsung")
        assertTrue(samsung.brandLabel.contains("Samsung"))
        assertTrue(samsung.steps.any { it.contains("Sleeping") })

        val oneplus = PrivateSignalsHelper.getOemGuidance("OnePlus")
        assertTrue(oneplus.brandLabel.contains("OnePlus"))

        val vivo = PrivateSignalsHelper.getOemGuidance("vivo")
        assertTrue(vivo.brandLabel.contains("Vivo"))

        val pixel = PrivateSignalsHelper.getOemGuidance("Google")
        assertTrue(pixel.brandLabel.contains("Pixel"))
    }

    @Test
    fun perAppAllowlistBlocksDisabledPackagesAndAllowsOthers() {
        assertTrue(PrivateSignalsHelper.isPackageAllowedForDisabledSet("com.whatsapp", emptySet()))
        assertFalse(PrivateSignalsHelper.isPackageAllowedForDisabledSet("com.whatsapp", setOf("whatsapp")))
        assertFalse(PrivateSignalsHelper.isPackageAllowedForDisabledSet("com.whatsapp.w4b", setOf("whatsapp")))
        assertTrue(PrivateSignalsHelper.isPackageAllowedForDisabledSet("com.google.android.gm", setOf("whatsapp")))
        assertTrue(PrivateSignalsHelper.isPackageAllowedForDisabledSet("com.unknown.app", setOf("whatsapp")))
    }

    @Test
    fun statusCoreReadyCountReflectsOnlyFourCoreSignals() {
        val s = PrivateSignalStatus(
            notificationAccessEnabled = true,
            exactAlarmsReady = true,
            batteryUnrestricted = false,
            galleryAccessGranted = true,
            pdfFolderConnected = true,
            smsAccessGranted = true,
            callLogAccessGranted = true
        )
        assertEquals(4, s.coreReadyCount)
    }
}
