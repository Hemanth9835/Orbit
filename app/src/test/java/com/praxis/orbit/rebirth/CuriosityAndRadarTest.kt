package com.praxis.orbit.rebirth

import android.app.Notification
import com.praxis.orbit.companion.CuriosityPreflightEngine
import com.praxis.orbit.data.brain.BrainEntity
import com.praxis.orbit.data.brain.BrainEntityType
import com.praxis.orbit.execution.ContactMatch
import com.praxis.orbit.ingestion.CapturedNotification
import com.praxis.orbit.ingestion.OrbitNotificationListenerService
import com.praxis.orbit.ingestion.UrgentEventKind
import com.praxis.orbit.memory.LedgerCommitment
import com.praxis.orbit.vault.ConfidentialVaultService
import com.praxis.orbit.vault.VaultSearchHit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate

class CuriosityAndRadarTest {

    @Before
    fun setUp() {
        OrbitNotificationListenerService.clearForTests()
    }

    @Test
    fun `curiosity preflight attaches vault doc, detects conflicts, and asks missing doc hint`() {
        val vinayak = ContactMatch("Vinayak", "+919877293235")
        val insHit = VaultSearchHit(
            entityId = "v1",
            title = "Car_Insurance_2026.pdf",
            category = "Insurance & RC",
            snippet = "HDFC-MOT-8841",
            highlights = listOf("Policy No." to "HDFC-MOT-8841"),
            score = 0.9
        )

        val withVault = CuriosityPreflightEngine.evaluate(
            title = "Send RC and insurance papers to Vinayak",
            hour24 = 18,
            minute = 0,
            dateLabel = "Today",
            matchedContact = vinayak,
            vaultHits = listOf(insHit),
            existingCommitments = emptyList()
        )
        assertEquals("Car_Insurance_2026.pdf", withVault.attachedVaultTitle)
        assertNotNull(withVault.curiousFollowUp)
        assertTrue(withVault.curiousFollowUp!!.contains("Car_Insurance_2026.pdf"))
        assertTrue(withVault.curiousFollowUp!!.contains("PII"))

        val withConflict = CuriosityPreflightEngine.evaluate(
            title = "Team review",
            hour24 = 18,
            minute = 15,
            dateLabel = "Today",
            matchedContact = null,
            vaultHits = emptyList(),
            existingCommitments = listOf(LedgerCommitment("Reminder", "6:00 PM", "Call Vinayak", dateLabel = "Today"))
        )
        assertTrue(withConflict.hasScheduleConflict)
        assertTrue(withConflict.curiousFollowUp!!.contains("30 minutes"))

        val missingDoc = CuriosityPreflightEngine.evaluate(
            title = "Send signed NDA to Rahul",
            hour24 = 15,
            minute = 0,
            dateLabel = "Today",
            matchedContact = ContactMatch("Rahul", "+919999999999"),
            vaultHits = emptyList(),
            existingCommitments = emptyList()
        )
        assertTrue(missingDoc.curiousFollowUp!!.contains("tap +"))
    }

    @Test
    fun `document expiry radar detects policies expiring within 30 days and parses flexible dates`() {
        val today = LocalDate.of(2026, 12, 19)
        assertEquals(LocalDate.of(2027, 1, 5), ConfidentialVaultService.parseFlexibleDate("5 Jan 2027"))
        assertEquals(LocalDate.of(2027, 1, 5), ConfidentialVaultService.parseFlexibleDate("05/01/2027"))
        assertEquals(LocalDate.of(2027, 1, 5), ConfidentialVaultService.parseFlexibleDate("2027-01-05"))

        val docs = listOf(
            BrainEntity(
                id = "d1",
                type = BrainEntityType.DOCUMENT,
                title = "Car_Insurance.pdf",
                normalizedTitle = "car insurance",
                summary = "Policy expiring soon",
                attributesJson = """{"category":"Insurance & RC","highlights":{"Expiry / Valid Till":"2027-01-05"}}""",
                lastAccessedAt = 1L, createdAt = 1L, updatedAt = 1L
            ),
            BrainEntity(
                id = "d2",
                type = BrainEntityType.DOCUMENT,
                title = "Passport.pdf",
                normalizedTitle = "passport",
                summary = "Valid for years",
                attributesJson = """{"category":"ID Document","highlights":{"Expiry / Valid Till":"2032-08-10"}}""",
                lastAccessedAt = 1L, createdAt = 1L, updatedAt = 1L
            )
        )
        val expiring = ConfidentialVaultService.detectExpiringFromEntities(docs, withinDays = 30L, today = today)
        assertEquals(1, expiring.size)
        assertEquals("Car_Insurance.pdf", expiring.first().title)
        assertEquals(17L, expiring.first().daysRemaining)
    }

    @Test
    fun `notification radar catches reschedules, bill dues, and repeat missed callers`() {
        val now = 1_700_000_000_000L
        OrbitNotificationListenerService.recordNotification(
            CapturedNotification("k1", "com.whatsapp", "WhatsApp", "Aman", "Meeting moved to 5 PM today", Notification.CATEGORY_MESSAGE, now),
            nowMs = now
        )
        OrbitNotificationListenerService.recordNotification(
            CapturedNotification("k2", "com.google.android.gm", "Gmail", "HDFC", "Your credit card bill due tomorrow", Notification.CATEGORY_EMAIL, now),
            nowMs = now
        )
        OrbitNotificationListenerService.recordNotification(
            CapturedNotification("k3", "com.google.android.dialer", "Phone", "Vinayak", "Missed call", Notification.CATEGORY_CALL, now - 60_000L),
            nowMs = now
        )
        OrbitNotificationListenerService.recordNotification(
            CapturedNotification("k4", "com.google.android.dialer", "Phone", "Vinayak", "Missed call", Notification.CATEGORY_CALL, now),
            nowMs = now
        )

        val signals = OrbitNotificationListenerService.getUrgentSignals(limit = 5, nowMs = now)
        val kinds = signals.map { it.kind }.toSet()
        assertTrue(UrgentEventKind.RESCHEDULE in kinds)
        assertTrue(UrgentEventKind.BILL_DUE in kinds)
        assertTrue(UrgentEventKind.REPEAT_MISSED_CALL in kinds)
        assertNotNull(OrbitNotificationListenerService.getTopUrgentAnchorOrNull(nowMs = now))
    }
}
