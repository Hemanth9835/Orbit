package com.praxis.orbit.data.lifegraph

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey
import com.praxis.orbit.data.TrustOrigin

object LifeGraphNodeType {
    const val PERSON = "PERSON"
    const val PLACE = "PLACE"
    const val GOAL = "GOAL"
    const val COMMITMENT = "COMMITMENT"
    const val HABIT = "HABIT"
    const val ROUTINE = "ROUTINE"
    const val DECISION = "DECISION"
    const val EXPENSE = "EXPENSE"
    const val BILL = "BILL"
    const val TASK = "TASK"
    const val NOTE = "NOTE"
    const val PREFERENCE = "PREFERENCE"
    const val SECRET = "SECRET"
    const val MEDIA_REF = "MEDIA_REF"
}

object LifeGraphSensitivity {
    const val PUBLIC = "PUBLIC"
    const val PRIVATE = "PRIVATE"
    const val FINANCIAL = "FINANCIAL"
    const val SECRET = "SECRET"
}

object LifeGraphRelation {
    const val DISCUSSED_WITH = "DISCUSSED_WITH"
    const val SUPPORTS_GOAL = "SUPPORTS_GOAL"
    const val BLOCKS_GOAL = "BLOCKS_GOAL"
    const val POSTPONED_FOR = "POSTPONED_FOR"
    const val PROMISED_TO = "PROMISED_TO"
    const val OWES = "OWES"
    const val PAID_TO = "PAID_TO"
    const val MET_WITH = "MET_WITH"
    const val GIFT_FOR = "GIFT_FOR"
    const val DUE_ON = "DUE_ON"
    const val REMINDER_FOR = "REMINDER_FOR"
    const val TAGGED_WITH = "TAGGED_WITH"
    const val MENTIONS = "MENTIONS"
    const val LOCATED_AT = "LOCATED_AT"
    const val BELONGS_TO = "BELONGS_TO"
}

object LifeGraphEventType {
    const val INTERACTION = "INTERACTION"
    const val PAYMENT = "PAYMENT"
    const val STATUS_CHANGE = "STATUS_CHANGE"
    const val REMINDER_FIRED = "REMINDER_FIRED"
}

@Entity(
    tableName = "lg_nodes",
    indices = [
        Index(value = ["type", "deletedAtEpochMs", "updatedAtEpochMs"]),
        Index(value = ["normalizedTitle", "type"]),
        Index(value = ["sensitivity", "deletedAtEpochMs"])
    ]
)
data class LifeGraphNodeEntity(
    @PrimaryKey val id: String,
    val type: String,
    val title: String,
    val normalizedTitle: String,
    val summary: String,
    val metadataJson: String = "{}",
    val sensitivity: String = LifeGraphSensitivity.PRIVATE,
    val trustOrigin: String = TrustOrigin.USER_DIRECT,
    val importanceScore: Float = 0.5f,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val deletedAtEpochMs: Long? = null
)

@Fts4(contentEntity = LifeGraphNodeEntity::class)
@Entity(tableName = "lg_nodes_fts")
data class LifeGraphNodeFtsEntity(
    val title: String,
    val summary: String,
    val type: String
)

@Entity(
    tableName = "lg_edges",
    foreignKeys = [
        ForeignKey(
            entity = LifeGraphNodeEntity::class,
            parentColumns = ["id"],
            childColumns = ["sourceId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = LifeGraphNodeEntity::class,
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
data class LifeGraphEdgeEntity(
    @PrimaryKey val id: String,
    val sourceId: String,
    val targetId: String,
    val relation: String,
    val weight: Float = 1.0f,
    val createdAtEpochMs: Long
)

@Entity(
    tableName = "lg_embeddings",
    foreignKeys = [
        ForeignKey(
            entity = LifeGraphNodeEntity::class,
            parentColumns = ["id"],
            childColumns = ["nodeId"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class LifeGraphEmbeddingEntity(
    @PrimaryKey val nodeId: String,
    val vectorInt8: ByteArray,
    val normScale: Float,
    val modelVersion: Int,
    val updatedAtEpochMs: Long
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LifeGraphEmbeddingEntity) return false
        return nodeId == other.nodeId &&
            vectorInt8.contentEquals(other.vectorInt8) &&
            normScale == other.normScale &&
            modelVersion == other.modelVersion &&
            updatedAtEpochMs == other.updatedAtEpochMs
    }

    override fun hashCode(): Int {
        var result = nodeId.hashCode()
        result = 31 * result + vectorInt8.contentHashCode()
        result = 31 * result + normScale.hashCode()
        result = 31 * result + modelVersion
        result = 31 * result + updatedAtEpochMs.hashCode()
        return result
    }
}

@Entity(
    tableName = "lg_events",
    foreignKeys = [
        ForeignKey(
            entity = LifeGraphNodeEntity::class,
            parentColumns = ["id"],
            childColumns = ["primaryNodeId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["primaryNodeId", "occurredAtEpochMs"])
    ]
)
data class LifeGraphEventEntity(
    @PrimaryKey val id: String,
    val primaryNodeId: String,
    val eventType: String,
    val payloadJson: String = "{}",
    val occurredAtEpochMs: Long
)
