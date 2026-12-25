package com.praxis.orbit.personalization

import com.praxis.orbit.data.brain.BrainDao
import com.praxis.orbit.data.brain.BrainRhythmCategory

/**
 * Zero-drift, user-confirmed alias store backed by Brain v9 `user_rhythms`.
 */
object PersonalizationAliasStore {

    private const val ALIAS_PREFIX = "alias:"

    suspend fun saveConfirmedAlias(
        brainDao: BrainDao,
        rawPhrase: String,
        resolvedName: String,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val keyNorm = rawPhrase.trim().lowercase()
        val valClean = resolvedName.trim()
        if (keyNorm.isBlank() || valClean.isBlank()) return

        brainDao.upsertRhythm(
            key = "$ALIAS_PREFIX$keyNorm",
            category = BrainRhythmCategory.PERSONA_STYLE,
            valueText = valClean,
            numericHour = -1,
            now = nowMs
        )
    }

    suspend fun resolveAliases(rawInput: String, brainDao: BrainDao?): String {
        if (brainDao == null || rawInput.isBlank()) return rawInput
        val aliases = brainDao.getAllRhythms()
            .filter { it.key.startsWith(ALIAS_PREFIX) }
        if (aliases.isEmpty()) return rawInput

        var updated = rawInput
        for (alias in aliases) {
            val rawAlias = alias.key.removePrefix(ALIAS_PREFIX)
            if (rawAlias.isNotBlank() && updated.contains(rawAlias, ignoreCase = true)) {
                updated = updated.replace(Regex(Regex.escape(rawAlias), RegexOption.IGNORE_CASE), alias.valueText)
            }
        }
        return updated
    }
}
