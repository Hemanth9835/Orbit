package com.praxis.orbit.personalization

import com.praxis.orbit.data.MemoryEntryEntity
import com.praxis.orbit.data.SensitivityTier
import com.praxis.orbit.data.brain.BrainEntity
import com.praxis.orbit.data.brain.BrainSensitivity

/**
 * Personal briefing builder:
 * Generates a concise, human-like daily summary from local non-secret Brain v9 entities and preferences.
 * Never leaks SECRET credentials (PINs, passwords, keys) onto plaintext briefing cards.
 */
object MorningBriefingBuilder {

    fun buildFromBrain(
        entities: List<BrainEntity>,
        preferredStudyHour: Int
    ): String {
        val safe = entities.filterNot { it.sensitivity == BrainSensitivity.SECRET || it.deletedAt != null }
        val count = safe.size
        val latest = safe.firstOrNull()?.let { "${it.title}: ${it.summary}".take(80) }
        val studyText = "Your preferred study time is %02d:00.".format(preferredStudyHour.coerceIn(0, 23))
        return if (count == 0) {
            "Good day! Your Brain is ready. $studyText"
        } else {
            "You have $count active memory node(s). Latest: \"$latest\". $studyText"
        }
    }

    fun build(
        recentMemories: List<MemoryEntryEntity>,
        preferredStudyHour: Int
    ): String {
        val safeMemories = recentMemories.filterNot {
            it.category.equals("secret", ignoreCase = true) ||
                it.sensitivityTier.equals(SensitivityTier.SECRET, ignoreCase = true)
        }
        val memoryCount = safeMemories.size
        val latestFact = safeMemories.firstOrNull()?.content?.take(80)
        val studyText = "Your preferred study time is %02d:00.".format(preferredStudyHour.coerceIn(0, 23))
        return if (memoryCount == 0) {
            "Good day! Your vault is clear. $studyText"
        } else {
            "You have $memoryCount saved memories. Latest: \"$latestFact\". $studyText"
        }
    }
}
