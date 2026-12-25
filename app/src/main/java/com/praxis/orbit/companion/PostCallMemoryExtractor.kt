package com.praxis.orbit.companion

import com.praxis.orbit.brain.AutoGraphLinker
import com.praxis.orbit.data.brain.BrainDao
import com.praxis.orbit.data.brain.BrainSession
import com.praxis.orbit.data.brain.BrainSessionChannel
import com.praxis.orbit.data.brain.BrainSessionTurn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.util.Locale

data class CallTurnRecord(
    val role: String, // "user" or "assistant"
    val text: String,
    val timestampEpochMs: Long = System.currentTimeMillis()
)

data class CapturedCallMemoryItem(
    val nodeId: String?,
    val label: String,
    val category: String
)

data class PostCallMemorySummary(
    val sessionId: String,
    val summaryText: String,
    val dominantMood: UserMood,
    val capturedItems: List<CapturedCallMemoryItem>,
    val recordedPostponements: List<String>,
    val openThreads: List<String>,
    val createdEdgesCount: Int = 0
)

/**
 * Brain v9 Post-Call Background Learning Engine (Off-Call, Zero Live Latency):
 * - Persists the unified `BrainSession` (startMood -> endMood) + `BrainSessionTurn`s
 * - Runs `AutoGraphLinker` across every user utterance to upsert entities, INT8 embeddings,
 *   real typed graph edges (`brain_edges`), emotional valence, and linked `commitments`
 * - Prunes old raw turns (>300) while preserving permanent distilled graph knowledge
 * - Returns exact entity IDs so the UI shows "What Orbit Remembered" with 1-tap Undo
 */
object PostCallMemoryExtractor {

    suspend fun extractAndPersist(
        sessionId: String,
        turns: List<CallTurnRecord>,
        brainDao: BrainDao? = null,
        channel: String = BrainSessionChannel.CALL,
        nowEpochMs: Long = System.currentTimeMillis()
    ): PostCallMemorySummary = withContext(Dispatchers.IO) {
        val userTurns = turns.filter { it.role == "user" && it.text.isNotBlank() }
        if (userTurns.isEmpty()) {
            return@withContext PostCallMemorySummary(
                sessionId = sessionId,
                summaryText = "Quick check-in call.",
                dominantMood = UserMood.NEUTRAL,
                capturedItems = emptyList(),
                recordedPostponements = emptyList(),
                openThreads = emptyList(),
                createdEdgesCount = 0
            )
        }

        val startMood = MoodDetector.detect(userTurns.first().text)
        val endMood = MoodDetector.detect(userTurns.last().text)
        val moodCounts = mutableMapOf<UserMood, Int>()
        val captured = mutableListOf<CapturedCallMemoryItem>()
        val postponements = mutableListOf<String>()
        val touchedEntityIds = linkedSetOf<String>()
        var totalEdges = 0

        // Ensure parent session exists before child turns & FK references
        val startedAt = turns.firstOrNull()?.timestampEpochMs ?: nowEpochMs
        brainDao?.upsertSessionCascadeSafe(
            BrainSession(
                id = sessionId,
                channel = channel,
                title = if (channel == BrainSessionChannel.CALL) "Orbit Call" else "Orbit Chat",
                summaryText = "",
                startMood = startMood.name,
                endMood = endMood.name,
                emotionalIntensity = kotlin.math.abs(AutoGraphLinker.moodToValence(endMood)),
                startedAt = startedAt,
                endedAt = nowEpochMs
            )
        )

        // Save all call turns into unified `session_turns`
        if (brainDao != null) {
            for (turn in turns) {
                val turnMood = if (turn.role == "user") MoodDetector.detect(turn.text).name else "NEUTRAL"
                brainDao.insertTurn(
                    BrainSessionTurn(
                        sessionId = sessionId,
                        role = turn.role,
                        content = turn.text,
                        detectedMood = turnMood,
                        intent = channel,
                        timestamp = turn.timestampEpochMs
                    )
                )
            }
            brainDao.pruneOldTurns(keepLatest = 300)
        }

        // Run AutoGraphLinker on each user turn to create real entities, embeddings, and graph edges!
        for (turn in userTurns) {
            val mood = MoodDetector.detect(turn.text)
            if (mood != UserMood.NEUTRAL) {
                moodCounts[mood] = (moodCounts[mood] ?: 0) + 1
            }
            if (brainDao != null) {
                val res = AutoGraphLinker.processUtterance(
                    text = turn.text,
                    sessionId = sessionId,
                    brainDao = brainDao,
                    now = turn.timestampEpochMs
                )
                touchedEntityIds += res.touchedEntityIds
                totalEdges += res.createdOrReinforcedEdges
                captured += res.capturedItems
                postponements += res.recordedPostponements
            }
        }

        // Cross-turn session edge reinforcement: connect top entities discussed across the same call!
        if (brainDao != null && touchedEntityIds.size >= 2) {
            val ids = touchedEntityIds.take(4).toList()
            val endValence = AutoGraphLinker.moodToValence(endMood)
            for (i in 0 until ids.size - 1) {
                brainDao.reinforceEdge(
                    sourceId = ids[i],
                    targetId = ids[i + 1],
                    relation = com.praxis.orbit.data.brain.BrainEdgeRelation.MENTIONS,
                    emotionalValence = endValence,
                    weightStep = 0.10f,
                    now = nowEpochMs
                )
                totalEdges++
            }
        }

        val dominantMood = moodCounts.maxByOrNull { it.value }?.key ?: endMood
        val uniqueCaptured = captured.distinctBy { it.label.lowercase(Locale.ROOT) }
        val uniquePostponements = postponements.distinct()
        val openThreads = (uniquePostponements + uniqueCaptured.filter { it.category == "goal" }.map { it.label })
            .distinct()
            .take(3)

        val summaryText = buildString {
            val snippet = userTurns.last().text.trim().take(100)
            val moodDesc = if (startMood != endMood) {
                "${startMood.name.lowercase(Locale.ROOT)} -> ${endMood.name.lowercase(Locale.ROOT)}"
            } else {
                dominantMood.name.lowercase(Locale.ROOT)
            }
            append("Talked (${userTurns.size} turns, mood: $moodDesc). ")
            if (openThreads.isNotEmpty()) {
                append("Focused on: ${openThreads.joinToString(", ")}. ")
            } else {
                append("Latest thought: \"$snippet\". ")
            }
            if (uniquePostponements.isNotEmpty()) {
                append("Deferred: ${uniquePostponements.joinToString(", ")}.")
            }
        }.trim()

        val linkedJson = JSONArray(touchedEntityIds.toList()).toString()
        val threadsJson = JSONArray(openThreads).toString()

        brainDao?.upsertSessionCascadeSafe(
            BrainSession(
                id = sessionId,
                channel = channel,
                title = if (channel == BrainSessionChannel.CALL) "Orbit Call" else "Orbit Chat",
                summaryText = summaryText,
                startMood = startMood.name,
                endMood = endMood.name,
                emotionalIntensity = kotlin.math.abs(AutoGraphLinker.moodToValence(dominantMood)),
                linkedEntityIdsJson = linkedJson,
                openThreadsJson = threadsJson,
                startedAt = startedAt,
                endedAt = nowEpochMs
            )
        )

        PostCallMemorySummary(
            sessionId = sessionId,
            summaryText = summaryText,
            dominantMood = dominantMood,
            capturedItems = uniqueCaptured,
            recordedPostponements = uniquePostponements,
            openThreads = openThreads,
            createdEdgesCount = totalEdges
        )
    }
}
