package com.praxis.orbit.data.lifegraph

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface LifeGraphDao {

    // --- Nodes (Cascade-Safe In-Place Upsert) ---
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertNode(node: LifeGraphNodeEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertNodesIgnore(nodes: List<LifeGraphNodeEntity>)

    @Update
    suspend fun updateNode(node: LifeGraphNodeEntity): Int

    /**
     * Cascade-safe upsert: updates existing node in place instead of ON CONFLICT REPLACE
     * so linked lg_edges, lg_embeddings, and lg_events are NEVER wiped by ON DELETE CASCADE.
     */
    @Transaction
    suspend fun upsertNode(node: LifeGraphNodeEntity): String {
        val existingById = getNodeById(node.id)
        if (existingById != null) {
            updateNode(node.copy(createdAtEpochMs = existingById.createdAtEpochMs))
            return existingById.id
        }
        val existingByTitle = findActiveNodeByNormalizedTitleAndType(node.normalizedTitle, node.type)
        return if (existingByTitle != null) {
            updateNode(
                node.copy(
                    id = existingByTitle.id,
                    createdAtEpochMs = existingByTitle.createdAtEpochMs
                )
            )
            existingByTitle.id
        } else {
            insertNode(node)
            node.id
        }
    }

    @Query("SELECT * FROM lg_nodes WHERE id = :id LIMIT 1")
    suspend fun getNodeById(id: String): LifeGraphNodeEntity?

    @Query(
        "SELECT * FROM lg_nodes WHERE normalizedTitle = :normalizedTitle AND type = :type " +
            "AND deletedAtEpochMs IS NULL LIMIT 1"
    )
    suspend fun findActiveNodeByNormalizedTitleAndType(
        normalizedTitle: String,
        type: String
    ): LifeGraphNodeEntity?

    @Query("SELECT * FROM lg_nodes WHERE deletedAtEpochMs IS NULL ORDER BY updatedAtEpochMs DESC")
    fun observeActiveNodes(): Flow<List<LifeGraphNodeEntity>>

    @Query("SELECT * FROM lg_nodes WHERE type = :type AND deletedAtEpochMs IS NULL ORDER BY updatedAtEpochMs DESC")
    fun observeActiveNodesByType(type: String): Flow<List<LifeGraphNodeEntity>>

    @Query(
        "SELECT * FROM lg_nodes WHERE deletedAtEpochMs IS NULL " +
            "AND sensitivity != 'SECRET' ORDER BY updatedAtEpochMs DESC LIMIT :limit"
    )
    suspend fun getRecentNonSecretNodes(limit: Int = 500): List<LifeGraphNodeEntity>

    @Query(
        """
        SELECT lg_nodes.* FROM lg_nodes
        JOIN lg_nodes_fts ON lg_nodes.rowid = lg_nodes_fts.docid
        WHERE lg_nodes_fts MATCH :ftsQuery
          AND lg_nodes.deletedAtEpochMs IS NULL
          AND lg_nodes.sensitivity != 'SECRET'
        ORDER BY lg_nodes.importanceScore DESC, lg_nodes.updatedAtEpochMs DESC
        LIMIT :limit
        """
    )
    suspend fun searchNonSecretNodesFts(ftsQuery: String, limit: Int = 12): List<LifeGraphNodeEntity>

    @Query(
        """
        SELECT lg_nodes.* FROM lg_nodes
        JOIN lg_nodes_fts ON lg_nodes.rowid = lg_nodes_fts.docid
        WHERE lg_nodes_fts MATCH :ftsQuery
          AND lg_nodes.deletedAtEpochMs IS NULL
          AND lg_nodes.sensitivity = 'SECRET'
        ORDER BY lg_nodes.updatedAtEpochMs DESC
        LIMIT :limit
        """
    )
    suspend fun searchSecretNodesFts(ftsQuery: String, limit: Int = 5): List<LifeGraphNodeEntity>

    @Query("UPDATE lg_nodes SET deletedAtEpochMs = :deletedAtEpochMs WHERE id = :id")
    suspend fun softDeleteNode(id: String, deletedAtEpochMs: Long)

    @Query("UPDATE lg_nodes SET deletedAtEpochMs = NULL, updatedAtEpochMs = :nowEpochMs WHERE id = :id")
    suspend fun restoreNode(id: String, nowEpochMs: Long)

    // --- Edges & 1-Hop Graph Traversal ---
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertEdgeIgnore(edge: LifeGraphEdgeEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertEdgesIgnore(edges: List<LifeGraphEdgeEntity>)

    @Query("SELECT * FROM lg_edges WHERE sourceId = :nodeId ORDER BY weight DESC, createdAtEpochMs DESC")
    suspend fun getEdgesFrom(nodeId: String): List<LifeGraphEdgeEntity>

    @Query("SELECT * FROM lg_edges WHERE targetId = :nodeId ORDER BY weight DESC, createdAtEpochMs DESC")
    suspend fun getEdgesTo(nodeId: String): List<LifeGraphEdgeEntity>

    @Query(
        """
        SELECT DISTINCT n.* FROM lg_nodes n
        WHERE n.deletedAtEpochMs IS NULL
          AND n.sensitivity != 'SECRET'
          AND n.id IN (
              SELECT targetId FROM lg_edges WHERE sourceId IN (:seedNodeIds)
              UNION
              SELECT sourceId FROM lg_edges WHERE targetId IN (:seedNodeIds)
          )
        ORDER BY n.importanceScore DESC, n.updatedAtEpochMs DESC
        LIMIT :limit
        """
    )
    suspend fun getOneHopNeighborsNonSecret(seedNodeIds: List<String>, limit: Int = 12): List<LifeGraphNodeEntity>

    // --- Quantized INT8 Embeddings ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEmbedding(embedding: LifeGraphEmbeddingEntity)

    @Query(
        """
        SELECT e.* FROM lg_embeddings e
        INNER JOIN lg_nodes n ON n.id = e.nodeId
        WHERE n.deletedAtEpochMs IS NULL AND n.sensitivity != 'SECRET'
        """
    )
    suspend fun getActiveNonSecretEmbeddings(): List<LifeGraphEmbeddingEntity>

    // --- Node Event Timeline ---
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertEvent(event: LifeGraphEventEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertEventsIgnore(events: List<LifeGraphEventEntity>)

    @Query("SELECT * FROM lg_events WHERE primaryNodeId = :nodeId ORDER BY occurredAtEpochMs DESC LIMIT :limit")
    suspend fun getEventsForNode(nodeId: String, limit: Int = 50): List<LifeGraphEventEntity>

    // --- Full Backup Queries ---
    @Query("SELECT * FROM lg_nodes ORDER BY createdAtEpochMs ASC")
    suspend fun getAllNodesForBackup(): List<LifeGraphNodeEntity>

    @Query("SELECT * FROM lg_edges ORDER BY createdAtEpochMs ASC")
    suspend fun getAllEdgesForBackup(): List<LifeGraphEdgeEntity>

    @Query("SELECT * FROM lg_events ORDER BY occurredAtEpochMs ASC")
    suspend fun getAllEventsForBackup(): List<LifeGraphEventEntity>
}
