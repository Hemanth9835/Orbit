package com.praxis.orbit.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface MemoryDao {

    @Insert
    suspend fun insertMemory(entry: MemoryEntryEntity): Long

    @Update
    suspend fun updateMemory(entry: MemoryEntryEntity)

    @Query(
        """
        SELECT memory_entries.* FROM memory_entries
        JOIN memory_entries_fts ON memory_entries.id = memory_entries_fts.rowid
        WHERE memory_entries_fts MATCH :ftsQuery
          AND memory_entries.isDeleted = 0
        ORDER BY memory_entries.createdAtEpochMs DESC
        LIMIT :limit
        """
    )
    suspend fun searchFts(ftsQuery: String, limit: Int = 10): List<MemoryEntryEntity>

    @Query("SELECT * FROM memory_entries WHERE isDeleted = 0 ORDER BY createdAtEpochMs DESC LIMIT :limit")
    suspend fun getRecentMemories(limit: Int = 20): List<MemoryEntryEntity>

    @Query("SELECT * FROM memory_entries WHERE isDeleted = 0 ORDER BY createdAtEpochMs DESC")
    fun observeActiveMemories(): Flow<List<MemoryEntryEntity>>

    @Query("SELECT * FROM memory_entries WHERE isDeleted = 0 AND category = :category ORDER BY createdAtEpochMs DESC")
    fun observeByCategory(category: String): Flow<List<MemoryEntryEntity>>

    @Query("UPDATE memory_entries SET isDeleted = :deleted WHERE id = :id")
    suspend fun setDeleted(id: Long, deleted: Boolean)

    @Query("DELETE FROM memory_entries WHERE id = :id")
    suspend fun hardDelete(id: Long)

    @Query("SELECT * FROM memory_entries WHERE isDeleted = 0 ORDER BY id ASC")
    suspend fun getAllForBackup(): List<MemoryEntryEntity>
}
