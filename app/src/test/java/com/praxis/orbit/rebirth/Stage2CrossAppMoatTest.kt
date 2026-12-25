package com.praxis.orbit.rebirth

import com.praxis.orbit.companion.CallTriggerReason
import com.praxis.orbit.companion.ProactiveCompanionEngine
import com.praxis.orbit.data.brain.BrainEntity
import com.praxis.orbit.data.brain.BrainEntityType
import com.praxis.orbit.ingestion.CallLogAnalyzer
import com.praxis.orbit.ingestion.CrossAppSignalExtractor
import com.praxis.orbit.ingestion.CrossAppSignalKind
import com.praxis.orbit.vault.VaultSafeShareHelper
import com.praxis.orbit.vault.VaultSearchHit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Stage2CrossAppMoatTest {

    @Test
    fun extractsTravelPnrDeliveryEmiRenewalAndSkipsOtp() {
        assertNull(CrossAppSignalExtractor.extract("HDFC Bank", "Your OTP is 482910. Do not share.", "Messages"))

        val pnr = CrossAppSignalExtractor.extract(
            "IndiGo",
            "Flight 6E-204 confirmed. PNR ABC123 departs 24 Dec 2026.",
            "Gmail"
        )
        assertNotNull(pnr)
        assertEquals(CrossAppSignalKind.PNR_TRAVEL, pnr?.kind)
        assertEquals("ABC123", pnr?.referenceCode)

        val renewal = CrossAppSignalExtractor.extract(
            "HDFC ERGO",
            "Bike insurance renewal due on 31/12/2026. Pay ₹1,850.",
            "Messages"
        )
        assertEquals(CrossAppSignalKind.POLICY_RENEWAL, renewal?.kind)
        assertEquals("₹1,850", renewal?.amountText)

        val emi = CrossAppSignalExtractor.extract(
            "ICICI Bank",
            "EMI payment due tomorrow of ₹12,500.",
            "Messages"
        )
        assertEquals(CrossAppSignalKind.EMI_OR_BILL, emi?.kind)

        val delivery = CrossAppSignalExtractor.extract(
            "Amazon",
            "Your package is out for delivery today.",
            "Gmail"
        )
        assertEquals(CrossAppSignalKind.DELIVERY, delivery?.kind)

        val followUp = CrossAppSignalExtractor.extract(
            "Vinayak",
            "Can you send the RC copy before 6 PM?",
            "WhatsApp"
        )
        assertEquals(CrossAppSignalKind.PROMISE_FOLLOW_UP, followUp?.kind)
    }

    @Test
    fun detectsStaleInnerCircleContacts() {
        val now = 1_800_000_000_000L
        val twentyDaysAgo = now - (20L * 86_400_000L)
        val twoDaysAgo = now - (2L * 86_400_000L)

        val people = listOf(
            BrainEntity(
                id = "p1",
                type = BrainEntityType.PERSON,
                title = "Mom",
                normalizedTitle = "mom",
                summary = "Inner circle",
                attributesJson = """{"relationshipTag":"inner_circle","callCount":12,"missedCount":1,"lastContactedMs":$twentyDaysAgo}""",
                lastAccessedAt = twentyDaysAgo,
                createdAt = twentyDaysAgo,
                updatedAt = twentyDaysAgo
            ),
            BrainEntity(
                id = "p2",
                type = BrainEntityType.PERSON,
                title = "Vinayak",
                normalizedTitle = "vinayak",
                summary = "Inner circle",
                attributesJson = """{"relationshipTag":"inner_circle","callCount":5,"missedCount":0,"lastContactedMs":$twoDaysAgo}""",
                lastAccessedAt = twoDaysAgo,
                createdAt = twoDaysAgo,
                updatedAt = twoDaysAgo
            )
        )

        val stale = CallLogAnalyzer.detectStaleFromEntities(people, staleAfterDays = 14L, nowMs = now)
        assertEquals(1, stale.size)
        assertEquals("Mom", stale.first().name)
        assertEquals(20L, stale.first().daysSinceLastCall)
        assertEquals(1, stale.first().missedCount)
    }

    @Test
    fun proactiveCallOpenerIncludesContactAndRadarAlerts() {
        val reminderOpener = ProactiveCompanionEngine.buildCallOpener(
            userName = "Chirag",
            hourOfDay = 18,
            reason = CallTriggerReason.REMINDER_CALL,
            reminderTitle = "Send RC",
            reminderTimeLabel = "6:00 PM",
            contactName = "Vinayak"
        )
        assertTrue(reminderOpener.spokenGreeting.contains("Vinayak"))

        val morningOpener = ProactiveCompanionEngine.buildCallOpener(
            userName = "Chirag",
            hourOfDay = 8,
            reason = CallTriggerReason.MORNING_CHECK_IN,
            urgentSummary = "Vinayak mentioned a schedule change",
            expiringDocSummary = "bike_ins.jpg expires in 6 day(s)"
        )
        assertTrue(morningOpener.spokenGreeting.contains("Vinayak"))
        assertTrue(morningOpener.spokenGreeting.contains("bike_ins.jpg expires in 6 day(s)"))
    }

    @Test
    fun safeShareHelperMasksSensitiveFieldsWhileKeepingValidity() {
        val hit = VaultSearchHit(
            entityId = "d1",
            title = "bike_ins.jpg",
            category = "Insurance Policy",
            snippet = "Policy expiring 31/12/2026",
            highlights = listOf(
                "Vehicle" to "MH12AB1234",
                "Expiry / Valid Till" to "31/12/2026",
                "PAN" to "ABCDE1234F",
                "IDV" to "₹68,500"
            ),
            score = 0.95
        )
        val draft = VaultSafeShareHelper.buildSafeSummary(hit)
        assertTrue(draft.safeText.contains("MH12AB1234"))
        assertTrue(draft.safeText.contains("31/12/2026"))
        assertFalse(draft.safeText.contains("ABCDE1234F"))
        assertFalse(draft.safeText.contains("68,500"))
        assertTrue(draft.maskedCount >= 1)
    }
}
