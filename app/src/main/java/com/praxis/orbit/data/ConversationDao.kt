package com.praxis.orbit.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ConversationDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSessionIgnore(session: ConversationSessionEntity): Long

    @Update
    suspend fun updateSession(session: ConversationSessionEntity): Int

    /**
     * Cascade-safe session upsert: avoids ON CONFLICT REPLACE deleting the parent session
     * and wiping conversation_messages via ON DELETE CASCADE.
     */
    @Transaction
    suspend fun upsertSession(session: ConversationSessionEntity) {
        val insertedId = insertSessionIgnore(session)
        if (insertedId == -1L) {
            updateSession(session)
        }
    }

    @Query("SELECT * FROM conversation_sessions WHERE sessionId = :sessionId LIMIT 1")
    suspend fun getSession(sessionId: String): ConversationSessionEntity?

    @Query("SELECT * FROM conversation_sessions ORDER BY updatedAtEpochMs DESC")
    fun observeSessions(): Flow<List<ConversationSessionEntity>>

    @Insert
    suspend fun insertMessage(message: ConversationMessageEntity): Long

    @Query(
        "SELECT * FROM conversation_messages WHERE sessionId = :sessionId " +
            "ORDER BY timestampEpochMs DESC, id DESC LIMIT :limit"
    )
    suspend fun getRecentMessagesDesc(sessionId: String, limit: Int): List<ConversationMessageEntity>

    @Query(
        "SELECT * FROM conversation_messages WHERE sessionId = :sessionId " +
            "ORDER BY timestampEpochMs ASC, id ASC"
    )
    fun observeMessages(sessionId: String): Flow<List<ConversationMessageEntity>>

    @Query("DELETE FROM conversation_messages WHERE sessionId = :sessionId")
    suspend fun clearSessionMessages(sessionId: String)
}
