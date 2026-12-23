package com.praxis.orbit.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface KnowledgeGraphDao {

    // --- People & Relationships ---
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPerson(person: PersonEntity): Long

    @Update
    suspend fun updatePerson(person: PersonEntity): Int

    /**
     * Cascade-safe upsert: updates existing person row in-place instead of
     * ON CONFLICT REPLACE (which deletes the parent row and wipes person_interactions via CASCADE).
     */
    @Transaction
    suspend fun upsertPerson(person: PersonEntity): Long {
        if (person.id != 0L) {
            val updated = updatePerson(person)
            if (updated > 0) return person.id
        }
        val existing = findPersonByNormalizedName(person.normalizedName)
        return if (existing != null) {
            updatePerson(person.copy(id = existing.id))
            existing.id
        } else {
            insertPerson(person.copy(id = 0L))
        }
    }

    @Query("SELECT * FROM people WHERE normalizedName = :normalizedName LIMIT 1")
    suspend fun findPersonByNormalizedName(normalizedName: String): PersonEntity?

    @Query("SELECT * FROM people ORDER BY updatedAtEpochMs DESC")
    fun observeAllPeople(): Flow<List<PersonEntity>>

    @Query("SELECT * FROM people ORDER BY updatedAtEpochMs DESC")
    suspend fun getAllPeople(): List<PersonEntity>

    @Query("SELECT * FROM people WHERE birthdayMmDd IN (:mmDdList)")
    suspend fun getPeopleWithBirthdaysIn(mmDdList: List<String>): List<PersonEntity>

    @Query("SELECT * FROM people WHERE lastContactedEpochMs IS NOT NULL AND lastContactedEpochMs < :cutoffEpochMs")
    suspend fun getNeglectedContacts(cutoffEpochMs: Long): List<PersonEntity>

    // --- Interactions & Gifts ---
    @Insert
    suspend fun insertInteraction(interaction: PersonInteractionEntity): Long

    @Query("SELECT * FROM person_interactions WHERE personId = :personId ORDER BY occurredAtEpochMs DESC")
    suspend fun getInteractionsForPerson(personId: Long): List<PersonInteractionEntity>

    @Query("SELECT * FROM person_interactions ORDER BY occurredAtEpochMs DESC LIMIT :limit")
    suspend fun getRecentInteractions(limit: Int = 25): List<PersonInteractionEntity>

    // --- Finance & CA Ledger ---
    @Insert
    suspend fun insertFinanceTransaction(tx: FinanceTransactionEntity): Long

    @Update
    suspend fun updateFinanceTransaction(tx: FinanceTransactionEntity)

    @Query("SELECT * FROM finance_transactions ORDER BY occurredAtEpochMs DESC")
    fun observeFinanceTransactions(): Flow<List<FinanceTransactionEntity>>

    @Query("SELECT * FROM finance_transactions ORDER BY occurredAtEpochMs DESC")
    suspend fun getAllFinanceTransactions(): List<FinanceTransactionEntity>

    @Query(
        "SELECT COALESCE(SUM(amountMinorUnits), 0) FROM finance_transactions " +
            "WHERE direction = 'EXPENSE' OR (direction = 'PAYABLE' AND status = 'PAID')"
    )
    suspend fun getTotalExpensesMinorUnits(): Long

    @Query("SELECT * FROM finance_transactions WHERE status != 'PAID' ORDER BY dueDateIso ASC")
    suspend fun getUnpaidBills(): List<FinanceTransactionEntity>

    // --- Legal & Compliance Vault ---
    @Insert
    suspend fun insertLegalObligation(item: LegalObligationEntity): Long

    @Update
    suspend fun updateLegalObligation(item: LegalObligationEntity)

    @Query("SELECT * FROM legal_obligations ORDER BY updatedAtEpochMs DESC")
    fun observeLegalObligations(): Flow<List<LegalObligationEntity>>

    @Query("SELECT * FROM legal_obligations WHERE status = 'ACTIVE' ORDER BY expiryOrDueDateIso ASC")
    suspend fun getActiveLegalObligations(): List<LegalObligationEntity>

    // --- 24x7 Passive Signals & Persona Traits (DB v5) ---
    @Insert
    suspend fun insertRawSignal(event: RawSignalEventEntity): Long

    @Query("SELECT * FROM raw_signal_events WHERE isProcessed = 0 ORDER BY occurredAtEpochMs ASC LIMIT :limit")
    suspend fun getUnprocessedSignals(limit: Int = 200): List<RawSignalEventEntity>

    @Query("UPDATE raw_signal_events SET isProcessed = 1 WHERE id IN (:ids)")
    suspend fun markSignalsProcessed(ids: List<Long>)

    @Query("DELETE FROM raw_signal_events WHERE occurredAtEpochMs < :cutoffEpochMs")
    suspend fun pruneSignalsOlderThan(cutoffEpochMs: Long)

    @Query("SELECT * FROM user_persona_traits WHERE traitKey = :traitKey LIMIT 1")
    suspend fun findPersonaTraitByKey(traitKey: String): UserPersonaTraitEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPersonaTrait(trait: UserPersonaTraitEntity): Long

    @Update
    suspend fun updatePersonaTrait(trait: UserPersonaTraitEntity): Int

    /**
     * In-place upsert preserving primary key and accumulating evidenceCount instead of churn via REPLACE.
     */
    @Transaction
    suspend fun upsertPersonaTrait(trait: UserPersonaTraitEntity): Long {
        val existing = findPersonaTraitByKey(trait.traitKey)
        return if (existing != null) {
            updatePersonaTrait(
                trait.copy(
                    id = existing.id,
                    evidenceCount = maxOf(existing.evidenceCount + 1, trait.evidenceCount)
                )
            )
            existing.id
        } else {
            insertPersonaTrait(trait.copy(id = 0L))
        }
    }

    @Query("SELECT * FROM user_persona_traits ORDER BY confidence DESC, updatedAtEpochMs DESC")
    suspend fun getAllPersonaTraits(): List<UserPersonaTraitEntity>

    @Query("SELECT * FROM user_persona_traits ORDER BY confidence DESC, updatedAtEpochMs DESC")
    fun observePersonaTraits(): Flow<List<UserPersonaTraitEntity>>
}
