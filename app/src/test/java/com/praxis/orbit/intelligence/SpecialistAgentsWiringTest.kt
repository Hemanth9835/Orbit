package com.praxis.orbit.intelligence

import com.praxis.orbit.agents.FinanceCAAgent
import com.praxis.orbit.data.FinanceTransactionEntity
import com.praxis.orbit.data.KnowledgeGraphDao
import com.praxis.orbit.data.LegalObligationEntity
import com.praxis.orbit.data.MemoryDao
import com.praxis.orbit.data.MemoryEntryEntity
import com.praxis.orbit.data.PersonEntity
import com.praxis.orbit.data.PersonInteractionEntity
import com.praxis.orbit.orchestrator.ActionOrchestrator
import com.praxis.orbit.repository.KnowledgeVaultRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpecialistAgentsWiringTest {

    @Test
    fun `finance agent parses currency-free amounts and 5k shorthand`() = runTest {
        val fakeMemory = FakeMemoryDao()
        val fakeGraph = FakeGraphDao()
        val agent = FinanceCAAgent(KnowledgeVaultRepository(fakeMemory, fakeGraph), fakeGraph)

        assertEquals(50000L, agent.parseAmountMinorUnits("Paid 500 for Uber"))
        assertEquals(500000L, agent.parseAmountMinorUnits("I owe CA 5k for GST"))
        assertEquals("transport", agent.inferCategory("Paid 500 for Uber"))
        assertEquals("tax", agent.inferCategory("I owe CA 5k for GST"))

        agent.logFromNaturalText("CA Verma", "I owe CA 5k for GST")
        assertEquals("PAYABLE", fakeGraph.insertedTx.last().direction)
        assertEquals("PENDING", fakeGraph.insertedTx.last().status)
    }

    @Test
    fun `agent tool router dispatches natural finance, people, legal, and study queries`() {
        assertEquals(SpecialistRoute.FINANCE_LOG, AgentToolRouter.route("Paid 500 for Uber"))
        assertEquals(SpecialistRoute.PEOPLE_SAVE_FACT, AgentToolRouter.route("Amit's birthday is Dec 13"))
        assertEquals(SpecialistRoute.PEOPLE_RECALL, AgentToolRouter.route("What do I remember about Amit?"))
        assertEquals(SpecialistRoute.LEGAL_SAVE, AgentToolRouter.route("Save rent lease renewal due Dec 20"))
        assertEquals(SpecialistRoute.STUDY_PLAN, AgentToolRouter.route("Make me a study plan for Operating Systems exam"))
    }

    @Test
    fun `chief of staff wires STUDY_PLAN directly to ActionProposals`() = runTest {
        val cos = OrbitChiefOfStaff(ActionOrchestrator())
        val result = cos.handleTurn(
            rawUserInput = "Make me a study plan for Operating Systems",
            resolvedInputForAction = "Make me a study plan for Operating Systems",
            slmEngine = MockSLMEngine()
        )
        assertTrue(result is ChiefOfStaffResult.ActionProposals)
        val proposals = (result as ChiefOfStaffResult.ActionProposals).proposals
        assertTrue(proposals.isNotEmpty())
        assertTrue(proposals.first().task.title.contains("Operating Systems"))
    }
}

internal class FakeMemoryDao : MemoryDao {
    private val items = MutableStateFlow<List<MemoryEntryEntity>>(emptyList())
    override suspend fun insertMemory(entry: MemoryEntryEntity): Long {
        val withId = entry.copy(id = (items.value.size + 1).toLong())
        items.value = items.value + withId
        return withId.id
    }
    override suspend fun updateMemory(entry: MemoryEntryEntity) {}
    override suspend fun searchFts(ftsQuery: String, limit: Int): List<MemoryEntryEntity> = emptyList()
    override suspend fun getRecentMemories(limit: Int): List<MemoryEntryEntity> = items.value
    override fun observeActiveMemories(): Flow<List<MemoryEntryEntity>> = items
    override fun observeByCategory(category: String): Flow<List<MemoryEntryEntity>> = flowOf(emptyList())
    override suspend fun setDeleted(id: Long, deleted: Boolean) {}
    override suspend fun hardDelete(id: Long) {}
    override suspend fun getAllForBackup(): List<MemoryEntryEntity> = items.value
}

internal class FakeGraphDao : KnowledgeGraphDao {
    val people = mutableListOf<PersonEntity>()
    val interactions = mutableListOf<PersonInteractionEntity>()
    val insertedTx = mutableListOf<FinanceTransactionEntity>()
    val insertedLegal = mutableListOf<LegalObligationEntity>()

    override suspend fun insertPerson(person: PersonEntity): Long {
        val withId = person.copy(id = (people.size + 1).toLong())
        people += withId
        return withId.id
    }
    override suspend fun updatePerson(person: PersonEntity): Int {
        val idx = people.indexOfFirst { it.id == person.id }
        return if (idx >= 0) {
            people[idx] = person
            1
        } else {
            0
        }
    }
    override suspend fun findPersonByNormalizedName(normalizedName: String): PersonEntity? =
        people.firstOrNull { it.normalizedName == normalizedName }
    override fun observeAllPeople(): Flow<List<PersonEntity>> = flowOf(people.toList())
    override suspend fun getAllPeople(): List<PersonEntity> = people.toList()
    override suspend fun getPeopleWithBirthdaysIn(mmDdList: List<String>): List<PersonEntity> =
        people.filter { it.birthdayMmDd in mmDdList }
    override suspend fun getNeglectedContacts(cutoffEpochMs: Long): List<PersonEntity> = emptyList()
    override suspend fun insertInteraction(interaction: PersonInteractionEntity): Long {
        val withId = interaction.copy(id = (interactions.size + 1).toLong())
        interactions += withId
        return withId.id
    }
    override suspend fun getInteractionsForPerson(personId: Long): List<PersonInteractionEntity> =
        interactions.filter { it.personId == personId }
    override suspend fun getRecentInteractions(limit: Int): List<PersonInteractionEntity> = interactions.take(limit)
    override suspend fun insertFinanceTransaction(tx: FinanceTransactionEntity): Long {
        val withId = tx.copy(id = (insertedTx.size + 1).toLong())
        insertedTx += withId
        return withId.id
    }
    override suspend fun updateFinanceTransaction(tx: FinanceTransactionEntity) {}
    override fun observeFinanceTransactions(): Flow<List<FinanceTransactionEntity>> = flowOf(insertedTx.toList())
    override suspend fun getAllFinanceTransactions(): List<FinanceTransactionEntity> = insertedTx.toList()
    override suspend fun getTotalExpensesMinorUnits(): Long = insertedTx.filter { it.direction == "EXPENSE" }.sumOf { it.amountMinorUnits }
    override suspend fun getUnpaidBills(): List<FinanceTransactionEntity> = insertedTx.filter { it.status != "PAID" }
    override suspend fun insertLegalObligation(item: LegalObligationEntity): Long {
        val withId = item.copy(id = (insertedLegal.size + 1).toLong())
        insertedLegal += withId
        return withId.id
    }
    override suspend fun updateLegalObligation(item: LegalObligationEntity) {}
    override fun observeLegalObligations(): Flow<List<LegalObligationEntity>> = flowOf(insertedLegal.toList())
    override suspend fun getActiveLegalObligations(): List<LegalObligationEntity> = insertedLegal.filter { it.status == "ACTIVE" }

    val signals = mutableListOf<com.praxis.orbit.data.RawSignalEventEntity>()
    val traits = mutableListOf<com.praxis.orbit.data.UserPersonaTraitEntity>()
    override suspend fun insertRawSignal(event: com.praxis.orbit.data.RawSignalEventEntity): Long {
        val withId = event.copy(id = (signals.size + 1).toLong())
        signals += withId
        return withId.id
    }
    override suspend fun getUnprocessedSignals(limit: Int): List<com.praxis.orbit.data.RawSignalEventEntity> =
        signals.filter { !it.isProcessed }.take(limit)
    override suspend fun markSignalsProcessed(ids: List<Long>) {
        for (i in signals.indices) {
            if (signals[i].id in ids) signals[i] = signals[i].copy(isProcessed = true)
        }
    }
    override suspend fun pruneSignalsOlderThan(cutoffEpochMs: Long) {
        signals.removeAll { it.occurredAtEpochMs < cutoffEpochMs }
    }
    override suspend fun findPersonaTraitByKey(traitKey: String): com.praxis.orbit.data.UserPersonaTraitEntity? =
        traits.firstOrNull { it.traitKey == traitKey }
    override suspend fun insertPersonaTrait(trait: com.praxis.orbit.data.UserPersonaTraitEntity): Long {
        val id = (traits.size + 1).toLong()
        traits += trait.copy(id = id)
        return id
    }
    override suspend fun updatePersonaTrait(trait: com.praxis.orbit.data.UserPersonaTraitEntity): Int {
        val idx = traits.indexOfFirst { it.id == trait.id || it.traitKey == trait.traitKey }
        return if (idx >= 0) {
            traits[idx] = trait
            1
        } else {
            0
        }
    }
    override suspend fun getAllPersonaTraits(): List<com.praxis.orbit.data.UserPersonaTraitEntity> = traits.toList()
    override fun observePersonaTraits(): Flow<List<com.praxis.orbit.data.UserPersonaTraitEntity>> = flowOf(traits.toList())
}
