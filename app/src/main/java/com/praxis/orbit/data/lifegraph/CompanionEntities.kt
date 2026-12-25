package com.praxis.orbit.data.lifegraph

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Tracks commitments, goals, or promises the user keeps deferring or postponing
 * so Orbit can gently challenge avoidance patterns during companion calls.
 */
@Entity(
    tableName = "commitment_postponements",
    indices = [
        Index(value = ["normalizedTitle"]),
        Index(value = ["isResolved", "postponeCount"])
    ]
)
data class CommitmentPostponementEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val nodeId: String? = null,
    val title: String,
    val normalizedTitle: String,
    val postponeCount: Int = 1,
    val lastReason: String = "",
    val firstCreatedAtEpochMs: Long,
    val lastDeferredAtEpochMs: Long,
    val isResolved: Boolean = false
)

/**
 * Logs consequential life/career/study choices, simulated Critic vs. Coach trade-offs,
 * and scheduled follow-up check-ins so Orbit learns how decisions turned out.
 */
@Entity(
    tableName = "decision_journal",
    indices = [
        Index(value = ["status", "followUpDateIso"])
    ]
)
data class DecisionJournalEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val topic: String,
    val optionsSummary: String,
    val criticPerspective: String,
    val coachPerspective: String,
    val chosenOption: String? = null,
    val followUpDateIso: String? = null,
    val outcomeNotes: String = "",
    val status: String = "OPEN", // "OPEN", "DECIDED", "REVIEWED"
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long
)

/**
 * Learned everyday routine anchors (wake window, sleep window, peak focus hour, preferred call hour)
 * updated incrementally from real user activity instead of noisy 24h polling.
 */
@Entity(
    tableName = "routine_baselines",
    indices = [
        Index(value = ["slotKey"], unique = true)
    ]
)
data class RoutineBaselineEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val slotKey: String, // "wake_hour", "sleep_hour", "peak_focus_hour", "morning_checkin_hour"
    val hourValue: Int,
    val confidence: Float = 0.5f,
    val sampleCount: Int = 1,
    val updatedAtEpochMs: Long
)

/**
 * Compact narrative memory of each Orbit call, chat session, or overnight counterfactual replay.
 * Powers "remembers what you discussed last night" continuity inside the ~300-token Life Dossier.
 */
@Entity(
    tableName = "episodic_summaries",
    indices = [
        Index(value = ["sourceType", "createdAtEpochMs"])
    ]
)
data class EpisodicSummaryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val sessionId: String,
    val sourceType: String, // "CALL", "CHAT", "NIGHT_REPLAY"
    val summaryText: String,
    val detectedMood: String = "NEUTRAL", // "CALM", "STRESSED", "TIRED", "LOW", "EXCITED", "GRATEFUL", "NEUTRAL"
    val keyTopicsCsv: String = "",
    val openThreadsCsv: String = "",
    val createdAtEpochMs: Long
)
