package com.praxis.orbit.data.brain

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow
import java.util.UUID

/**
 * Single unified DAO for ORBIT Brain v9 (all 9 connected tables).
 * Every upsert is cascade-safe (in-place UPDATE instead of ON CONFLICT REPLACE) so
 * linked embeddings, graph edges, and session turns are NEVER silently wiped.
 */
@Dao
interface BrainDao {

    // ========================================================================
    // 1. BRAIN ENTITIES (Nodes + FTS4 + Emotional Valence)
    // ========================================================================
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertEntity(entity: BrainEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertEntitiesIgnore(entities: List<BrainEntity>)

    @Update
    suspend fun updateEntity(entity: BrainEntity): Int

    @Query("SELECT * FROM brain_entities WHERE id = :id LIMIT 1")
    suspend fun getEntityById(id: String): BrainEntity?

    @Query(
        "SELECT * FROM brain_entities WHERE normalizedTitle = :normalizedTitle AND type = :type " +
            "AND deletedAt IS NULL LIMIT 1"
    )
    suspend fun findActiveEntity(normalizedTitle: String, type: String): BrainEntity?

    @Query(
        "SELECT * FROM brain_entities WHERE normalizedTitle = :normalizedTitle " +
            "AND deletedAt IS NULL ORDER BY importance DESC LIMIT 1"
    )
    suspend fun findActiveEntityByTitle(normalizedTitle: String): BrainEntity?

    @Transaction
    suspend fun upsertEntityCascadeSafe(entity: BrainEntity): String {
        val byId = getEntityById(entity.id)
        if (byId != null) {
            updateEntity(
                entity.copy(
                    createdAt = byId.createdAt,
                    emotionalValence = blendValence(byId.emotionalValence, entity.emotionalValence)
                )
            )
            return byId.id
        }
        val byTitle = findActiveEntity(entity.normalizedTitle, entity.type)
        return if (byTitle != null) {
            updateEntity(
                entity.copy(
                    id = byTitle.id,
                    createdAt = byTitle.createdAt,
                    emotionalValence = blendValence(byTitle.emotionalValence, entity.emotionalValence),
                    importance = maxOf(byTitle.importance, entity.importance)
                )
            )
            byTitle.id
        } else {
            insertEntity(entity)
            entity.id
        }
    }

    @Query("UPDATE brain_entities SET deletedAt = :deletedAt, updatedAt = :deletedAt WHERE id = :id")
    suspend fun softDeleteEntity(id: String, deletedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM brain_entities WHERE type = 'DOCUMENT' AND deletedAt IS NOT NULL AND deletedAt < :cutoffMs")
    suspend fun pruneSoftDeletedDocumentsOlderThan(cutoffMs: Long): Int

    @Query("UPDATE brain_entities SET deletedAt = NULL, updatedAt = :now WHERE id = :id")
    suspend fun restoreEntity(id: String, now: Long = System.currentTimeMillis())

    @Query("UPDATE brain_entities SET emotionalValence = :valence, lastAccessedAt = :now, updatedAt = :now WHERE id = :id")
    suspend fun updateEntityValence(id: String, valence: Float, now: Long = System.currentTimeMillis())

    @Query("SELECT * FROM brain_entities WHERE deletedAt IS NULL ORDER BY updatedAt DESC")
    fun observeActiveEntities(): Flow<List<BrainEntity>>

    @Query("SELECT * FROM brain_entities WHERE type = :type AND deletedAt IS NULL ORDER BY importance DESC, updatedAt DESC")
    fun observeEntitiesByType(type: String): Flow<List<BrainEntity>>

    @Query("SELECT * FROM brain_entities WHERE type = :type AND deletedAt IS NULL ORDER BY importance DESC, updatedAt DESC")
    suspend fun getEntitiesByType(type: String): List<BrainEntity>

    @Query(
        "SELECT * FROM brain_entities WHERE deletedAt IS NULL AND sensitivity != 'SECRET' " +
            "ORDER BY importance DESC, updatedAt DESC LIMIT :limit"
    )
    suspend fun getRecentNonSecretEntities(limit: Int = 200): List<BrainEntity>

    @Query(
        """
        SELECT brain_entities.* FROM brain_entities
        JOIN brain_entities_fts ON brain_entities.rowid = brain_entities_fts.docid
        WHERE brain_entities_fts MATCH :ftsQuery
          AND brain_entities.deletedAt IS NULL
          AND brain_entities.sensitivity != 'SECRET'
        ORDER BY brain_entities.importance DESC, brain_entities.updatedAt DESC
        LIMIT :limit
        """
    )
    suspend fun searchNonSecretEntitiesFts(ftsQuery: String, limit: Int = 12): List<BrainEntity>

    @Query(
        """
        SELECT brain_entities.* FROM brain_entities
        JOIN brain_entities_fts ON brain_entities.rowid = brain_entities_fts.docid
        WHERE brain_entities_fts MATCH :ftsQuery
          AND brain_entities.deletedAt IS NULL
          AND brain_entities.sensitivity = 'SECRET'
        ORDER BY brain_entities.updatedAt DESC
        LIMIT :limit
        """
    )
    suspend fun searchSecretEntitiesFts(ftsQuery: String, limit: Int = 5): List<BrainEntity>

    @Query("SELECT * FROM brain_entities ORDER BY createdAt ASC")
    suspend fun getAllEntitiesForBackup(): List<BrainEntity>

    // ========================================================================
    // 2. BRAIN EMBEDDINGS (384-Dim Quantized INT8 Vectors)
    // ========================================================================
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEmbedding(embedding: BrainEmbedding)

    @Query(
        """
        SELECT e.* FROM brain_embeddings e
        INNER JOIN brain_entities n ON n.id = e.entityId
        WHERE n.deletedAt IS NULL AND n.sensitivity != 'SECRET'
        """
    )
    suspend fun getActiveNonSecretEmbeddings(): List<BrainEmbedding>

    // ========================================================================
    // 3. BRAIN EDGES (Weighted, Emotionally-Valenced Relationships)
    // ========================================================================
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertEdgeIgnore(edge: BrainEdge): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertEdgesIgnore(edges: List<BrainEdge>)

    @Update
    suspend fun updateEdge(edge: BrainEdge): Int

    @Query(
        "SELECT * FROM brain_edges WHERE sourceId = :sourceId AND targetId = :targetId " +
            "AND relation = :relation LIMIT 1"
    )
    suspend fun findEdge(sourceId: String, targetId: String, relation: String): BrainEdge?

    /**
     * Cascade-safe reinforcement: if the relationship already exists, increases its weight,
     * increments evidenceCount, and smoothly blends emotional valence.
     */
    @Transaction
    suspend fun reinforceEdge(
        sourceId: String,
        targetId: String,
        relation: String,
        emotionalValence: Float = 0.0f,
        weightStep: Float = 0.15f,
        now: Long = System.currentTimeMillis()
    ): String {
        val existing = findEdge(sourceId, targetId, relation)
        return if (existing != null) {
            val nextWeight = (existing.weight + weightStep).coerceIn(0.1f, 1.0f)
            val nextValence = blendValence(existing.emotionalValence, emotionalValence)
            updateEdge(
                existing.copy(
                    weight = nextWeight,
                    emotionalValence = nextValence,
                    evidenceCount = existing.evidenceCount + 1,
                    lastReinforcedAt = now
                )
            )
            existing.id
        } else {
            val id = UUID.randomUUID().toString()
            insertEdgeIgnore(
                BrainEdge(
                    id = id,
                    sourceId = sourceId,
                    targetId = targetId,
                    relation = relation,
                    weight = (0.35f + weightStep).coerceIn(0.1f, 1.0f),
                    emotionalValence = emotionalValence.coerceIn(-1f, 1f),
                    evidenceCount = 1,
                    lastReinforcedAt = now,
                    createdAt = now
                )
            )
            id
        }
    }

    @Query(
        """
        SELECT DISTINCT n.* FROM brain_entities n
        WHERE n.deletedAt IS NULL
          AND n.sensitivity != 'SECRET'
          AND n.id IN (
              SELECT targetId FROM brain_edges WHERE sourceId IN (:seedIds)
              UNION
              SELECT sourceId FROM brain_edges WHERE targetId IN (:seedIds)
          )
        ORDER BY n.importance DESC, n.updatedAt DESC
        LIMIT :limit
        """
    )
    suspend fun getOneHopNeighborsNonSecret(seedIds: List<String>, limit: Int = 12): List<BrainEntity>

    @Query("SELECT * FROM brain_edges WHERE sourceId IN (:seedIds) OR targetId IN (:seedIds) ORDER BY weight DESC, lastReinforcedAt DESC LIMIT :limit")
    suspend fun getEdgesForEntities(seedIds: List<String>, limit: Int = 20): List<BrainEdge>

    @Query("SELECT * FROM brain_edges ORDER BY weight DESC, lastReinforcedAt DESC")
    fun observeAllEdges(): Flow<List<BrainEdge>>

    @Query("SELECT * FROM brain_edges ORDER BY createdAt ASC")
    suspend fun getAllEdgesForBackup(): List<BrainEdge>

    // ========================================================================
    // 4. SESSIONS & SESSION TURNS (Unified Call + Chat + Night Replay)
    // ========================================================================
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSession(session: BrainSession)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSessionsIgnore(sessions: List<BrainSession>)

    @Update
    suspend fun updateSession(session: BrainSession): Int

    @Query("SELECT * FROM sessions WHERE id = :id LIMIT 1")
    suspend fun getSession(id: String): BrainSession?

    @Transaction
    suspend fun upsertSessionCascadeSafe(session: BrainSession) {
        val existing = getSession(session.id)
        if (existing == null) {
            insertSession(session)
        } else {
            updateSession(
                session.copy(
                    startedAt = existing.startedAt,
                    startMood = if (existing.startMood != "NEUTRAL") existing.startMood else session.startMood
                )
            )
        }
    }

    @Query("SELECT * FROM sessions WHERE summaryText != '' ORDER BY endedAt DESC LIMIT :limit")
    suspend fun getRecentSummarizedSessions(limit: Int = 5): List<BrainSession>

    @Query("SELECT * FROM sessions ORDER BY endedAt DESC LIMIT 30")
    fun observeRecentSessions(): Flow<List<BrainSession>>

    @Query("SELECT * FROM sessions ORDER BY startedAt ASC")
    suspend fun getAllSessionsForBackup(): List<BrainSession>

    @Insert
    suspend fun insertTurn(turn: BrainSessionTurn): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTurnsIgnore(turns: List<BrainSessionTurn>)

    @Query("SELECT * FROM session_turns WHERE sessionId = :sessionId ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getRecentTurnsDesc(sessionId: String, limit: Int = 8): List<BrainSessionTurn>

    @Query("SELECT * FROM session_turns WHERE sessionId = :sessionId ORDER BY timestamp ASC")
    fun observeTurnsForSession(sessionId: String): Flow<List<BrainSessionTurn>>

    @Query(
        "DELETE FROM session_turns WHERE id NOT IN " +
            "(SELECT id FROM session_turns ORDER BY timestamp DESC LIMIT :keepLatest)"
    )
    suspend fun pruneOldTurns(keepLatest: Int = 300)

    @Query("SELECT * FROM session_turns ORDER BY timestamp ASC")
    suspend fun getAllTurnsForBackup(): List<BrainSessionTurn>

    // ========================================================================
    // 5. COMMITMENTS (Unified Tasks, Alarms, Reminders, Deadlines & Postponements)
    // ========================================================================
    @Insert
    suspend fun insertCommitment(commitment: BrainCommitment): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCommitmentsIgnore(commitments: List<BrainCommitment>)

    @Update
    suspend fun updateCommitment(commitment: BrainCommitment): Int

    @Query("SELECT * FROM commitments WHERE id = :id LIMIT 1")
    suspend fun getCommitmentById(id: Long): BrainCommitment?

    @Query(
        "SELECT * FROM commitments WHERE normalizedTitle = :normalizedTitle " +
            "AND status NOT IN ('COMPLETED', 'DROPPED') LIMIT 1"
    )
    suspend fun findActiveCommitmentByTitle(normalizedTitle: String): BrainCommitment?

    @Transaction
    suspend fun recordPostponement(
        title: String,
        reason: String = "",
        entityId: String? = null,
        sessionId: String? = null,
        now: Long = System.currentTimeMillis()
    ): Long {
        val norm = title.trim().lowercase()
        val existing = findActiveCommitmentByTitle(norm)
        return if (existing != null) {
            updateCommitment(
                existing.copy(
                    entityId = entityId ?: existing.entityId,
                    sourceSessionId = sessionId ?: existing.sourceSessionId,
                    status = "POSTPONED",
                    postponeCount = existing.postponeCount + 1,
                    lastPostponeReason = reason.ifBlank { existing.lastPostponeReason },
                    updatedAt = now
                )
            )
            existing.id
        } else {
            insertCommitment(
                BrainCommitment(
                    entityId = entityId,
                    sourceSessionId = sessionId,
                    title = title.trim(),
                    normalizedTitle = norm,
                    kind = BrainCommitmentKind.PROMISE,
                    status = "POSTPONED",
                    postponeCount = 1,
                    lastPostponeReason = reason.trim(),
                    createdAt = now,
                    updatedAt = now
                )
            )
        }
    }

    @Query("UPDATE commitments SET status = :status, updatedAt = :now WHERE id = :id")
    suspend fun updateCommitmentStatus(id: Long, status: String, now: Long = System.currentTimeMillis())

    @Query("SELECT * FROM commitments ORDER BY createdAt DESC")
    suspend fun getAllCommitments(): List<BrainCommitment>

    @Query("SELECT * FROM commitments ORDER BY createdAt DESC")
    fun observeAllCommitments(): Flow<List<BrainCommitment>>

    @Query(
        "SELECT * FROM commitments WHERE dueDateIso = :dateIso " +
            "AND status NOT IN ('DROPPED', 'REJECTED', 'COMPLETED') ORDER BY startTime ASC"
    )
    suspend fun getCommitmentsForDate(dateIso: String): List<BrainCommitment>

    @Query(
        "SELECT * FROM commitments WHERE postponeCount >= 1 " +
            "AND status NOT IN ('COMPLETED', 'DROPPED') " +
            "ORDER BY postponeCount DESC, updatedAt DESC LIMIT :limit"
    )
    suspend fun getActivePostponements(limit: Int = 10): List<BrainCommitment>

    @Query(
        "SELECT * FROM commitments WHERE status NOT IN ('COMPLETED', 'DROPPED') " +
            "AND postponeCount >= 1 ORDER BY postponeCount DESC, updatedAt DESC"
    )
    fun observeActivePostponements(): Flow<List<BrainCommitment>>

    @Query("DELETE FROM commitments")
    suspend fun deleteAllCommitments()

    @Query("DELETE FROM commitments WHERE id = :id")
    suspend fun deleteCommitmentById(id: Long)

    @Query(
        "UPDATE commitments SET title = :title, normalizedTitle = :normTitle, " +
            "dueDateIso = :dateIso, startTime = :startTime, updatedAt = :now WHERE id = :id"
    )
    suspend fun updateCommitmentDetails(
        id: Long,
        title: String,
        normTitle: String,
        dateIso: String?,
        startTime: String?,
        now: Long = System.currentTimeMillis()
    )

    // ========================================================================
    // 6. DECISIONS (Consequential Trade-Offs & 7-Day Follow-Ups)
    // ========================================================================
    @Insert
    suspend fun insertDecision(decision: BrainDecision): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertDecisionsIgnore(decisions: List<BrainDecision>)

    @Update
    suspend fun updateDecision(decision: BrainDecision): Int

    @Query("SELECT * FROM decisions WHERE status != 'REVIEWED' ORDER BY updatedAt DESC LIMIT :limit")
    suspend fun getOpenDecisions(limit: Int = 10): List<BrainDecision>

    @Query(
        "SELECT * FROM decisions WHERE status != 'REVIEWED' " +
            "AND followUpDateIso IS NOT NULL AND followUpDateIso <= :todayIso " +
            "ORDER BY followUpDateIso ASC"
    )
    suspend fun getDecisionsDueForFollowUp(todayIso: String): List<BrainDecision>

    @Query("SELECT * FROM decisions ORDER BY createdAt DESC")
    fun observeDecisions(): Flow<List<BrainDecision>>

    @Query("SELECT * FROM decisions ORDER BY createdAt ASC")
    suspend fun getAllDecisionsForBackup(): List<BrainDecision>

    // ========================================================================
    // 7. USER RHYTHMS (Unified Behavioral & Emotional Fingerprint)
    // ========================================================================
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertRhythm(rhythm: BrainRhythm)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRhythmsIgnore(rhythms: List<BrainRhythm>)

    @Update
    suspend fun updateRhythm(rhythm: BrainRhythm): Int

    @Query("SELECT * FROM user_rhythms WHERE `key` = :key LIMIT 1")
    suspend fun getRhythm(key: String): BrainRhythm?

    @Transaction
    suspend fun upsertRhythm(
        key: String,
        category: String,
        valueText: String,
        numericHour: Int = -1,
        now: Long = System.currentTimeMillis()
    ) {
        val existing = getRhythm(key)
        if (existing != null) {
            val blendedHour = if (numericHour in 0..23 && existing.numericHour in 0..23) {
                ((existing.numericHour * 3 + numericHour) / 4).coerceIn(0, 23)
            } else if (numericHour in 0..23) {
                numericHour
            } else {
                existing.numericHour
            }
            updateRhythm(
                existing.copy(
                    category = category,
                    valueText = valueText.ifBlank { existing.valueText },
                    numericHour = blendedHour,
                    confidence = (existing.confidence + 0.08f).coerceAtMost(0.98f),
                    sampleCount = existing.sampleCount + 1,
                    updatedAt = now
                )
            )
        } else {
            insertRhythm(
                BrainRhythm(
                    key = key,
                    category = category,
                    valueText = valueText,
                    numericHour = numericHour,
                    confidence = 0.45f,
                    sampleCount = 1,
                    updatedAt = now
                )
            )
        }
    }

    @Query("SELECT * FROM user_rhythms ORDER BY confidence DESC, updatedAt DESC")
    suspend fun getAllRhythms(): List<BrainRhythm>

    @Query("SELECT * FROM user_rhythms ORDER BY confidence DESC, updatedAt DESC")
    fun observeAllRhythms(): Flow<List<BrainRhythm>>

    companion object {
        fun blendValence(current: Float, observed: Float): Float {
            if (observed == 0.0f) return current.coerceIn(-1f, 1f)
            if (current == 0.0f) return observed.coerceIn(-1f, 1f)
            return (current * 0.7f + observed * 0.3f).coerceIn(-1f, 1f)
        }
    }
}
