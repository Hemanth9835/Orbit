package com.praxis.orbit.memory

import com.praxis.orbit.companion.CallTurnRecord
import com.praxis.orbit.companion.PostCallMemoryExtractor
import com.praxis.orbit.data.lifegraph.LifeGraphDao
import com.praxis.orbit.data.lifegraph.LifeGraphEdgeEntity
import com.praxis.orbit.data.lifegraph.LifeGraphEmbeddingEntity
import com.praxis.orbit.data.lifegraph.LifeGraphEventEntity
import com.praxis.orbit.data.lifegraph.LifeGraphNodeEntity
import com.praxis.orbit.data.lifegraph.LifeGraphNodeType
import com.praxis.orbit.data.lifegraph.LifeGraphSensitivity
import com.praxis.orbit.intelligence.LiteRtGpuSLMEngine
import com.praxis.orbit.repository.LifeGraphRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Chapter3MemoryAndBrainTest {

    private class Chapter3FakeLifeGraphDao : LifeGraphDao {
        val nodes = mutableMapOf<String, LifeGraphNodeEntity>()
        val edges = mutableListOf<LifeGraphEdgeEntity>()
        val embeddings = mutableMapOf<String, LifeGraphEmbeddingEntity>()
        val events = mutableListOf<LifeGraphEventEntity>()

        override suspend fun insertNode(node: LifeGraphNodeEntity) { nodes[node.id] = node }
        override suspend fun insertNodesIgnore(nodes: List<LifeGraphNodeEntity>) { nodes.forEach { this.nodes.putIfAbsent(it.id, it) } }
        override suspend fun updateNode(node: LifeGraphNodeEntity): Int =
            if (nodes.containsKey(node.id)) { nodes[node.id] = node; 1 } else 0
        override suspend fun getNodeById(id: String): LifeGraphNodeEntity? = nodes[id]
        override suspend fun findActiveNodeByNormalizedTitleAndType(normalizedTitle: String, type: String): LifeGraphNodeEntity? =
            nodes.values.firstOrNull { it.normalizedTitle == normalizedTitle && it.type == type && it.deletedAtEpochMs == null }
        override fun observeActiveNodes(): Flow<List<LifeGraphNodeEntity>> = flowOf(nodes.values.filter { it.deletedAtEpochMs == null })
        override fun observeActiveNodesByType(type: String): Flow<List<LifeGraphNodeEntity>> =
            flowOf(nodes.values.filter { it.type == type && it.deletedAtEpochMs == null })
        override suspend fun getRecentNonSecretNodes(limit: Int): List<LifeGraphNodeEntity> =
            nodes.values.filter { it.deletedAtEpochMs == null && it.sensitivity != LifeGraphSensitivity.SECRET }.take(limit)
        override suspend fun searchNonSecretNodesFts(ftsQuery: String, limit: Int): List<LifeGraphNodeEntity> = emptyList()
        override suspend fun searchSecretNodesFts(ftsQuery: String, limit: Int): List<LifeGraphNodeEntity> = emptyList()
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
        override suspend fun getOneHopNeighborsNonSecret(seedNodeIds: List<String>, limit: Int): List<LifeGraphNodeEntity> = emptyList()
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
    fun `extractCommitmentsDigest preserves LifeDossierBuilder memory and continuity sections`() {
        val sampleDossier = """
            Last Talk (CALL, mood=CALM): Discussed Orbit presentation.
            Open Threads: Presentation prep
            Active Goals: Launch Orbit: Finalize release polish
            Postponed Watchlist: Gym [postponed 2x]
            Open Decisions: Pick cloud backup
            Routines: morning_checkin_hour=8:00
            Connected Memories: [people] Bhavneet: Handles RC papers
            Today's Real Calendar: No events scheduled.
        """.trimIndent()

        val digest = LiteRtGpuSLMEngine.extractCommitmentsDigest(sampleDossier)
        val keptPrefixes = listOf(
            "Last Talk (",
            "Open Threads:",
            "Active Goals:",
            "Postponed Watchlist:",
            "Open Decisions:",
            "Routines:",
            "Connected Memories:",
            "Today's Real Calendar:"
        )
        keptPrefixes.forEach { prefix ->
            assertTrue("Missing expected dossier line for $prefix in:\n$digest", digest.contains(prefix))
        }
    }

    @Test
    fun `recency decay boosts fresh 24h memories and gently decays older stale memories`() {
        val now = 1_800_000_000_000L
        val fresh1h = LifeGraphRetriever.computeRecencyDecayMultiplier(now - 3_600_000L, now)
        val day3 = LifeGraphRetriever.computeRecencyDecayMultiplier(now - 3 * 86_400_000L, now)
        val day60 = LifeGraphRetriever.computeRecencyDecayMultiplier(now - 60L * 86_400_000L, now)

        assertTrue("Expected fresh 1h boost > 1.05, got $fresh1h", fresh1h > 1.05)
        assertEquals(1.0, day3, 0.001)
        assertTrue("Expected 60-day memory decayed between 0.55 and 0.80, got $day60", day60 in 0.55..0.80)
        assertTrue(fresh1h > day3 && day3 > day60)
    }

    @Test
    fun `post call extractor semantic merges and auto links co occurring session nodes`() = runTest {
        val fakeDao = com.praxis.orbit.FakeBrainDao()
        val summary = PostCallMemoryExtractor.extractAndPersist(
            sessionId = "call_ch3",
            turns = listOf(
                CallTurnRecord("user", "My goal is finishing the Orbit presentation"),
                CallTurnRecord("user", "Remember that Bhavneet handles my insurance papers")
            ),
            brainDao = fakeDao
        )
        assertTrue(summary.capturedItems.size >= 2)
        assertTrue(
            "Expected auto-created associative brain_edges between session entities, got ${fakeDao.edges.size}",
            fakeDao.edges.isNotEmpty()
        )
    }

    @Test
    fun `semantic merge supersedes replaced facts instead of leaving contradicting duplicates`() = runTest {
        val fakeDao = Chapter3FakeLifeGraphDao()
        val repo = LifeGraphRepository(fakeDao)

        val firstId = repo.upsertWithSemanticMerge(
            type = LifeGraphNodeType.PREFERENCE,
            title = "Morning Workout",
            summary = "Workout alarm at 6:30 AM"
        )
        val secondId = repo.upsertWithSemanticMerge(
            type = LifeGraphNodeType.PREFERENCE,
            title = "Workout Time",
            summary = "Moved gym workout to 7:00 PM",
            replacesQuery = "Morning Workout"
        )

        val active = fakeDao.getRecentNonSecretNodes(limit = 50)
        assertEquals(1, active.size)
        assertEquals(secondId, active.first().id)
        assertTrue(active.first().summary.contains("7:00 PM"))
        assertTrue("Expected original node soft-deleted when title differed: $firstId", fakeDao.getNodeById(firstId)?.deletedAtEpochMs != null)
    }
}
