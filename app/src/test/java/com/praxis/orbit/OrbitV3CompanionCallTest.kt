package com.praxis.orbit

import com.praxis.orbit.benchmark.BudgetPhoneProfile
import com.praxis.orbit.brain.AutoGraphLinker
import com.praxis.orbit.call.OrbitCallController
import com.praxis.orbit.call.OrbitCallScheduler
import com.praxis.orbit.companion.CallTriggerReason
import com.praxis.orbit.companion.CallTurnRecord
import com.praxis.orbit.companion.CounterfactualNightWorker
import com.praxis.orbit.companion.DecisionSimulatorEngine
import com.praxis.orbit.companion.LifeDossierBuilder
import com.praxis.orbit.companion.MoodDetector
import com.praxis.orbit.companion.PostCallMemoryExtractor
import com.praxis.orbit.companion.ProactiveCompanionEngine
import com.praxis.orbit.companion.UserMood
import com.praxis.orbit.data.brain.BrainCommitment
import com.praxis.orbit.data.brain.BrainCommitmentKind
import com.praxis.orbit.data.brain.BrainEdgeRelation
import com.praxis.orbit.data.brain.BrainEntity
import com.praxis.orbit.data.brain.BrainEntityType
import com.praxis.orbit.data.brain.BrainSensitivity
import com.praxis.orbit.data.brain.BrainSession
import com.praxis.orbit.data.brain.BrainSessionChannel
import com.praxis.orbit.intelligence.MockSLMEngine
import com.praxis.orbit.intelligence.PromptTemplateManager
import com.praxis.orbit.voice.TextToSpeechController
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class OrbitV3CompanionCallTest {

    @Test
    fun moodDetector_detectsEnglishAndHinglishMoodsWithProsody() {
        assertEquals(UserMood.TIRED, MoodDetector.detect("Aaj bahut thak gaya yaar, long day"))
        assertEquals(UserMood.STRESSED, MoodDetector.detect("I am super stressed about the deadline"))
        assertEquals(UserMood.EXCITED, MoodDetector.detect("Maza aa gaya! I passed the interview!"))
        assertEquals(UserMood.LOW, MoodDetector.detect("Feeling really down and disappointed today"))
        assertTrue(UserMood.TIRED.ttsSpeechRate < 1.0f)
        assertTrue(UserMood.EXCITED.ttsSpeechRate > 1.0f)
    }

    @Test
    fun proactiveCompanion_quietHoursAndPersonalizedUserNameGreetings() {
        assertTrue(ProactiveCompanionEngine.isWithinQuietHours(hourOfDay = 23, quietStart = 23, quietEnd = 7))
        assertTrue(ProactiveCompanionEngine.isWithinQuietHours(hourOfDay = 3, quietStart = 23, quietEnd = 7))
        assertFalse(ProactiveCompanionEngine.isWithinQuietHours(hourOfDay = 9, quietStart = 23, quietEnd = 7))

        val manual = ProactiveCompanionEngine.buildCallOpener(
            userName = "Aarav",
            hourOfDay = 15,
            reason = CallTriggerReason.MANUAL_USER_CALL
        )
        assertTrue(manual.spokenGreeting.contains("Hi Aarav"))
        assertTrue(manual.spokenGreeting.contains("how are you", ignoreCase = true))

        val postponement = BrainCommitment(
            id = 1,
            title = "Resume rewrite",
            normalizedTitle = "resume rewrite",
            kind = BrainCommitmentKind.PROMISE,
            postponeCount = 3,
            lastPostponeReason = "too tired",
            createdAt = 1_000L,
            updatedAt = 2_000L
        )
        val nudge = ProactiveCompanionEngine.buildCallOpener(
            userName = "Aarav",
            hourOfDay = 10,
            reason = CallTriggerReason.POSTPONEMENT_CHECK_IN,
            topPostponement = postponement
        )
        assertTrue(nudge.spokenGreeting.contains("Resume rewrite"))
        assertTrue(nudge.spokenGreeting.contains("3 times"))
    }

    @Test
    fun lifeDossierBuilder_connectsPastCallEdgesAndExcludesSecretsWithinTokenCap() = runTest {
        val brainDao = FakeBrainDao()

        brainDao.upsertSessionCascadeSafe(
            BrainSession(
                id = "call_prev",
                channel = BrainSessionChannel.CALL,
                title = "Orbit Call",
                summaryText = "Discussed preparing for the system design interview.",
                startMood = UserMood.STRESSED.name,
                endMood = UserMood.CALM.name,
                openThreadsJson = "[\"System design mock\"]",
                startedAt = 1_000L,
                endedAt = 2_000L
            )
        )
        brainDao.recordPostponement("Morning run", "overslept", now = 2_000L)
        brainDao.recordPostponement("Morning run", "rained", now = 3_000L)

        brainDao.insertEntity(
            BrainEntity(
                id = "goal-1",
                type = BrainEntityType.GOAL,
                title = "System Design Mastery",
                normalizedTitle = "system design mastery",
                summary = "Practice 2 distributed systems questions daily",
                emotionalValence = -0.6f,
                importance = 0.9f,
                sensitivity = BrainSensitivity.PRIVATE,
                lastAccessedAt = 2_000L,
                createdAt = 1_000L,
                updatedAt = 2_000L
            )
        )
        brainDao.insertEntity(
            BrainEntity(
                id = "person-1",
                type = BrainEntityType.PERSON,
                title = "Mentor Vikram",
                normalizedTitle = "mentor vikram",
                summary = "Helping with mock interviews",
                sensitivity = BrainSensitivity.PRIVATE,
                lastAccessedAt = 2_000L,
                createdAt = 1_000L,
                updatedAt = 2_000L
            )
        )
        brainDao.reinforceEdge("goal-1", "person-1", BrainEdgeRelation.INVOLVES, emotionalValence = -0.4f, now = 2_500L)

        // SECRET entity must NEVER appear in Life Dossier!
        brainDao.insertEntity(
            BrainEntity(
                id = "secret-1",
                type = BrainEntityType.SECRET,
                title = "Locker PIN",
                normalizedTitle = "locker pin",
                summary = "My secret locker code is 9988",
                sensitivity = BrainSensitivity.SECRET,
                lastAccessedAt = 2_000L,
                createdAt = 1_000L,
                updatedAt = 2_000L
            )
        )

        val dossier = LifeDossierBuilder(brainDao).build(
            userName = "Riya",
            currentQuery = "system design",
            maxDossierTokens = 340
        )

        assertEquals("Riya", dossier.userName)
        assertTrue(dossier.formattedBlock.contains("system design interview", ignoreCase = true))
        assertTrue(dossier.formattedBlock.contains("Morning run"))
        assertTrue(dossier.formattedBlock.contains("System Design Mastery"))
        assertTrue(dossier.formattedBlock.contains("Mentor Vikram"))
        assertFalse("SECRET entity leaked into Life Dossier!", dossier.formattedBlock.contains("9988"))
        assertTrue(dossier.estimatedTokens <= 360)
    }

    @Test
    fun autoGraphLinker_createsRealEdgesAndTracksEmotionalValenceAndBlocksSecrets() = runTest {
        val brainDao = FakeBrainDao()

        val result = AutoGraphLinker.processUtterance(
            text = "I am stressed because I skipped gym again while working on Android Capstone with Prof. Sharma.",
            sessionId = null,
            brainDao = brainDao,
            now = 10_000L
        )

        assertEquals(UserMood.STRESSED, result.detectedMood)
        assertTrue("Expected postponement recorded", result.recordedPostponements.any { it.contains("Gym", ignoreCase = true) })
        assertTrue("Expected real auto-created edges in brain_edges", brainDao.edges.isNotEmpty())
        assertTrue("Expected commitment linked via entityId FK", brainDao.commitments.any { it.entityId != null && it.postponeCount >= 1 })
        assertTrue("Expected negative emotional valence recorded", brainDao.entities.any { it.emotionalValence < 0f })

        // Ensure SECRET facts never create public graph edges
        val edgesBeforeSecret = brainDao.edges.size
        AutoGraphLinker.processUtterance(
            text = "My locker password is OrbitSecret99",
            sessionId = null,
            brainDao = brainDao,
            now = 11_000L
        )
        assertEquals(edgesBeforeSecret, brainDao.edges.size)
    }

    @Test
    fun decisionSimulator_detectsDilemmaAndRecords7DayFollowUp() = runTest {
        val brainDao = FakeBrainDao()
        val prompt = "Should I switch to the startup job or stay in my current role?"
        assertTrue(DecisionSimulatorEngine.isDecisionDilemma(prompt))
        assertFalse(DecisionSimulatorEngine.isDecisionDilemma("Set an alarm for 7 am"))

        val sim = DecisionSimulatorEngine.simulateAndRecord(
            userInput = prompt,
            activeGoals = listOf("Build career momentum"),
            brainDao = brainDao,
            today = LocalDate.of(2026, 12, 12)
        )

        assertNotNull(sim.savedDecisionId)
        assertEquals("2026-12-19", sim.followUpDateIso)
        assertTrue(sim.spokenResponse.contains("Honest challenge", ignoreCase = true))
        assertEquals(1, brainDao.decisions.size)
    }

    @Test
    fun postCallMemoryExtractor_capturesGoalPostponementEdgesAndSkipsFinance() = runTest {
        val brainDao = FakeBrainDao()

        val turns = listOf(
            CallTurnRecord("assistant", "Hi Aarav, how are you? How's your day going?"),
            CallTurnRecord("user", "I'm a bit tired today. I skipped gym again and I want to finish my Android capstone with Mom."),
            CallTurnRecord("user", "Also I paid 500 for dinner.")
        )

        val summary = PostCallMemoryExtractor.extractAndPersist(
            sessionId = "call_test_1",
            turns = turns,
            brainDao = brainDao
        )

        assertEquals(UserMood.TIRED, summary.dominantMood)
        assertTrue(summary.recordedPostponements.any { it.contains("Gym", ignoreCase = true) })
        assertTrue(summary.capturedItems.any { it.category == "goal" && it.nodeId != null })
        assertFalse(summary.capturedItems.any { it.category == "financial" })
        assertTrue("Expected automatic edges formed during call", summary.createdEdgesCount > 0)
        assertEquals(1, brainDao.sessions.size)
        assertEquals(3, brainDao.turns.size)
        assertEquals(1, brainDao.commitments.size)
    }

    @Test
    fun counterfactualNightWorker_buildsMorningContinuityReflection() {
        val reflection = CounterfactualNightWorker.buildMorningReflection(
            sessions = listOf(
                BrainSession(
                    id = "s1",
                    channel = BrainSessionChannel.CALL,
                    title = "Orbit Call",
                    summaryText = "User felt overwhelmed about presentation slides.",
                    startMood = UserMood.STRESSED.name,
                    endMood = UserMood.STRESSED.name,
                    startedAt = 1_000L,
                    endedAt = 2_000L
                )
            ),
            postponements = listOf(
                BrainCommitment(
                    id = 1,
                    title = "Slide deck",
                    normalizedTitle = "slide deck",
                    postponeCount = 3,
                    createdAt = 1_000L,
                    updatedAt = 2_000L
                )
            ),
            dueDecisions = emptyList()
        )
        assertTrue(reflection.contains("Slide deck"))
        assertTrue(reflection.contains("3 times"))
        assertTrue(reflection.contains("Continuity"))
    }

    @Test
    fun spokenCallSanitizer_andSentenceSplitter_andGoodbyeAndRamTiering() = runTest {
        val dirty = "<think>internal reasoning</think> **Hey Aarav!** *smiles* \n- First sentence here. Second sentence here! Third sentence? Fourth should be trimmed."
        val cleaned = PromptTemplateManager.sanitizeSpokenCallOutput(dirty, maxSentences = 3)
        assertFalse(cleaned.contains("<think>"))
        assertFalse(cleaned.contains("**"))
        assertFalse(cleaned.contains("*smiles*"))
        assertFalse(cleaned.contains("Fourth should be trimmed"))

        val sentences = TextToSpeechController.splitIntoSpokenSentences("**Hello** Aarav! How's your day going? Tell me everything.")
        assertEquals(3, sentences.size)
        assertEquals("Hello Aarav!", sentences[0])

        assertTrue(OrbitCallController.isGoodbyeUtterance("Okay chal bye talk later"))
        assertFalse(OrbitCallController.isGoodbyeUtterance("I want to study tonight"))

        val budgetProfile = BudgetPhoneProfile.selectForDeviceRam(totalRamMb = 4096L)
        assertEquals(768, budgetProfile.contextSize)
        assertEquals(2, budgetProfile.threads)

        val midrangeProfile = BudgetPhoneProfile.selectForDeviceRam(totalRamMb = 8192L)
        assertTrue(midrangeProfile.contextSize >= 1536)
        assertTrue(midrangeProfile.threads >= 4)

        val now = 1_700_000_000_000L
        val next = OrbitCallScheduler.computeNextTriggerMillis(hour = 8, minute = 30, nowMillis = now)
        assertTrue(next > now)

        val mockReply = MockSLMEngine().converseInCall(
            userName = "Aarav",
            userInput = "I skipped gym again today",
            lifeDossier = "Postponed Watchlist: Gym [pushed 2x]"
        )
        assertTrue(mockReply.contains("Aarav"))
    }
}
