package com.praxis.orbit.companion

import com.praxis.orbit.data.brain.BrainDao
import com.praxis.orbit.data.brain.BrainEntityType
import com.praxis.orbit.data.brain.BrainSensitivity
import com.praxis.orbit.intelligence.TokenBudgeter
import com.praxis.orbit.memory.LifeGraphRetriever
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

data class StructuredLifeDossier(
    val userName: String,
    val lastSessionSummary: String?,
    val lastSessionMood: String?,
    val activeGoals: List<String>,
    val postponementWatchlist: List<String>,
    val openDecisions: List<String>,
    val graphRelationshipLines: List<String>,
    val relevantContextLines: List<String>,
    val formattedBlock: String,
    val estimatedTokens: Int
)

/**
 * Brain v9 Spreading-Activation Human-PA Dossier Builder (~280–340 tokens).
 * Combines:
 * - Last talk narrative + emotional trajectory (startMood -> endMood) + open threads
 * - Active goals & projects with emotional valence cues (stressed vs. energized)
 * - Postponement watchlist from unified `commitments`
 * - 1-hop real relationship edges from `brain_edges` (e.g., "Android Capstone --INVOLVES--> Prof. Sharma")
 * - Upcoming People birthdays from `brain_entities` (`PERSON`)
 * - Open decisions & learned behavioral/emotional rhythms
 * Strictly excludes SECRET entities.
 */
class LifeDossierBuilder(
    private val brainDao: BrainDao? = null
) {

    suspend fun build(
        userName: String,
        currentQuery: String = "",
        maxDossierTokens: Int = 340
    ): StructuredLifeDossier = withContext(Dispatchers.IO) {
        val safeName = userName.trim().ifBlank { "Friend" }
        val dao = brainDao

        val latestSession = runCatching { dao?.getRecentSummarizedSessions(limit = 1)?.firstOrNull() }.getOrNull()
        val openThreads = latestSession?.openThreadsJson?.let { parseStringArray(it) }.orEmpty()

        val activePostponements = runCatching { dao?.getActivePostponements(limit = 4).orEmpty() }
            .getOrDefault(emptyList())
        val postponementLines = activePostponements
            .take(3)
            .map { item ->
                val suffix = if (item.lastPostponeReason.isNotBlank()) " (${item.lastPostponeReason.take(36)})" else ""
                "${item.title} [pushed ${item.postponeCount}x]$suffix"
            }

        val openDecisionItems = runCatching { dao?.getOpenDecisions(limit = 2).orEmpty() }
            .getOrDefault(emptyList())
        val decisionLines = openDecisionItems.map { "${it.topic} (${it.status})" }

        val nonSecretEntities = runCatching { dao?.getRecentNonSecretEntities(limit = 80).orEmpty() }
            .getOrDefault(emptyList())
            .filter { it.sensitivity != BrainSensitivity.SECRET }

        val goalEntities = nonSecretEntities
            .filter { it.type == BrainEntityType.GOAL || it.type == BrainEntityType.PROJECT || it.type == BrainEntityType.HABIT }
            .take(3)
        val goalLines = goalEntities.map { g ->
            val emoTag = when {
                g.emotionalValence <= -0.45f -> " [feels heavy/stressed]"
                g.emotionalValence >= 0.50f -> " [energizing]"
                else -> ""
            }
            "${g.title}$emoTag: ${g.summary.take(64)}"
        }

        // Upcoming birthdays within 7 days from unified PERSON entities
        val upcomingBirthdays = findUpcomingBirthdays(
            nonSecretEntities.filter { it.type == BrainEntityType.PERSON }
        )

        // Real 1-hop relationship edges from `brain_edges` connecting active entities!
        val entityById = nonSecretEntities.associateBy { it.id }
        val seedIds = goalEntities.map { it.id }
        val relationshipLines = if (dao != null && seedIds.isNotEmpty()) {
            runCatching { dao.getEdgesForEntities(seedIds, limit = 6) }
                .getOrDefault(emptyList())
                .mapNotNull { edge ->
                    val src = entityById[edge.sourceId]
                    val dst = entityById[edge.targetId]
                    if (src != null && dst != null &&
                        src.sensitivity != BrainSensitivity.SECRET &&
                        dst.sensitivity != BrainSensitivity.SECRET
                    ) {
                        "${src.title} --${edge.relation.lowercase(Locale.ROOT)}--> ${dst.title}"
                    } else {
                        null
                    }
                }
                .distinct()
                .take(3)
        } else {
            emptyList()
        }

        val rhythms = runCatching { dao?.getAllRhythms().orEmpty() }
            .getOrDefault(emptyList())
            .take(3)

        val retrievedLines = if (currentQuery.isNotBlank() && dao != null) {
            LifeGraphRetriever(dao)
                .retrieve(query = currentQuery, limit = 3, includeSecrets = false)
                .items
                .map { "[${it.category}] ${it.title}: ${it.content.take(80)}" }
        } else {
            emptyList()
        }

        val block = buildString {
            appendLine("User: $safeName")
            latestSession?.let { s ->
                val moodShift = if (s.startMood != s.endMood) "${s.startMood}->${s.endMood}" else s.endMood
                appendLine("Last Talk (${s.channel}, mood=$moodShift): ${s.summaryText.take(140)}")
                if (openThreads.isNotEmpty()) {
                    appendLine("Open Threads: ${openThreads.joinToString(", ").take(90)}")
                }
            }
            if (goalLines.isNotEmpty()) {
                appendLine("Active Goals: ${goalLines.joinToString(" | ")}")
            }
            if (relationshipLines.isNotEmpty()) {
                appendLine("Life Connections: ${relationshipLines.joinToString(" | ")}")
            }
            if (postponementLines.isNotEmpty()) {
                appendLine("Postponed Watchlist: ${postponementLines.joinToString(" | ")}")
            }
            if (decisionLines.isNotEmpty()) {
                appendLine("Open Decisions: ${decisionLines.joinToString(" | ")}")
            }
            if (upcomingBirthdays.isNotEmpty()) {
                appendLine("Upcoming Birthdays: ${upcomingBirthdays.joinToString(", ")}")
            }
            if (rhythms.isNotEmpty()) {
                appendLine("Rhythms: ${rhythms.joinToString(", ") { "${it.key}=${it.valueText}" }}")
            }
            if (retrievedLines.isNotEmpty()) {
                appendLine("Connected Memories: ${retrievedLines.joinToString(" | ")}")
            }
        }.trim()

        val maxChars = (maxDossierTokens * 3.5).toInt()
        val boundedBlock = if (block.length <= maxChars) block else block.take(maxChars).trimEnd()

        StructuredLifeDossier(
            userName = safeName,
            lastSessionSummary = latestSession?.summaryText,
            lastSessionMood = latestSession?.endMood,
            activeGoals = goalLines,
            postponementWatchlist = postponementLines,
            openDecisions = decisionLines,
            graphRelationshipLines = relationshipLines,
            relevantContextLines = retrievedLines,
            formattedBlock = boundedBlock,
            estimatedTokens = TokenBudgeter.estimateTokens(boundedBlock)
        )
    }

    private fun parseStringArray(rawJson: String): List<String> {
        return runCatching {
            val arr = JSONArray(rawJson)
            (0 until arr.length()).mapNotNull { i -> arr.optString(i).trim().takeIf { it.isNotBlank() } }
        }.getOrDefault(emptyList())
    }

    private fun findUpcomingBirthdays(people: List<com.praxis.orbit.data.brain.BrainEntity>): List<String> {
        if (people.isEmpty()) return emptyList()
        val fmt = DateTimeFormatter.ofPattern("MM-dd", Locale.ROOT)
        val next7Days = (0L..7L).map { LocalDate.now().plusDays(it).format(fmt) }.toSet()
        return people.mapNotNull { p ->
            val bday = runCatching { JSONObject(p.attributesJson).optString("birthdayMmDd", "") }.getOrDefault("")
            if (bday in next7Days) "${p.title} ($bday)" else null
        }.take(2)
    }
}
