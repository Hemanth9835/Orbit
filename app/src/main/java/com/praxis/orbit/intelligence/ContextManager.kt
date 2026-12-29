package com.praxis.orbit.intelligence

import com.praxis.orbit.data.ConversationMessageEntity
import com.praxis.orbit.data.brain.BrainSessionTurn

/**
 * Bounded multi-turn conversation & dialogue-state manager.
 * Resolves follow-up references, pronouns ("it", "that", "him", "her"), and time tweaks
 * against recent unified `BrainSessionTurn`s within the 4 GB context budget.
 */
class ContextManager(
    private val maxTurns: Int = 8,
    private val maxContextChars: Int = 2400
) {
    private val followUpPrefixes = listOf(
        "make it", "change it", "set it", "move it", "move that",
        "actually", "instead", "for ", "at ", "on ", "tomorrow", "today", "also "
    )

    private val pronounRegex = Regex("""\b(it|that|him|her|his|their|same)\b""", RegexOption.IGNORE_CASE)

    fun isLikelyFollowUp(userInput: String): Boolean {
        val normalized = userInput.trim().lowercase()
        if (normalized.isBlank()) return false
        val wordCount = normalized.split(Regex("\\s+")).size
        if (wordCount <= 6 && followUpPrefixes.any { normalized.startsWith(it) }) {
            return true
        }
        return wordCount <= 7 && pronounRegex.containsMatchIn(normalized)
    }

    fun resolveInputWithTurns(
        userInput: String,
        recentTurnsDesc: List<BrainSessionTurn>
    ): String {
        val cleaned = userInput.trim()
        if (cleaned.isBlank() || !isLikelyFollowUp(cleaned)) return cleaned
        val lastUserTurn = recentTurnsDesc
            .firstOrNull { it.role == "user" && it.content.isNotBlank() }
            ?.content
            ?.trim()
            ?: return cleaned
        val combined = "$lastUserTurn ($cleaned)"
        return if (combined.length <= maxContextChars) combined else cleaned
    }

    fun formatBoundedTurns(recentTurnsDesc: List<BrainSessionTurn>): String {
        if (recentTurnsDesc.isEmpty()) return ""
        val chronological = recentTurnsDesc.take(maxTurns).reversed()
        val builder = StringBuilder()
        for (turn in chronological) {
            val line = "${turn.role}: ${turn.content.trim()}\n"
            if (builder.length + line.length > maxContextChars) break
            builder.append(line)
        }
        return builder.toString().trim()
    }

    // Legacy compatibility overloads for unit tests
    fun resolveInputWithContext(
        userInput: String,
        recentMessagesDesc: List<ConversationMessageEntity>
    ): String {
        val cleaned = userInput.trim()
        if (cleaned.isBlank() || !isLikelyFollowUp(cleaned)) return cleaned
        val lastUserTurn = recentMessagesDesc
            .firstOrNull { it.role == "user" && it.content.isNotBlank() }
            ?.content
            ?.trim()
            ?: return cleaned
        val combined = "$lastUserTurn ($cleaned)"
        return if (combined.length <= maxContextChars) combined else cleaned
    }

    fun formatBoundedHistory(recentMessagesDesc: List<ConversationMessageEntity>): String {
        if (recentMessagesDesc.isEmpty()) return ""
        val chronological = recentMessagesDesc.take(maxTurns).reversed()
        val builder = StringBuilder()
        for (msg in chronological) {
            val line = "${msg.role}: ${msg.content.trim()}\n"
            if (builder.length + line.length > maxContextChars) break
            builder.append(line)
        }
        return builder.toString().trim()
    }
}
