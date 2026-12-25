package com.praxis.orbit.intelligence

import com.praxis.orbit.modelmanager.Gemma4GpuTier
import com.praxis.orbit.modelmanager.LiteRtModelDownloader
import com.praxis.orbit.retrieval.PhoneContextQueryEngine
import com.praxis.orbit.retrieval.PhoneQueryKind
import com.praxis.orbit.voice.StreamingTtsBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class PrefillAndStreamingOptimizationTest {

    @Test
    fun `routes casual chat to lightweight no-tool conversation and tool turns to WITH_TOOLS`() {
        assertEquals(
            ConversationProfile.CHAT_NO_TOOLS,
            LiteRtGpuSLMEngine.classifyConversationProfile("I feel kind of drained after work today")
        )
        assertEquals(
            ConversationProfile.CHAT_NO_TOOLS,
            LiteRtGpuSLMEngine.classifyConversationProfile("Give me one calm way to reset my evening")
        )
        assertEquals(
            ConversationProfile.WITH_TOOLS,
            LiteRtGpuSLMEngine.classifyConversationProfile("Remind me to call Rohan tomorrow at 6 pm")
        )
        assertEquals(
            ConversationProfile.WITH_TOOLS,
            LiteRtGpuSLMEngine.classifyConversationProfile("Search my bike insurance policy")
        )
        assertEquals(
            ConversationProfile.WITH_TOOLS,
            LiteRtGpuSLMEngine.classifyConversationProfile(
                userInput = "When does it expire?",
                extraContext = "Active Document: bike_ins.jpg (Insurance Policy)"
            )
        )
    }

    @Test
    fun `keeps warm tool session sticky on casual follow-ups to avoid unnecessary KV rotations`() {
        assertEquals(
            ConversationProfile.WITH_TOOLS,
            LiteRtGpuSLMEngine.resolveNextProfile(
                currentProfile = ConversationProfile.WITH_TOOLS,
                desiredProfile = ConversationProfile.CHAT_NO_TOOLS,
                needsRotation = false
            )
        )
        assertEquals(
            ConversationProfile.WITH_TOOLS,
            LiteRtGpuSLMEngine.resolveNextProfile(
                currentProfile = ConversationProfile.CHAT_NO_TOOLS,
                desiredProfile = ConversationProfile.WITH_TOOLS,
                needsRotation = false
            )
        )
        assertEquals(
            ConversationProfile.CHAT_NO_TOOLS,
            LiteRtGpuSLMEngine.resolveNextProfile(
                currentProfile = ConversationProfile.WITH_TOOLS,
                desiredProfile = ConversationProfile.CHAT_NO_TOOLS,
                needsRotation = true
            )
        )
        assertEquals(
            ConversationProfile.CHAT_NO_TOOLS,
            LiteRtGpuSLMEngine.resolveNextProfile(
                currentProfile = null,
                desiredProfile = ConversationProfile.CHAT_NO_TOOLS,
                needsRotation = false
            )
        )
    }

    @Test
    fun `streaming tts buffer flushes first natural clause early without splitting numbers or times`() {
        val spoken = mutableListOf<String>()
        val buffer = StreamingTtsBuffer { spoken += it }

        // Should NOT split inside currency/time or short opener
        buffer.appendToken("Your policy costs ₹68,500 at 10:30, ")
        assertEquals(1, spoken.size)
        assertEquals("Your policy costs ₹68,500 at 10:30,", spoken[0])

        // After first chunk, switches back to full sentence boundaries (comma does not split!)
        buffer.appendToken("and if you renew it before Friday, ")
        assertEquals(1, spoken.size)
        buffer.appendToken("you keep the discount.")
        assertEquals(2, spoken.size)
        assertEquals("and if you renew it before Friday, you keep the discount.", spoken[1])

        buffer.flushRemaining()
        assertEquals(2, spoken.size)
    }

    @Test
    fun `streaming tts buffer waits on short opener clauses`() {
        val spoken = mutableListOf<String>()
        val buffer = StreamingTtsBuffer { spoken += it }

        buffer.appendToken("Hey friend, ")
        assertTrue(spoken.isEmpty())
        buffer.appendToken("everything looks clear today.")
        assertEquals(1, spoken.size)
        assertEquals("Hey friend, everything looks clear today.", spoken[0])
    }

    @Test
    fun `fast paths catch reminder, vault, and media lookups while skipping mutations`() {
        // Reminder queries -> deterministic SCHEDULE_LOOKUP
        assertEquals(PhoneQueryKind.SCHEDULE_LOOKUP, PhoneContextQueryEngine.classifyQuery("what are my reminders today?"))
        assertEquals(PhoneQueryKind.SCHEDULE_LOOKUP, PhoneContextQueryEngine.classifyQuery("show my reminders"))
        assertEquals(PhoneQueryKind.SCHEDULE_LOOKUP, PhoneContextQueryEngine.classifyQuery("any reminders tomorrow"))
        assertEquals(PhoneQueryKind.SCHEDULE_LOOKUP, PhoneContextQueryEngine.classifyQuery("what tasks do i have"))

        // Reminder mutations -> must NOT be hijacked by lookup fast path
        assertNull(PhoneContextQueryEngine.classifyQuery("set a reminder to buy milk at 6 pm"))
        assertNull(PhoneContextQueryEngine.classifyQuery("cancel my reminder for dinner"))

        // Vault lookups
        assertEquals(PhoneQueryKind.VAULT_SEARCH, PhoneContextQueryEngine.classifyQuery("check my pan card"))
        assertEquals(PhoneQueryKind.VAULT_SEARCH, PhoneContextQueryEngine.classifyQuery("when does my passport expire?"))
        assertEquals(PhoneQueryKind.VAULT_SEARCH, PhoneContextQueryEngine.classifyQuery("read my lab report"))
        assertEquals(PhoneQueryKind.VAULT_SEARCH, PhoneContextQueryEngine.classifyQuery("check my vault"))

        // Media lookups
        assertEquals(PhoneQueryKind.MEDIA_SEARCH, PhoneContextQueryEngine.classifyQuery("grab my invoice pdf"))
        assertEquals(PhoneQueryKind.MEDIA_SEARCH, PhoneContextQueryEngine.classifyQuery("where is my screenshot"))

        // ReflexRouter catches reminder read queries
        assertTrue(ReflexRouter.route("what are my reminders today?") is ReflexResult.ScheduleQuery)
        assertTrue(ReflexRouter.route("any reminders tomorrow") is ReflexResult.ScheduleQuery)
    }

    @Test
    fun `model tier resolver supports E2B fallback and defaults safely to E4B`() {
        assertEquals(Gemma4GpuTier.E2B_GPU, Gemma4GpuTier.fromId(null))
        assertEquals(Gemma4GpuTier.E2B_GPU, Gemma4GpuTier.fromId("unknown"))
        assertEquals(Gemma4GpuTier.E4B_GPU, Gemma4GpuTier.fromId("E4B_GPU"))
        assertTrue(Gemma4GpuTier.E2B_GPU.sizeBytes < Gemma4GpuTier.E4B_GPU.sizeBytes)
        assertFalse(Gemma4GpuTier.E2B_GPU.fileName == Gemma4GpuTier.E4B_GPU.fileName)

        val dir = createTempDirectory("orbit_tier_test").toFile()
        try {
            assertFalse(LiteRtModelDownloader.hasTierInstalled(dir, Gemma4GpuTier.E2B_GPU))
            assertNull(LiteRtModelDownloader.activeModelFile(dir, Gemma4GpuTier.E2B_GPU))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `backend preference enum exposes GPU, NPU_AUTO, and CPU`() {
        val names = LiteRtBackendPreference.entries.map { it.name }.toSet()
        assertTrue(names.contains("GPU"))
        assertTrue(names.contains("NPU_AUTO"))
        assertTrue(names.contains("CPU"))
    }
}
