package com.praxis.orbit.agents

import com.praxis.orbit.data.FinanceTransactionEntity
import com.praxis.orbit.data.KnowledgeGraphDao
import com.praxis.orbit.data.LegalObligationEntity
import com.praxis.orbit.data.MemoryDao
import com.praxis.orbit.data.MemoryEntryEntity
import com.praxis.orbit.data.PersonEntity
import com.praxis.orbit.data.PersonInteractionEntity
import com.praxis.orbit.repository.KnowledgeVaultRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Test

class PhaseCSpecialistAgentsTest {

    private class FakeGraphDao : KnowledgeGraphDao {
        val people = mutableListOf<PersonEntity>()
        val interactions = mutableListOf<PersonInteractionEntity>()
        val txs = mutableListOf<FinanceTransactionEntity>()
        val legal = mutableListOf<LegalObligationEntity>()
        private var idGen = 1L

        override suspend fun insertPerson(person: PersonEntity): Long {
            val id = idGen++
            people += person.copy(id = id)
            return id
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
        override suspend fun findPersonByNormalizedName(normalizedName: String) =
            people.firstOrNull { it.normalizedName == normalizedName }
        override fun observeAllPeople(): Flow<List<PersonEntity>> = flowOf(people)
        override suspend fun getAllPeople() = people
        override suspend fun getPeopleWithBirthdaysIn(mmDdList: List<String>) =
            people.filter { it.birthdayMmDd in mmDdList }
        override suspend fun getNeglectedContacts(cutoffEpochMs: Long) =
            people.filter { (it.lastContactedEpochMs ?: Long.MAX_VALUE) < cutoffEpochMs }
        override suspend fun insertInteraction(interaction: PersonInteractionEntity): Long {
            val id = idGen++
            interactions += interaction.copy(id = id)
            return id
        }
        override suspend fun getInteractionsForPerson(personId: Long) =
            interactions.filter { it.personId == personId }
        override suspend fun getRecentInteractions(limit: Int) = interactions.take(limit)
        override suspend fun insertFinanceTransaction(tx: FinanceTransactionEntity): Long {
            val id = idGen++
            txs += tx.copy(id = id)
            return id
        }
        override suspend fun updateFinanceTransaction(tx: FinanceTransactionEntity) {}
        override fun observeFinanceTransactions(): Flow<List<FinanceTransactionEntity>> = flowOf(txs)
        override suspend fun getAllFinanceTransactions() = txs
        override suspend fun getTotalExpensesMinorUnits() = txs.sumOf { it.amountMinorUnits }
        override suspend fun getUnpaidBills() = txs.filter { it.status != "PAID" }
        override suspend fun insertLegalObligation(item: LegalObligationEntity): Long {
            val id = idGen++
            legal += item.copy(id = id)
            return id
        }
        override suspend fun updateLegalObligation(item: LegalObligationEntity) {}
        override fun observeLegalObligations(): Flow<List<LegalObligationEntity>> = flowOf(legal)
        override suspend fun getActiveLegalObligations() = legal.filter { it.status == "ACTIVE" }
        override suspend fun insertRawSignal(event: com.praxis.orbit.data.RawSignalEventEntity) = 1L
        override suspend fun getUnprocessedSignals(limit: Int) = emptyList<com.praxis.orbit.data.RawSignalEventEntity>()
        override suspend fun markSignalsProcessed(ids: List<Long>) {}
        override suspend fun pruneSignalsOlderThan(cutoffEpochMs: Long) {}
        override suspend fun findPersonaTraitByKey(traitKey: String): com.praxis.orbit.data.UserPersonaTraitEntity? = null
        override suspend fun insertPersonaTrait(trait: com.praxis.orbit.data.UserPersonaTraitEntity) = 1L
        override suspend fun updatePersonaTrait(trait: com.praxis.orbit.data.UserPersonaTraitEntity) = 1
        override suspend fun getAllPersonaTraits() = emptyList<com.praxis.orbit.data.UserPersonaTraitEntity>()
        override fun observePersonaTraits(): Flow<List<com.praxis.orbit.data.UserPersonaTraitEntity>> = flowOf(emptyList())
    }

    private class FakeMemoryDao : MemoryDao {
        override suspend fun insertMemory(entry: MemoryEntryEntity) = 1L
        override suspend fun updateMemory(entry: MemoryEntryEntity) {}
        override suspend fun searchFts(ftsQuery: String, limit: Int) = emptyList<MemoryEntryEntity>()
        override suspend fun getRecentMemories(limit: Int) = emptyList<MemoryEntryEntity>()
        override fun observeActiveMemories() = flowOf(emptyList<MemoryEntryEntity>())
        override fun observeByCategory(category: String) = flowOf(emptyList<MemoryEntryEntity>())
        override suspend fun setDeleted(id: Long, deleted: Boolean) {}
        override suspend fun hardDelete(id: Long) {}
        override suspend fun getAllForBackup() = emptyList<MemoryEntryEntity>()
    }

    @Test
    fun `finance CA agent parses minor units without float drift`() {
        val graphDao = FakeGraphDao()
        val agent = FinanceCAAgent(KnowledgeVaultRepository(FakeMemoryDao(), graphDao), graphDao)
        assertEquals(240050L, agent.parseAmountMinorUnits("Paid ₹2,400.50 at FreshMart"))
        assertEquals(50000L, agent.parseAmountMinorUnits("CA fee Rs. 500"))
    }
}
