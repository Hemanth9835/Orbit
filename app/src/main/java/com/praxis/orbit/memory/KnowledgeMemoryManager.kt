package com.praxis.orbit.memory

import com.praxis.orbit.data.MemoryDao
import com.praxis.orbit.data.MemoryEntryEntity

/**
 * Offline-first personal knowledge & memory manager backed by Room FTS.
 */
class KnowledgeMemoryManager(
    private val memoryDao: MemoryDao
) {
    suspend fun remember(
        category: String,
        subject: String,
        content: String,
        source: String = "user_chat"
    ): Long {
        val entry = MemoryEntryEntity(
            category = category.trim().ifBlank { "note" },
            subject = subject.trim().ifBlank { "General" },
            content = content.trim(),
            source = source,
            createdAtEpochMs = System.currentTimeMillis()
        )
        return memoryDao.insertMemory(entry)
    }

    suspend fun search(query: String, limit: Int = 10): List<MemoryEntryEntity> {
        val sanitized = sanitizeFtsQuery(query)
        if (sanitized.isBlank()) return emptyList()
        return memoryDao.searchFts(sanitized, limit)
    }

    companion object {
        fun sanitizeFtsQuery(raw: String): String {
            val tokens = raw.trim()
                .split(Regex("\\s+"))
                .map { it.replace(Regex("[^A-Za-z0-9_]"), "") }
                .filter { it.isNotBlank() }
            if (tokens.isEmpty()) return ""
            return tokens.joinToString(" ") { "$it*" }
        }
    }
}
