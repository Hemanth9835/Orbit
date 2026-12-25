package com.praxis.orbit.data.lifegraph

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface CompanionDao {

    // --- Commitment Postponements ---
    @Query("SELECT * FROM commitment_postponements WHERE normalizedTitle = :normalizedTitle AND isResolved = 0 LIMIT 1")
    suspend fun findActivePostponement(normalizedTitle: String): CommitmentPostponementEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPostponement(item: CommitmentPostponementEntity): Long

    @Update
    suspend fun updatePostponement(item: CommitmentPostponementEntity): Int

    @Transaction
    suspend fun recordPostponement(
        title: String,
        reason: String = "",
        nodeId: String? = null,
        nowEpochMs: Long = System.currentTimeMillis()
    ): Long {
        val norm = title.trim().lowercase()
        val existing = findActivePostponement(norm)
        return if (existing != null) {
            updatePostponement(
                existing.copy(
                    postponeCount = existing.postponeCount + 1,
                    lastReason = reason.ifBlank { existing.lastReason },
                    nodeId = nodeId ?: existing.nodeId,
                    lastDeferredAtEpochMs = nowEpochMs
                )
            )
            existing.id
        } else {
            insertPostponement(
                CommitmentPostponementEntity(
                    nodeId = nodeId,
                    title = title.trim(),
                    normalizedTitle = norm,
                    postponeCount = 1,
                    lastReason = reason.trim(),
                    firstCreatedAtEpochMs = nowEpochMs,
                    lastDeferredAtEpochMs = nowEpochMs,
                    isResolved = false
                )
            )
        }
    }

    @Query("UPDATE commitment_postponements SET isResolved = 1 WHERE id = :id")
    suspend fun resolvePostponement(id: Long)

    @Query("SELECT * FROM commitment_postponements WHERE isResolved = 0 ORDER BY postponeCount DESC, lastDeferredAtEpochMs DESC LIMIT :limit")
    suspend fun getActivePostponements(limit: Int = 10): List<CommitmentPostponementEntity>

    @Query("SELECT * FROM commitment_postponements WHERE isResolved = 0 ORDER BY postponeCount DESC, lastDeferredAtEpochMs DESC")
    fun observeActivePostponements(): Flow<List<CommitmentPostponementEntity>>

    // --- Decision Journal ---
    @Insert
    suspend fun insertDecision(item: DecisionJournalEntity): Long

    @Update
    suspend fun updateDecision(item: DecisionJournalEntity): Int

    @Query("SELECT * FROM decision_journal WHERE status != 'REVIEWED' ORDER BY updatedAtEpochMs DESC LIMIT :limit")
    suspend fun getOpenDecisions(limit: Int = 10): List<DecisionJournalEntity>

    @Query("SELECT * FROM decision_journal WHERE status != 'REVIEWED' AND followUpDateIso IS NOT NULL AND followUpDateIso <= :todayIso ORDER BY followUpDateIso ASC")
    suspend fun getDecisionsDueForFollowUp(todayIso: String): List<DecisionJournalEntity>

    @Query("SELECT * FROM decision_journal ORDER BY createdAtEpochMs DESC")
    fun observeDecisions(): Flow<List<DecisionJournalEntity>>

    // --- Routine Baselines (In-Place Upsert) ---
    @Query("SELECT * FROM routine_baselines WHERE slotKey = :slotKey LIMIT 1")
    suspend fun findRoutineBaseline(slotKey: String): RoutineBaselineEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertRoutineBaseline(item: RoutineBaselineEntity): Long

    @Update
    suspend fun updateRoutineBaseline(item: RoutineBaselineEntity): Int

    @Transaction
    suspend fun upsertRoutineBaseline(
        slotKey: String,
        observedHour: Int,
        nowEpochMs: Long = System.currentTimeMillis()
    ): Long {
        val clampedHour = observedHour.coerceIn(0, 23)
        val existing = findRoutineBaseline(slotKey)
        return if (existing != null) {
            val nextCount = existing.sampleCount + 1
            // Running integer average weighted gently toward recent observations
            val blendedHour = ((existing.hourValue * 3 + clampedHour) / 4).coerceIn(0, 23)
            val nextConfidence = (existing.confidence + 0.08f).coerceAtMost(0.98f)
            updateRoutineBaseline(
                existing.copy(
                    hourValue = blendedHour,
                    confidence = nextConfidence,
                    sampleCount = nextCount,
                    updatedAtEpochMs = nowEpochMs
                )
            )
            existing.id
        } else {
            insertRoutineBaseline(
                RoutineBaselineEntity(
                    slotKey = slotKey,
                    hourValue = clampedHour,
                    confidence = 0.45f,
                    sampleCount = 1,
                    updatedAtEpochMs = nowEpochMs
                )
            )
        }
    }

    @Query("SELECT * FROM routine_baselines ORDER BY confidence DESC")
    suspend fun getAllRoutineBaselines(): List<RoutineBaselineEntity>

    // --- Episodic Summaries ---
    @Insert
    suspend fun insertEpisodicSummary(item: EpisodicSummaryEntity): Long

    @Query("SELECT * FROM episodic_summaries ORDER BY createdAtEpochMs DESC LIMIT :limit")
    suspend fun getLatestEpisodicSummaries(limit: Int = 5): List<EpisodicSummaryEntity>

    @Query("SELECT * FROM episodic_summaries WHERE sourceType = :sourceType ORDER BY createdAtEpochMs DESC LIMIT :limit")
    suspend fun getLatestSummariesBySource(sourceType: String, limit: Int = 3): List<EpisodicSummaryEntity>

    @Query("SELECT * FROM episodic_summaries ORDER BY createdAtEpochMs DESC LIMIT 20")
    fun observeRecentEpisodicSummaries(): Flow<List<EpisodicSummaryEntity>>
}
