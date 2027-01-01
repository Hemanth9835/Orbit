package com.praxis.orbit

import com.praxis.orbit.data.brain.BrainCommitment
import com.praxis.orbit.data.brain.BrainDao
import com.praxis.orbit.data.brain.BrainDecision
import com.praxis.orbit.data.brain.BrainEdge
import com.praxis.orbit.data.brain.BrainEmbedding
import com.praxis.orbit.data.brain.BrainEntity
import com.praxis.orbit.data.brain.BrainRhythm
import com.praxis.orbit.data.brain.BrainSensitivity
import com.praxis.orbit.data.brain.BrainSession
import com.praxis.orbit.data.brain.BrainSessionTurn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import java.util.Locale

/**
 * Shared in-memory Brain v9 DAO fake for fast, deterministic JVM unit tests across all 9 tables.
 */
class FakeBrainDao : BrainDao {
    val entities = mutableListOf<BrainEntity>()
    val embeddings = mutableListOf<BrainEmbedding>()
    val edges = mutableListOf<BrainEdge>()
    val sessions = mutableListOf<BrainSession>()
    val turns = mutableListOf<BrainSessionTurn>()
    val commitments = mutableListOf<BrainCommitment>()
    val decisions = mutableListOf<BrainDecision>()
    val rhythms = mutableListOf<BrainRhythm>()
    private var nextLongId = 1L

    override suspend fun insertEntity(entity: BrainEntity) {
        entities.removeAll { it.id == entity.id }
        entities += entity
    }

    override suspend fun insertEntitiesIgnore(entities: List<BrainEntity>) {
        entities.forEach { e -> if (this.entities.none { it.id == e.id }) this.entities += e }
    }

    override suspend fun updateEntity(entity: BrainEntity): Int {
        val idx = entities.indexOfFirst { it.id == entity.id }
        if (idx >= 0) entities[idx] = entity
        return if (idx >= 0) 1 else 0
    }

    override suspend fun getEntityById(id: String): BrainEntity? = entities.firstOrNull { it.id == id }

    override suspend fun findActiveEntity(normalizedTitle: String, type: String): BrainEntity? =
        entities.firstOrNull { it.normalizedTitle == normalizedTitle && it.type == type && it.deletedAt == null }

    override suspend fun findActiveEntityByTitle(normalizedTitle: String): BrainEntity? =
        entities.firstOrNull { it.normalizedTitle == normalizedTitle && it.deletedAt == null }

    override suspend fun softDeleteEntity(id: String, deletedAt: Long) {
        val idx = entities.indexOfFirst { it.id == id }
        if (idx >= 0) entities[idx] = entities[idx].copy(deletedAt = deletedAt, updatedAt = deletedAt)
    }

    override suspend fun pruneSoftDeletedDocumentsOlderThan(cutoffMs: Long): Int {
        val before = entities.size
        entities.removeAll { it.type == "DOCUMENT" && it.deletedAt != null && it.deletedAt!! < cutoffMs }
        return before - entities.size
    }

    override suspend fun restoreEntity(id: String, now: Long) {
        val idx = entities.indexOfFirst { it.id == id }
        if (idx >= 0) entities[idx] = entities[idx].copy(deletedAt = null, updatedAt = now)
    }

    override suspend fun updateEntityValence(id: String, valence: Float, now: Long) {
        val idx = entities.indexOfFirst { it.id == id }
        if (idx >= 0) entities[idx] = entities[idx].copy(emotionalValence = valence, lastAccessedAt = now, updatedAt = now)
    }

    override fun observeActiveEntities(): Flow<List<BrainEntity>> =
        flowOf(entities.filter { it.deletedAt == null })

    override fun observeEntitiesByType(type: String): Flow<List<BrainEntity>> =
        flowOf(entities.filter { it.type == type && it.deletedAt == null })

    override suspend fun getEntitiesByType(type: String): List<BrainEntity> =
        entities.filter { it.type == type && it.deletedAt == null }

    override suspend fun getRecentNonSecretEntities(limit: Int): List<BrainEntity> =
        entities.filter { it.deletedAt == null && it.sensitivity != BrainSensitivity.SECRET }
            .sortedByDescending { it.updatedAt }
            .take(limit)

    override suspend fun searchNonSecretEntitiesFts(ftsQuery: String, limit: Int): List<BrainEntity> {
        val terms = ftsQuery.lowercase(Locale.ROOT).replace("*", "").split(" or ").map { it.trim() }.filter { it.isNotBlank() }
        return entities.filter { e ->
            e.deletedAt == null && e.sensitivity != BrainSensitivity.SECRET &&
                (terms.isEmpty() || terms.any { t -> e.title.lowercase().contains(t) || e.summary.lowercase().contains(t) })
        }.take(limit)
    }

    override suspend fun searchSecretEntitiesFts(ftsQuery: String, limit: Int): List<BrainEntity> {
        val terms = ftsQuery.lowercase(Locale.ROOT).replace("*", "").split(" or ").map { it.trim() }.filter { it.isNotBlank() }
        return entities.filter { e ->
            e.deletedAt == null && e.sensitivity == BrainSensitivity.SECRET &&
                (terms.isEmpty() || terms.any { t -> e.title.lowercase().contains(t) || e.summary.lowercase().contains(t) })
        }.take(limit)
    }

    override suspend fun getAllEntitiesForBackup(): List<BrainEntity> = entities.toList()

    override suspend fun upsertEmbedding(embedding: BrainEmbedding) {
        embeddings.removeAll { it.entityId == embedding.entityId }
        embeddings += embedding
    }

    override suspend fun getActiveNonSecretEmbeddings(): List<BrainEmbedding> {
        val validIds = entities.filter { it.deletedAt == null && it.sensitivity != BrainSensitivity.SECRET }.map { it.id }.toSet()
        return embeddings.filter { it.entityId in validIds }
    }

    override suspend fun insertEdgeIgnore(edge: BrainEdge): Long {
        if (edges.none { it.sourceId == edge.sourceId && it.targetId == edge.targetId && it.relation == edge.relation }) {
            edges += edge
        }
        return edges.size.toLong()
    }

    override suspend fun insertEdgesIgnore(edges: List<BrainEdge>) {
        edges.forEach { insertEdgeIgnore(it) }
    }

    override suspend fun updateEdge(edge: BrainEdge): Int {
        val idx = edges.indexOfFirst { it.id == edge.id }
        if (idx >= 0) edges[idx] = edge
        return if (idx >= 0) 1 else 0
    }

    override suspend fun findEdge(sourceId: String, targetId: String, relation: String): BrainEdge? =
        edges.firstOrNull { it.sourceId == sourceId && it.targetId == targetId && it.relation == relation }

    override suspend fun getOneHopNeighborsNonSecret(seedIds: List<String>, limit: Int): List<BrainEntity> {
        val seeds = seedIds.toSet()
        val neighborIds = edges.flatMap { e ->
            buildList {
                if (e.sourceId in seeds) add(e.targetId)
                if (e.targetId in seeds) add(e.sourceId)
            }
        }.toSet()
        return entities.filter { it.id in neighborIds && it.deletedAt == null && it.sensitivity != BrainSensitivity.SECRET }
            .take(limit)
    }

    override suspend fun getEdgesForEntities(seedIds: List<String>, limit: Int): List<BrainEdge> {
        val seeds = seedIds.toSet()
        return edges.filter { it.sourceId in seeds || it.targetId in seeds }
            .sortedByDescending { it.weight }
            .take(limit)
    }

    override fun observeAllEdges(): Flow<List<BrainEdge>> = flowOf(edges.toList())
    override suspend fun getAllEdgesForBackup(): List<BrainEdge> = edges.toList()

    override suspend fun insertSession(session: BrainSession) { sessions += session }
    override suspend fun insertSessionsIgnore(sessions: List<BrainSession>) {
        sessions.forEach { s -> if (this.sessions.none { it.id == s.id }) this.sessions += s }
    }

    override suspend fun updateSession(session: BrainSession): Int {
        val idx = sessions.indexOfFirst { it.id == session.id }
        if (idx >= 0) sessions[idx] = session
        return if (idx >= 0) 1 else 0
    }

    override suspend fun getSession(id: String): BrainSession? = sessions.firstOrNull { it.id == id }

    override suspend fun getRecentSummarizedSessions(limit: Int): List<BrainSession> =
        sessions.filter { it.summaryText.isNotBlank() }.sortedByDescending { it.endedAt }.take(limit)

    override fun observeRecentSessions(): Flow<List<BrainSession>> = flowOf(sessions.toList())
    override suspend fun getAllSessionsForBackup(): List<BrainSession> = sessions.toList()

    override suspend fun insertTurn(turn: BrainSessionTurn): Long {
        val id = nextLongId++
        turns += turn.copy(id = id)
        return id
    }

    override suspend fun insertTurnsIgnore(turns: List<BrainSessionTurn>) {
        turns.forEach { insertTurn(it) }
    }

    override suspend fun getRecentTurnsDesc(sessionId: String, limit: Int): List<BrainSessionTurn> =
        turns.filter { it.sessionId == sessionId }.sortedByDescending { it.timestamp }.take(limit)

    override fun observeTurnsForSession(sessionId: String): Flow<List<BrainSessionTurn>> =
        flowOf(turns.filter { it.sessionId == sessionId }.sortedBy { it.timestamp })

    override suspend fun pruneOldTurns(keepLatest: Int) {
        if (turns.size > keepLatest) {
            val keep = turns.sortedByDescending { it.timestamp }.take(keepLatest).toSet()
            turns.retainAll(keep)
        }
    }

    override suspend fun getAllTurnsForBackup(): List<BrainSessionTurn> = turns.toList()

    override suspend fun insertCommitment(commitment: BrainCommitment): Long {
        val id = nextLongId++
        commitments += commitment.copy(id = id)
        return id
    }

    override suspend fun insertCommitmentsIgnore(commitments: List<BrainCommitment>) {
        commitments.forEach { insertCommitment(it) }
    }

    override suspend fun updateCommitment(commitment: BrainCommitment): Int {
        val idx = commitments.indexOfFirst { it.id == commitment.id }
        if (idx >= 0) commitments[idx] = commitment
        return if (idx >= 0) 1 else 0
    }

    override suspend fun getCommitmentById(id: Long): BrainCommitment? = commitments.firstOrNull { it.id == id }

    override suspend fun findActiveCommitmentByTitle(normalizedTitle: String): BrainCommitment? =
        commitments.firstOrNull { it.normalizedTitle == normalizedTitle && it.status !in setOf("COMPLETED", "DROPPED") }

    override suspend fun updateCommitmentStatus(id: Long, status: String, now: Long) {
        val idx = commitments.indexOfFirst { it.id == id }
        if (idx >= 0) commitments[idx] = commitments[idx].copy(status = status, updatedAt = now)
    }

    override suspend fun getAllCommitments(): List<BrainCommitment> = commitments.toList()
    override fun observeAllCommitments(): Flow<List<BrainCommitment>> = flowOf(commitments.toList())
    override suspend fun getCommitmentsForDate(dateIso: String): List<BrainCommitment> =
        commitments.filter { it.dueDateIso == dateIso && it.status !in setOf("DROPPED", "REJECTED", "COMPLETED") }

    override suspend fun getActivePostponements(limit: Int): List<BrainCommitment> =
        commitments.filter { it.postponeCount >= 1 && it.status !in setOf("COMPLETED", "DROPPED") }
            .sortedByDescending { it.postponeCount }
            .take(limit)

    override fun observeActivePostponements(): Flow<List<BrainCommitment>> =
        flowOf(commitments.filter { it.postponeCount >= 1 && it.status !in setOf("COMPLETED", "DROPPED") })

    override suspend fun deleteAllCommitments() { commitments.clear() }

    override suspend fun deleteCommitmentById(id: Long) {
        commitments.removeIf { it.id == id }
    }

    override suspend fun updateCommitmentDetails(
        id: Long,
        title: String,
        normTitle: String,
        dateIso: String?,
        startTime: String?,
        now: Long
    ) {
        val idx = commitments.indexOfFirst { it.id == id }
        if (idx >= 0) {
            commitments[idx] = commitments[idx].copy(
                title = title,
                normalizedTitle = normTitle,
                dueDateIso = dateIso,
                startTime = startTime,
                updatedAt = now
            )
        }
    }

    override suspend fun insertDecision(decision: BrainDecision): Long {
        val id = nextLongId++
        decisions += decision.copy(id = id)
        return id
    }

    override suspend fun insertDecisionsIgnore(decisions: List<BrainDecision>) {
        decisions.forEach { insertDecision(it) }
    }

    override suspend fun updateDecision(decision: BrainDecision): Int {
        val idx = decisions.indexOfFirst { it.id == decision.id }
        if (idx >= 0) decisions[idx] = decision
        return if (idx >= 0) 1 else 0
    }

    override suspend fun getOpenDecisions(limit: Int): List<BrainDecision> =
        decisions.filter { it.status != "REVIEWED" }.take(limit)

    override suspend fun getDecisionsDueForFollowUp(todayIso: String): List<BrainDecision> =
        decisions.filter { it.status != "REVIEWED" && it.followUpDateIso != null && it.followUpDateIso <= todayIso }

    override fun observeDecisions(): Flow<List<BrainDecision>> = flowOf(decisions.toList())
    override suspend fun getAllDecisionsForBackup(): List<BrainDecision> = decisions.toList()

    override suspend fun insertRhythm(rhythm: BrainRhythm) {
        rhythms.removeAll { it.key == rhythm.key }
        rhythms += rhythm
    }

    override suspend fun insertRhythmsIgnore(rhythms: List<BrainRhythm>) {
        rhythms.forEach { r -> if (this.rhythms.none { it.key == r.key }) this.rhythms += r }
    }

    override suspend fun updateRhythm(rhythm: BrainRhythm): Int {
        val idx = rhythms.indexOfFirst { it.key == rhythm.key }
        if (idx >= 0) rhythms[idx] = rhythm
        return if (idx >= 0) 1 else 0
    }

    override suspend fun getRhythm(key: String): BrainRhythm? = rhythms.firstOrNull { it.key == key }
    override suspend fun getAllRhythms(): List<BrainRhythm> = rhythms.toList()
    override fun observeAllRhythms(): Flow<List<BrainRhythm>> = flowOf(rhythms.toList())
}
