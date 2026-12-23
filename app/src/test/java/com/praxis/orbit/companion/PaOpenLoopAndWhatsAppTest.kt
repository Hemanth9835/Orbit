package com.praxis.orbit.companion

import com.praxis.orbit.ingestion.CrossAppSignal
import com.praxis.orbit.ingestion.CrossAppSignalExtractor
import com.praxis.orbit.ingestion.CrossAppSignalKind
import com.praxis.orbit.ingestion.WhatsAppChatExportParser
import com.praxis.orbit.productivity.ProactiveBriefingWorker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PaOpenLoopAndWhatsAppTest {

    @Test
    fun extractsLinkedInJobLinkFromDeepakSirAndSkipsTrackingOrOtp() {
        val sig = CrossAppSignalExtractor.extract(
            senderOrTitle = "Deepak Sir",
            body = "Check this role and apply today https://www.linkedin.com/jobs/view/1234567890",
            appLabel = "WhatsApp"
        )
        assertNotNull(sig)
        assertEquals(CrossAppSignalKind.SHARED_LINK_ACTION, sig?.kind)
        assertEquals("Job link: Deepak Sir", sig?.title)
        assertEquals("https://www.linkedin.com/jobs/view/1234567890", sig?.url)

        val otp = CrossAppSignalExtractor.extract(
            senderOrTitle = "Bank",
            body = "Your OTP is 123456 https://example.com/verify",
            appLabel = "Messages"
        )
        assertEquals(null, otp)
    }

    @Test
    fun parsesWhatsAppAndroidAndIosExportsIntoDeduplicatedSignals() {
        val androidExport = """
            19/12/26, 9:15 am - Messages and calls are end-to-end encrypted.
            19/12/26, 10:02 am - Deepak Sir: Apply here https://www.linkedin.com/jobs/view/1111
            19/12/26, 10:03 am - Deepak Sir: Another good opening
            https://www.linkedin.com/jobs/view/2222
            19/12/26, 10:04 am - Deepak Sir: <Media omitted>
            20/12/26, 11:00 am - Deepak Sir: Apply here https://www.linkedin.com/jobs/view/1111
            [20/12/26, 12:30:00] Vinayak: Please send the bike RC pdf
        """.trimIndent()

        assertTrue(WhatsAppChatExportParser.looksLikeWhatsAppExport(androidExport))
        val result = WhatsAppChatExportParser.parseText(androidExport)
        assertEquals(3, result.signals.size)
        assertTrue(result.signals.any { it.url == "https://www.linkedin.com/jobs/view/1111" })
        assertTrue(result.signals.any { it.url == "https://www.linkedin.com/jobs/view/2222" })
        assertTrue(result.signals.any { it.kind == CrossAppSignalKind.PROMISE_FOLLOW_UP && it.senderOrApp == "Vinayak" })
    }

    @Test
    fun parsesWhatsAppZipArchiveExport() {
        val content = "20/12/26, 6:00 pm - Deepak Sir: Referral link https://www.linkedin.com/jobs/view/9999\n"
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("WhatsApp Chat with Deepak Sir.txt"))
            zos.write(content.toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()
        }

        val parsed = WhatsAppChatExportParser.parseZipStream(ByteArrayInputStream(baos.toByteArray()))
        assertEquals("Deepak Sir", parsed.chatLabel)
        assertEquals(1, parsed.signals.size)
        assertEquals("https://www.linkedin.com/jobs/view/9999", parsed.signals.first().url)
    }

    @Test
    fun autoClosesMatchingBillWhenPaymentConfirmationArrives() {
        val billLoop = PaOpenLoopEngine.signalToLoop(
            CrossAppSignal(
                kind = CrossAppSignalKind.EMI_OR_BILL,
                title = "Bill Due: ₹12,480 (HDFC Card)",
                summary = "HDFC credit card bill due tomorrow",
                senderOrApp = "HDFC Card",
                amountText = "₹12,480",
                dateHint = "tomorrow"
            )
        )
        val (updated, closed) = PaOpenLoopEngine.autoClosePaidBills(
            loops = listOf(billLoop),
            senderOrTitle = "HDFC Bank",
            body = "Payment received of Rs. 12,480. Thank you for your payment."
        )
        assertEquals(1, closed)
        assertEquals(PaLoopStatus.DONE, updated.first().status)
    }

    @Test
    fun capsTopThreeRespectsFatigueAndBuildsCalmWhisperLine() {
        val now = 1_800_000_000_000L
        val link1 = PaOpenLoopEngine.signalToLoop(
            CrossAppSignal(CrossAppSignalKind.SHARED_LINK_ACTION, "Job link: Deepak Sir", "Role 1", "Deepak Sir", url = "https://linkedin.com/jobs/1", timestampMs = now)
        )
        val link2 = PaOpenLoopEngine.signalToLoop(
            CrossAppSignal(CrossAppSignalKind.SHARED_LINK_ACTION, "Job link: Deepak Sir", "Role 2", "Deepak Sir", url = "https://linkedin.com/jobs/2", timestampMs = now - 1000)
        )
        val delivery = PaOpenLoopEngine.signalToLoop(
            CrossAppSignal(CrossAppSignalKind.DELIVERY, "Delivery: Amazon", "Arriving today", "Amazon", timestampMs = now - 2000)
        )
        val renewal = PaOpenLoopEngine.signalToLoop(
            CrossAppSignal(CrossAppSignalKind.POLICY_RENEWAL, "Renewal: Bike Insurance", "Expires soon", "Acko", timestampMs = now - 3000)
        )

        val top3 = PaOpenLoopEngine.selectTopOpenLoops(
            loops = listOf(link1, link2, delivery, renewal),
            skipCounts = emptyMap(),
            limit = 3,
            nowMs = now
        )
        assertEquals(3, top3.size)
        assertEquals("Deepak Sir sent 2 links · tap", PaOpenLoopEngine.buildWhisperLine(listOf(link1, link2)))

        // Skipping DELIVERY 3 times silences it permanently
        val fatigued = PaOpenLoopEngine.selectTopOpenLoops(
            loops = listOf(delivery),
            skipCounts = mapOf(CrossAppSignalKind.DELIVERY.name to 3),
            nowMs = now
        )
        assertTrue(fatigued.isEmpty())
        assertEquals("", PaOpenLoopEngine.buildWhisperLine(emptyList()))
    }

    @Test
    fun nightPromptIncludesOpenLoopsAndBriefingSeparatesPostponedFromBills() {
        val loop = PaOpenLoopEngine.signalToLoop(
            CrossAppSignal(CrossAppSignalKind.SHARED_LINK_ACTION, "Job link: Deepak Sir", "Backend role", "Deepak Sir", url = "https://linkedin.com/jobs/77")
        )
        val prompt = CounterfactualNightWorker.buildNightlyConsolidationPrompt(openLoops = listOf(loop))
        assertTrue(prompt.contains("Open loops:"))
        assertTrue(prompt.contains("Job link: Deepak Sir"))

        val text = ProactiveBriefingWorker.formatBriefingNotification(
            birthdaysCount = 0,
            neglectedCount = 0,
            unpaidBillsCount = 0,
            legalCount = 0,
            postponedCount = 2
        ).orEmpty()
        assertTrue(text.contains("2 postponed task(s)"))
        assertFalse(text.contains("pending bill"))
    }
}
