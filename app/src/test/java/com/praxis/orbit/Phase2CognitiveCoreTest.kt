package com.praxis.orbit

import com.praxis.orbit.agents.FinanceCAAgent
import com.praxis.orbit.data.MemoryEntryEntity
import com.praxis.orbit.data.SensitivityTier
import com.praxis.orbit.data.lifegraph.LifeGraphDao
import com.praxis.orbit.data.lifegraph.LifeGraphEdgeEntity
import com.praxis.orbit.data.lifegraph.LifeGraphEmbeddingEntity
import com.praxis.orbit.data.lifegraph.LifeGraphEventEntity
import com.praxis.orbit.data.lifegraph.LifeGraphNodeEntity
import com.praxis.orbit.data.lifegraph.LifeGraphNodeType
import com.praxis.orbit.data.lifegraph.LifeGraphRelation
import com.praxis.orbit.data.lifegraph.LifeGraphSensitivity
import com.praxis.orbit.intelligence.AgentToolRouter
import com.praxis.orbit.intelligence.ChiefOfStaffResult
import com.praxis.orbit.intelligence.ChronosTemporalParser
import com.praxis.orbit.intelligence.ContextManager
import com.praxis.orbit.intelligence.DateTimeResolver
import com.praxis.orbit.intelligence.DialogueFrameManager
import com.praxis.orbit.intelligence.FakeGraphDao
import com.praxis.orbit.intelligence.FakeMemoryDao
import com.praxis.orbit.intelligence.FastIntentRouter
import com.praxis.orbit.intelligence.MockSLMEngine
import com.praxis.orbit.intelligence.OrbitChiefOfStaff
import com.praxis.orbit.intelligence.SpecialistRoute
import com.praxis.orbit.memory.LifeGraphRetriever
import com.praxis.orbit.memory.LocalSemanticEmbedder
import com.praxis.orbit.memory.MemoryWriteGate
import com.praxis.orbit.models.TaskActionType
import com.praxis.orbit.orchestrator.ActionOrchestrator
import com.praxis.orbit.perception.ReceiptAndDocumentParser
import com.praxis.orbit.perception.SmsExpenseScanner
import com.praxis.orbit.personalization.MorningBriefingBuilder
import com.praxis.orbit.repository.KnowledgeVaultRepository
import com.praxis.orbit.repository.LifeGraphRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * End-to-end Phase 2 Cognitive Core, LifeGraph Retrieval, Memory Write-Gate,
 * and Real User Capture (Error 1-5) regression suite.
 */
class Phase2CognitiveCoreTest {

    private class InMemoryLifeGraphDao : LifeGraphDao {
        val nodes = mutableMapOf<String, LifeGraphNodeEntity>()
        val edges = mutableListOf<LifeGraphEdgeEntity>()
        val embeddings = mutableMapOf<String, LifeGraphEmbeddingEntity>()
        val events = mutableListOf<LifeGraphEventEntity>()

        override suspend fun insertNode(node: LifeGraphNodeEntity) { nodes[node.id] = node }
        override suspend fun insertNodesIgnore(nodes: List<LifeGraphNodeEntity>) { nodes.forEach { this.nodes.putIfAbsent(it.id, it) } }
        override suspend fun updateNode(node: LifeGraphNodeEntity): Int {
            return if (nodes.containsKey(node.id)) { nodes[node.id] = node; 1 } else 0
        }
        override suspend fun getNodeById(id: String): LifeGraphNodeEntity? = nodes[id]
        override suspend fun findActiveNodeByNormalizedTitleAndType(normalizedTitle: String, type: String): LifeGraphNodeEntity? =
            nodes.values.firstOrNull { it.normalizedTitle == normalizedTitle && it.type == type && it.deletedAtEpochMs == null }
        override fun observeActiveNodes(): Flow<List<LifeGraphNodeEntity>> = flowOf(nodes.values.filter { it.deletedAtEpochMs == null })
        override fun observeActiveNodesByType(type: String): Flow<List<LifeGraphNodeEntity>> =
            flowOf(nodes.values.filter { it.type == type && it.deletedAtEpochMs == null })
        override suspend fun getRecentNonSecretNodes(limit: Int): List<LifeGraphNodeEntity> =
            nodes.values.filter { it.deletedAtEpochMs == null && it.sensitivity != LifeGraphSensitivity.SECRET }.take(limit)
        override suspend fun searchNonSecretNodesFts(ftsQuery: String, limit: Int): List<LifeGraphNodeEntity> {
            val terms = ftsQuery.lowercase().split(" or ", " ").map { it.replace("*", "").trim() }.filter { it.length >= 2 }
            return nodes.values.filter { n ->
                n.deletedAtEpochMs == null &&
                    n.sensitivity != LifeGraphSensitivity.SECRET &&
                    terms.any { t -> n.title.lowercase().contains(t) || n.summary.lowercase().contains(t) }
            }.take(limit)
        }
        override suspend fun searchSecretNodesFts(ftsQuery: String, limit: Int): List<LifeGraphNodeEntity> {
            val terms = ftsQuery.lowercase().split(" or ", " ").map { it.replace("*", "").trim() }.filter { it.length >= 2 }
            return nodes.values.filter { n ->
                n.deletedAtEpochMs == null &&
                    n.sensitivity == LifeGraphSensitivity.SECRET &&
                    terms.any { t -> n.title.lowercase().contains(t) || n.summary.lowercase().contains(t) }
            }.take(limit)
        }
        override suspend fun softDeleteNode(id: String, deletedAtEpochMs: Long) {
            nodes[id]?.let { nodes[id] = it.copy(deletedAtEpochMs = deletedAtEpochMs) }
        }
        override suspend fun restoreNode(id: String, nowEpochMs: Long) {
            nodes[id]?.let { nodes[id] = it.copy(deletedAtEpochMs = null, updatedAtEpochMs = nowEpochMs) }
        }
        override suspend fun insertEdgeIgnore(edge: LifeGraphEdgeEntity): Long { edges += edge; return edges.size.toLong() }
        override suspend fun insertEdgesIgnore(edges: List<LifeGraphEdgeEntity>) { this.edges += edges }
        override suspend fun getEdgesFrom(nodeId: String): List<LifeGraphEdgeEntity> = edges.filter { it.sourceId == nodeId }
        override suspend fun getEdgesTo(nodeId: String): List<LifeGraphEdgeEntity> = edges.filter { it.targetId == nodeId }
        override suspend fun getOneHopNeighborsNonSecret(seedNodeIds: List<String>, limit: Int): List<LifeGraphNodeEntity> {
            val ids = buildSet {
                edges.forEach { e ->
                    if (e.sourceId in seedNodeIds) add(e.targetId)
                    if (e.targetId in seedNodeIds) add(e.sourceId)
                }
            }
            return ids.mapNotNull { nodes[it] }
                .filter { it.deletedAtEpochMs == null && it.sensitivity != LifeGraphSensitivity.SECRET }
                .take(limit)
        }
        override suspend fun upsertEmbedding(embedding: LifeGraphEmbeddingEntity) { embeddings[embedding.nodeId] = embedding }
        override suspend fun getActiveNonSecretEmbeddings(): List<LifeGraphEmbeddingEntity> =
            embeddings.values.filter { nodes[it.nodeId]?.sensitivity != LifeGraphSensitivity.SECRET }
        override suspend fun insertEvent(event: LifeGraphEventEntity) { events += event }
        override suspend fun insertEventsIgnore(events: List<LifeGraphEventEntity>) { this.events += events }
        override suspend fun getEventsForNode(nodeId: String, limit: Int): List<LifeGraphEventEntity> =
            events.filter { it.primaryNodeId == nodeId }.take(limit)
        override suspend fun getAllNodesForBackup(): List<LifeGraphNodeEntity> = nodes.values.toList()
        override suspend fun getAllEdgesForBackup(): List<LifeGraphEdgeEntity> = edges.toList()
        override suspend fun getAllEventsForBackup(): List<LifeGraphEventEntity> = events.toList()
    }

    @Test
    fun `fixes all 4 real user failure captures cleanly`() {
        val today = LocalDate.of(2026, 12, 1)

        // Error 1: "hello set an alarm for 6:00 p.m. on 7th December"
        val q1 = FastIntentRouter.routeOrNull("hello set an alarm for 6:00 p.m. on 7th December")
        assertNotNull(q1)
        val t1 = q1!!.tasks.first()
        assertEquals(TaskActionType.ALARM, t1.actionType)
        assertEquals("18:00", t1.startTime)
        assertEquals("7th December", t1.rawDateText)
        assertEquals(LocalDate.of(2026, 12, 7), DateTimeResolver.parseDate(t1.rawDateText!!, today))
        assertEquals("Alarm", t1.title)

        // Error 2: "I have a meeting that 6 in the evening today create an alarm for that"
        val q2 = FastIntentRouter.routeOrNull("I have a meeting that 6 in the evening today create an alarm for that")
        assertNotNull(q2)
        val t2 = q2!!.tasks.first()
        assertEquals(TaskActionType.ALARM, t2.actionType)
        assertEquals("18:00", t2.startTime)
        assertEquals("today", t2.rawDateText)
        assertNull("Must never hallucinate 6m duration from '6 in the evening'", t2.durationMinutes)
        assertEquals("Meeting", t2.title)

        // Error 4: "set an alarm for 6:00 p.m. today"
        val q4 = FastIntentRouter.routeOrNull("set an alarm for 6:00 p.m. today")
        assertNotNull(q4)
        val t4 = q4!!.tasks.first()
        assertEquals(TaskActionType.ALARM, t4.actionType)
        assertEquals("18:00", t4.startTime)
        assertEquals("today", t4.rawDateText)
        assertEquals("Alarm", t4.title)

        // Error 5: "set a calendar meeting for 12 December 1:00 p.m."
        val q5 = FastIntentRouter.routeOrNull("set a calendar meeting for 12 December 1:00 p.m.")
        assertNotNull(q5)
        val t5 = q5!!.tasks.first()
        assertEquals(TaskActionType.CALENDAR_EVENT, t5.actionType)
        assertEquals("13:00", t5.startTime)
        assertEquals("12 December", t5.rawDateText)
        assertEquals(LocalDate.of(2026, 12, 12), DateTimeResolver.parseDate(t5.rawDateText!!, today))
        assertEquals("Meeting", t5.title)
    }

    @Test
    fun `DialogueFrameManager patches follow-up slots without string concatenation corruption`() = runTest {
        val frameManager = DialogueFrameManager()
        val coordinator = OrbitChiefOfStaff(
            actionOrchestrator = ActionOrchestrator(),
            dialogueFrameManager = frameManager
        )
        val mockEngine = MockSLMEngine()

        // Turn 1: Set initial alarm
        val r1 = coordinator.handleTurn(
            rawUserInput = "set an alarm for 6:00 p.m. today",
            resolvedInputForAction = "set an alarm for 6:00 p.m. today",
            slmEngine = mockEngine,
            sessionId = "s1"
        )
        assertTrue(r1 is ChiefOfStaffResult.ActionProposals)
        assertEquals("18:00", (r1 as ChiefOfStaffResult.ActionProposals).response.tasks.first().startTime)

        // Turn 2: Follow-up time patch ("make it 7:30 pm")
        val r2 = coordinator.handleTurn(
            rawUserInput = "make it 7:30 pm",
            resolvedInputForAction = "make it 7:30 pm",
            slmEngine = mockEngine,
            sessionId = "s1"
        )
        assertTrue(r2 is ChiefOfStaffResult.ActionProposals)
        val patchedTask = (r2 as ChiefOfStaffResult.ActionProposals).response.tasks.first()
        assertEquals("19:30", patchedTask.startTime)
        assertEquals("today", patchedTask.rawDateText)
        assertEquals(TaskActionType.ALARM, patchedTask.actionType)

        // Standalone long sentence containing "that" must NOT trigger ContextManager follow-up
        assertFalse(
            ContextManager().isLikelyFollowUp("I have a meeting that 6 in the evening today create an alarm for that")
        )
    }

    @Test
    fun `alarm request does not trigger memory retrieval or leak private vault data`() = runTest {
        val brainDao = FakeBrainDao()
        val coordinator = OrbitChiefOfStaff(
            actionOrchestrator = ActionOrchestrator(),
            brainDao = brainDao
        )
        val mockEngine = MockSLMEngine()

        brainDao.insertRhythm(
            com.praxis.orbit.data.brain.BrainRhythm(
                key = "sleep_window",
                category = "TIME_ANCHOR",
                valueText = "Sleeps 11 PM to 7 AM",
                updatedAt = System.currentTimeMillis()
            )
        )

        val result = coordinator.handleTurn(
            rawUserInput = "Hey Orbit, set an alarm for tomorrow at 7 PM to get groceries",
            resolvedInputForAction = "Hey Orbit, set an alarm for tomorrow at 7 PM to get groceries",
            slmEngine = mockEngine,
            sessionId = "s_privacy_test"
        )

        assertTrue(result is ChiefOfStaffResult.ActionProposals)
        val proposals = (result as ChiefOfStaffResult.ActionProposals)
        val task = proposals.response.tasks.first()
        assertEquals("Get groceries", task.title)
        assertEquals("19:00", task.startTime)
        assertEquals("tomorrow", task.rawDateText)
        assertEquals(TaskActionType.ALARM, task.actionType)
        assertFalse(proposals.spokenSummary.contains("Sleeps"))
        assertFalse(proposals.spokenSummary.contains("Rhythms"))
    }

    @Test
    fun `MemoryWriteGate prevents question self-poisoning and substring false positives`() {
        assertNull(MemoryWriteGate.evaluate("What is my Wi-Fi password?"))
        assertNull(MemoryWriteGate.evaluate("Who is my landlord?"))
        assertNull(MemoryWriteGate.evaluate("I went shopping today"))
        assertNull(MemoryWriteGate.evaluate("There are a billion stars"))
        assertNull(MemoryWriteGate.evaluate("my alarm didn't ring this morning"))
        assertNull(MemoryWriteGate.evaluate("Set an alarm for 6 PM"))

        val secret = MemoryWriteGate.evaluate("My Wi-Fi password is Orbit@2026")
        assertNotNull(secret)
        assertEquals(SensitivityTier.SECRET, secret!!.sensitivityTier)
        assertEquals(LifeGraphNodeType.SECRET, secret.nodeType)

        val fact = MemoryWriteGate.evaluate("My landlord Suresh lives in Indiranagar")
        assertNotNull(fact)
        assertEquals(LifeGraphNodeType.NOTE, fact!!.nodeType)
        assertEquals(SensitivityTier.NORMAL, fact.sensitivityTier)
    }

    @Test
    fun `LifeGraphRetriever fuses semantic INT8 vectors with 1-hop graph expansion and enforces secret gating`() = runTest {
        val brainDao = FakeBrainDao()
        val brainRepo = com.praxis.orbit.repository.BrainRepository(brainDao)
        val rahulId = brainRepo.upsertEntityWithEmbedding(
            com.praxis.orbit.data.brain.BrainEntityType.PERSON,
            "Rahul",
            "Close college friend"
        )
        val dinnerId = brainRepo.upsertEntityWithEmbedding(
            com.praxis.orbit.data.brain.BrainEntityType.FACT,
            "Dinner with Rahul",
            "Great catch-up dinner at Koramangala"
        )
        val secretId = brainRepo.upsertEntityWithEmbedding(
            com.praxis.orbit.data.brain.BrainEntityType.SECRET,
            "Wi-Fi Password",
            "Orbit@2026",
            sensitivity = com.praxis.orbit.data.brain.BrainSensitivity.SECRET
        )
        brainRepo.linkEntities(dinnerId, rahulId, com.praxis.orbit.data.brain.BrainEdgeRelation.INVOLVES)
        brainRepo.linkEntities(secretId, rahulId, com.praxis.orbit.data.brain.BrainEdgeRelation.MENTIONS)

        // Semantic concept query without exact word overlap: "lease" matches "rent" cluster
        val rentEmb = LocalSemanticEmbedder.embed("Monthly rent paid to landlord")
        val leaseEmb = LocalSemanticEmbedder.embed("Tenancy lease deposit")
        assertTrue(LocalSemanticEmbedder.cosineSimilarity(rentEmb.vectorInt8, leaseEmb.vectorInt8) > 0.25)

        val retriever = LifeGraphRetriever(brainDao = brainDao)
        // Normal query pulls Rahul + 1-hop Dinner, NEVER SECRET entity
        val normalRes = retriever.retrieve("What did I do with Rahul?", limit = 4, includeSecrets = false)
        assertTrue(normalRes.isGrounded)
        assertTrue(normalRes.items.any { it.title == "Dinner with Rahul" })
        assertTrue(normalRes.items.none { it.isSecret })

        // Explicit secret query with includeSecrets=true retrieves secret
        val secretRes = retriever.retrieve("Wi-Fi password", limit = 4, includeSecrets = true)
        assertTrue(secretRes.items.any { it.title == "Wi-Fi Password" && it.isSecret })

        // MorningBriefingBuilder never leaks SECRET memories in plaintext
        val briefing = MorningBriefingBuilder.build(
            recentMemories = listOf(
                MemoryEntryEntity(
                    category = "secret",
                    subject = "Bank PIN",
                    content = "My ATM PIN is 9876",
                    source = "user_chat",
                    createdAtEpochMs = 1000L,
                    sensitivityTier = SensitivityTier.SECRET
                )
            ),
            preferredStudyHour = 19
        )
        assertFalse(briefing.contains("9876"))
    }

    @Test
    fun `AgentToolRouter stops greedy hijacks and Faithfulness Gate allows general world questions`() = runTest {
        assertEquals(SpecialistRoute.PEOPLE_RECALL, AgentToolRouter.route("What is Rahul's birthday?"))
        assertEquals(SpecialistRoute.GROUNDED_CONVERSATION, AgentToolRouter.route("I read a book yesterday"))
        assertEquals(SpecialistRoute.GROUNDED_CONVERSATION, AgentToolRouter.route("Why did my alarm not ring?"))
        assertEquals(SpecialistRoute.GROUNDED_CONVERSATION, AgentToolRouter.route("What is an NDA?"))
        assertEquals(SpecialistRoute.GROUNDED_CONVERSATION, AgentToolRouter.route("How do I fix wifi?"))
        assertEquals(SpecialistRoute.GROUNDED_CONVERSATION, AgentToolRouter.route("Tell me about quantum physics"))
        assertEquals(SpecialistRoute.FINANCE_LOG, AgentToolRouter.route("Paid 500 for an alarm clock"))
        assertEquals(1, AgentToolRouter.splitCompoundClauses("Remind me to buy milk and call mom").size)

        val coordinator = OrbitChiefOfStaff(ActionOrchestrator())
        val generalReply = coordinator.handleTurn(
            rawUserInput = "What is the capital of France?",
            resolvedInputForAction = "What is the capital of France?",
            slmEngine = MockSLMEngine()
        ) as ChiefOfStaffResult.ConversationReply
        assertFalse(
            "General knowledge questions must NOT be blocked by personal vault Faithfulness Gate",
            generalReply.reply.contains("don't have a saved record", ignoreCase = true)
        )
    }

    @Test
    fun `Finance, Receipt, and SMS parsers fix 10x comma, compactK, coffee-tax, and paid-bill bugs`() {
        val graphDao = FakeGraphDao()
        val agent = FinanceCAAgent(KnowledgeVaultRepository(FakeMemoryDao(), graphDao), graphDao)

        // Compact k precedence: ₹5k -> 500000 minor units (₹5,000.00), not ₹5.00
        assertEquals(500000L, agent.parseAmountMinorUnits("Owe CA ₹5k"))
        // Coffee must be dining, NOT tax ("fee" substring bug)
        assertEquals("dining", agent.inferCategory("Paid 250 for coffee at Blue Tokai"))
        // Date number must not be parsed as ₹5.00
        assertNull(agent.parseAmountMinorUnits("I paid rent on 5 Dec"))

        // Receipt comma & Grand Total parsing (fixes ₹1,250 -> ₹125 10x corruption)
        val receipt = ReceiptAndDocumentParser.parseReceipt(
            "TAX INVOICE\nFreshMart Supermarket\nMilk ₹60\nGrand Total ₹1,250.50\nDate: 12 Oct 2025"
        )
        assertEquals("FreshMart Supermarket", receipt.merchant)
        assertEquals("₹1,250.50", receipt.amountText)
        assertEquals("12 Oct 2025", receipt.dateText)

        // SMS parser ignores refunds/credits and marks paid bills as isPayable=false
        assertNull(SmsExpenseScanner.parseTransactionalSms("HDFCBK", "Rs 1,200 credited to your A/c as refund"))
        val paidBill = SmsExpenseScanner.parseTransactionalSms("BESCOM", "Thank you, your electricity bill of Rs 1,200 has been paid")
        assertNotNull(paidBill)
        assertFalse(paidBill!!.isPayable)
        assertEquals(120000L, paidBill.amountMinorUnits)
    }
}
