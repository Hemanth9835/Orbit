package com.praxis.orbit.intelligence

import com.praxis.orbit.execution.ParsedPhoneAction
import com.praxis.orbit.execution.PhoneActionDispatcher
import com.praxis.orbit.memory.LocalSemanticEmbedder
import com.praxis.orbit.memory.QuantizedEmbedding
import com.praxis.orbit.memory.SemanticEmbedder
import com.praxis.orbit.retrieval.PartialAsrPrefetcher
import com.praxis.orbit.retrieval.PhoneContextQueryEngine
import com.praxis.orbit.retrieval.PhoneQueryKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Chapter2ScoutAndRouterTest {

    @After
    fun tearDown() {
        LocalSemanticEmbedder.attachNeuralDelegate(null)
    }

    @Test
    fun `confirm once modifier guard blocks edits, dates, numbers, and long overrides`() {
        assertTrue(ConfirmOnceActionGate.isAffirmative("Yes please"))
        assertTrue(ConfirmOnceActionGate.isAffirmative("You have to"))
        assertTrue(ConfirmOnceActionGate.isAffirmative("Lock it in"))

        assertFalse(ConfirmOnceActionGate.isAffirmative("Yes set it for tomorrow at 8:30 instead"))
        assertFalse(ConfirmOnceActionGate.isAffirmative("Yes, make it 9 PM"))
        assertFalse(ConfirmOnceActionGate.isAffirmative("Yeah but remind Vinayak"))
        assertFalse(ConfirmOnceActionGate.isAffirmative("Okay call Mredhul instead of Bhavneet"))
    }

    @Test
    fun `scout expands calendar triggers to presentation and appointment while keeping hello orbit false`() {
        assertTrue(PartialAsrPrefetcher.shouldPrefetchCalendar("tomorrow is the presentation at 9"))
        assertTrue(PartialAsrPrefetcher.shouldPrefetchCalendar("when is my dentist appointment"))
        assertFalse(PartialAsrPrefetcher.shouldPrefetchCalendar("hello orbit"))
    }

    @Test
    fun `natural paraphrases match dispatcher navigation and context query engine`() {
        val nav = PhoneActionDispatcher.parseAction("show me the way to Indiranagar Metro")
        assertTrue(nav is ParsedPhoneAction.Navigate)
        assertEquals("Indiranagar Metro", (nav as ParsedPhoneAction.Navigate).destination)

        assertEquals(
            PhoneQueryKind.NOTIFICATIONS,
            PhoneContextQueryEngine.classifyQuery("any update from Aman on phone")
        )
        assertEquals(
            PhoneQueryKind.EXPENSES_AND_BILLS,
            PhoneContextQueryEngine.classifyQuery("how much money went out this week")
        )
    }

    @Test
    fun `semantic intent router classifies paraphrased phone queries when neural embedder active`() {
        val fakeEmbedder = object : SemanticEmbedder {
            override val dimensions = 384
            override val modelVersion = 2
            override fun embed(text: String): QuantizedEmbedding {
                val lower = text.lowercase()
                val vec = ByteArray(384)
                when {
                    lower.contains("missed") || lower.contains("rang") || lower.contains("someone try calling") -> {
                        vec[0] = 120; vec[1] = 30
                    }
                    lower.contains("unread") || lower.contains("notifications") -> {
                        vec[2] = 120
                    }
                    lower.contains("spend") || lower.contains("bills") -> {
                        vec[3] = 120
                    }
                    else -> {
                        vec[4] = 120
                    }
                }
                return QuantizedEmbedding(vec, normScale = 0.01f, modelVersion = 2)
            }

            override fun cosineSimilarity(a: ByteArray, b: ByteArray): Double {
                return LocalSemanticEmbedder.cosineSimilarity(a, b)
            }
        }
        LocalSemanticEmbedder.attachNeuralDelegate(fakeEmbedder)

        assertEquals(
            PhoneQueryKind.MISSED_CALLS,
            SemanticIntentRouter.classifyFastPhoneQueryOrNull("did someone try calling while I was away")
        )
        assertNull(
            SemanticIntentRouter.classifyFastPhoneQueryOrNull("remind me tomorrow at 8:30 AM")
        )
    }

    @Test
    fun `alarm requests with polite phrasing route to schedule action and bypass private memory`() {
        val route1 = AgentToolRouter.route("Can you keep an alarm at 7 PM tomorrow so as to get groceries?")
        assertEquals(SpecialistRoute.SCHEDULE_ACTION, route1)

        val route2 = AgentToolRouter.route("Set an alarm tomorrow at 7 PM to get groceries")
        assertEquals(SpecialistRoute.SCHEDULE_ACTION, route2)

        val route3 = AgentToolRouter.route("Remind me to call Mom tomorrow at 10 AM")
        assertEquals(SpecialistRoute.SCHEDULE_ACTION, route3)
    }
}
