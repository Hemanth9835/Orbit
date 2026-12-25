package com.praxis.orbit.data.brain

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey
import com.praxis.orbit.data.TrustOrigin

object BrainEntityType {
    const val PERSON = "PERSON"
    const val GOAL = "GOAL"
    const val PROJECT = "PROJECT"
    const val HABIT = "HABIT"
    const val PLACE = "PLACE"
    const val PREFERENCE = "PREFERENCE"
    const val DOCUMENT = "DOCUMENT"
    const val FACT = "FACT"
    const val SECRET = "SECRET"
}

object BrainSensitivity {
    const val PUBLIC = "PUBLIC"
    const val PRIVATE = "PRIVATE"
    const val SECRET = "SECRET"
}

object BrainEdgeRelation {
    const val INVOLVES = "INVOLVES"
    const val SUPPORTS_GOAL = "SUPPORTS_GOAL"
    const val BLOCKS_GOAL = "BLOCKS_GOAL"
    const val MENTOR_OF = "MENTOR_OF"
    const val POSTPONED_BECAUSE = "POSTPONED_BECAUSE"
    const val CALMS = "CALMS"
    const val STRESSES = "STRESSES"
    const val PROMISED_TO = "PROMISED_TO"
    const val MENTIONS = "MENTIONS"
}

object BrainSessionChannel {
    const val CALL = "CALL"
    const val CHAT = "CHAT"
    const val NIGHT_REPLAY = "NIGHT_REPLAY"
}

object BrainCommitmentKind {
    const val ALARM = "ALARM"
    const val CALENDAR = "CALENDAR"
    const val REMINDER = "REMINDER"
    const val PROMISE = "PROMISE"
    const val DEADLINE = "DEADLINE"
}

object BrainRhythmCategory {
    const val TIME_ANCHOR = "TIME_ANCHOR"
    const val EMOTION_PATTERN = "EMOTION_PATTERN"
    const val PERSONA_STYLE = "PERSONA_STYLE"
}

// ============================================================================
// TABLE 1: brain_entities — Unified Semantic & Emotional Life Graph Nodes
// ============================================================================
@Entity(
    tableName = "brain_entities",
    indices = [
        Index(value = ["type", "deletedAt", "updatedAt"]),
        Index(value = ["normalizedTitle", "type"]),
        Index(value = ["sensitivity", "deletedAt"])
    ]
)
data class BrainEntity(
    @PrimaryKey val id: String,
    val type: String,
    val title: String,
    val normalizedTitle: String,
    val summary: String,
    val attributesJson: String = "{}",
    val emotionalValence: Float = 0.0f, // -1.0 (stress/pain) to +1.0 (joy/calm)
    val importance: Float = 0.5f,       // 0.0 to 1.0 (pinned >= 0.9)
    val sensitivity: String = BrainSensitivity.PRIVATE,
    val trustOrigin: String = TrustOrigin.USER_DIRECT,
    val lastAccessedAt: Long,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long? = null         // Non-null = soft-deleted (1-tap Undo)
)

// ============================================================================
// TABLE 2: brain_entities_fts — FTS4 Full-Text Mirror Synced by Triggers
// ============================================================================
@Fts4(contentEntity = BrainEntity::class)
@Entity(tableName = "brain_entities_fts")
data class BrainEntityFts(
    val title: String,
    val summary: String,
    val type: String
)

// ============================================================================
// TABLE 3: brain_embeddings — 384-Dim Quantized INT8 Semantic Vectors
// ============================================================================
@Entity(
    tableName = "brain_embeddings",
    foreignKeys = [
        ForeignKey(
            entity = BrainEntity::class,
            parentColumns = ["id"],
            childColumns = ["entityId"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class BrainEmbedding(
    @PrimaryKey val entityId: String,
    val vectorInt8: ByteArray,
    val normScale: Float,
    val modelVersion: Int,
    val updatedAt: Long
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BrainEmbedding) return false
        return entityId == other.entityId &&
            vectorInt8.contentEquals(other.vectorInt8) &&
            normScale == other.normScale &&
            modelVersion == other.modelVersion &&
            updatedAt == other.updatedAt
    }

    override fun hashCode(): Int {
        var result = entityId.hashCode()
        result = 31 * result + vectorInt8.contentHashCode()
        result = 31 * result + normScale.hashCode()
        result = 31 * result + modelVersion
        result = 31 * result + updatedAt.hashCode()
        return result
    }
}

// ============================================================================
// TABLE 4: brain_edges — Auto-Linked, Weighted, Emotionally-Valenced Graph Edges
// ============================================================================
@Entity(
    tableName = "brain_edges",
    foreignKeys = [
        ForeignKey(
            entity = BrainEntity::class,
            parentColumns = ["id"],
            childColumns = ["sourceId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = BrainEntity::class,
            parentColumns = ["id"],
            childColumns = ["targetId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["sourceId", "relation"]),
        Index(value = ["targetId", "relation"]),
        Index(value = ["sourceId", "targetId", "relation"], unique = true)
    ]
)
data class BrainEdge(
    @PrimaryKey val id: String,
    val sourceId: String,
    val targetId: String,
    val relation: String,
    val weight: Float = 0.4f,
    val emotionalValence: Float = 0.0f,
    val evidenceCount: Int = 1,
    val lastReinforcedAt: Long,
    val createdAt: Long
)

// ============================================================================
// TABLE 5: sessions — Unified Episodic & Emotional Memory (Call + Chat + Replay)
// ============================================================================
@Entity(
    tableName = "sessions",
    indices = [
        Index(value = ["channel", "endedAt"])
    ]
)
data class BrainSession(
    @PrimaryKey val id: String,
    val channel: String, // CALL | CHAT | NIGHT_REPLAY
    val title: String,
    val summaryText: String = "",
    val startMood: String = "NEUTRAL",
    val endMood: String = "NEUTRAL",
    val emotionalIntensity: Float = 0.0f,
    val linkedEntityIdsJson: String = "[]",
    val openThreadsJson: String = "[]",
    val startedAt: Long,
    val endedAt: Long
)

// ============================================================================
// TABLE 6: session_turns — Bounded Unified Conversation Turns (Chat + Call)
// ============================================================================
@Entity(
    tableName = "session_turns",
    foreignKeys = [
        ForeignKey(
            entity = BrainSession::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["sessionId", "timestamp"])
    ]
)
data class BrainSessionTurn(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val sessionId: String,
    val role: String, // user | assistant
    val content: String,
    val detectedMood: String = "NEUTRAL",
    val intent: String? = null,
    val timestamp: Long
)

// ============================================================================
// TABLE 7: commitments — Unified Tasks, Alarms, Reminders, Promises & Postponements
// ============================================================================
@Entity(
    tableName = "commitments",
    foreignKeys = [
        ForeignKey(
            entity = BrainEntity::class,
            parentColumns = ["id"],
            childColumns = ["entityId"],
            onDelete = ForeignKey.SET_NULL
        ),
        ForeignKey(
            entity = BrainSession::class,
            parentColumns = ["id"],
            childColumns = ["sourceSessionId"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [
        Index(value = ["dueDateIso", "status"]),
        Index(value = ["normalizedTitle"]),
        Index(value = ["entityId"]),
        Index(value = ["sourceSessionId"]),
        Index(value = ["status", "postponeCount"])
    ]
)
data class BrainCommitment(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val entityId: String? = null,
    val sourceSessionId: String? = null,
    val title: String,
    val normalizedTitle: String,
    val kind: String = BrainCommitmentKind.REMINDER,
    val dueDateIso: String? = null,
    val startTime: String? = null,
    val durationMinutes: Int? = null,
    val status: String = "PENDING", // PENDING | EXECUTED | POSTPONED | COMPLETED | DROPPED
    val postponeCount: Int = 0,
    val lastPostponeReason: String = "",
    val calendarEventId: String? = null,
    val conflictStatus: String = "NONE",
    val createdAt: Long,
    val updatedAt: Long
)

// ============================================================================
// TABLE 8: decisions — Consequential Trade-Offs, Devil's Advocate & Outcomes
// ============================================================================
@Entity(
    tableName = "decisions",
    foreignKeys = [
        ForeignKey(
            entity = BrainEntity::class,
            parentColumns = ["id"],
            childColumns = ["entityId"],
            onDelete = ForeignKey.SET_NULL
        ),
        ForeignKey(
            entity = BrainSession::class,
            parentColumns = ["id"],
            childColumns = ["sourceSessionId"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [
        Index(value = ["status", "followUpDateIso"]),
        Index(value = ["entityId"]),
        Index(value = ["sourceSessionId"])
    ]
)
data class BrainDecision(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val entityId: String? = null,
    val sourceSessionId: String? = null,
    val topic: String,
    val optionsSummary: String,
    val criticAngle: String,
    val coachAngle: String,
    val emotionalState: String = "NEUTRAL",
    val chosenOption: String? = null,
    val followUpDateIso: String? = null,
    val outcomeReflection: String = "",
    val status: String = "OPEN", // OPEN | DECIDED | REVIEWED
    val createdAt: Long,
    val updatedAt: Long
)

// ============================================================================
// TABLE 9: user_rhythms — Unified Behavioral & Emotional Fingerprint
// ============================================================================
@Entity(
    tableName = "user_rhythms",
    indices = [
        Index(value = ["category", "confidence"])
    ]
)
data class BrainRhythm(
    @PrimaryKey val key: String,
    val category: String, // TIME_ANCHOR | EMOTION_PATTERN | PERSONA_STYLE
    val valueText: String,
    val numericHour: Int = -1,
    val confidence: Float = 0.5f,
    val sampleCount: Int = 1,
    val updatedAt: Long
)
