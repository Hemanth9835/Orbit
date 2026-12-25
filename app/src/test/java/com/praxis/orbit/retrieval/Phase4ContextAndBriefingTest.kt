package com.praxis.orbit.retrieval

import com.praxis.orbit.execution.PhoneActionDispatcher
import com.praxis.orbit.ingestion.CapturedNotification
import com.praxis.orbit.ingestion.OrbitNotificationListenerService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class Phase4ContextAndBriefingTest {

    @Before
    fun setup() {
        OrbitNotificationListenerService.clearForTests()
    }

    @Test
    fun `notification buffer keeps urgent messages and skips OTP noise`() {
        assertTrue(OrbitNotificationListenerService.shouldSkipNoise("HDFC Bank", "Your OTP is 492011. Do not share."))
        assertFalse(OrbitNotificationListenerService.shouldSkipNoise("Mredhul", "Reached office, call when free"))

        val now = System.currentTimeMillis()
        OrbitNotificationListenerService.recordNotification(
            CapturedNotification(
                key = "k1",
                packageName = "com.whatsapp",
                appLabel = "WhatsApp",
                senderOrTitle = "Mredhul",
                body = "Are we still on for 8 PM?",
                category = "msg",
                timestampMs = now
            ),
            nowMs = now
        )

        val unread = OrbitNotificationListenerService.getUnreadSummaries(nowMs = now)
        assertEquals(1, unread.size)
        assertEquals("Mredhul", unread.first().senderOrTitle)
        assertEquals(1, OrbitNotificationListenerService.findNotificationsFrom("mredhul", nowMs = now).size)
    }

    @Test
    fun `classifies notifications, missed calls, expenses, media, and briefings cleanly`() {
        assertEquals(PhoneQueryKind.NOTIFICATIONS, PhoneContextQueryEngine.classifyQuery("Anything urgent on WhatsApp?"))
        assertEquals(PhoneQueryKind.MISSED_CALLS, PhoneContextQueryEngine.classifyQuery("Any missed calls today?"))
        assertEquals(PhoneQueryKind.EXPENSES_AND_BILLS, PhoneContextQueryEngine.classifyQuery("How much did I spend this week?"))
        assertEquals(PhoneQueryKind.MEDIA_SEARCH, PhoneContextQueryEngine.classifyQuery("Open my Aadhaar PDF"))
        assertEquals(PhoneQueryKind.DAILY_BRIEFING, PhoneContextQueryEngine.classifyQuery("Give me my morning briefing"))

        // Verify PhoneActionDispatcher does NOT steal "Open my Aadhaar PDF" as an app launch
        assertNull(PhoneActionDispatcher.parseAction("Open my Aadhaar PDF"))
    }

    @Test
    fun `partial ASR prefetcher triggers calendar and contact warming accurately`() {
        assertTrue(PartialAsrPrefetcher.shouldPrefetchCalendar("what's on my schedule today"))
        assertTrue(PartialAsrPrefetcher.shouldPrefetchContacts("call my friend 90361"))
        assertFalse(PartialAsrPrefetcher.shouldPrefetchCalendar("hello orbit"))
        val tokens = PartialAsrPrefetcher.extractCandidateTokens("so call Aman tomorrow!")
        assertEquals(listOf("call", "Aman", "tomorrow"), tokens)
    }
}
