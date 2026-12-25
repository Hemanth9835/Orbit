package com.praxis.orbit.security

import com.praxis.orbit.data.TaskDatabase
import com.praxis.orbit.data.TrustOrigin
import com.praxis.orbit.data.brain.BrainCommitment
import com.praxis.orbit.data.brain.BrainCommitmentKind
import com.praxis.orbit.data.brain.BrainDao
import com.praxis.orbit.data.brain.BrainDecision
import com.praxis.orbit.data.brain.BrainEdge
import com.praxis.orbit.data.brain.BrainEmbedding
import com.praxis.orbit.data.brain.BrainEntity
import com.praxis.orbit.data.brain.BrainEntityType
import com.praxis.orbit.data.brain.BrainRhythm
import com.praxis.orbit.data.brain.BrainRhythmCategory
import com.praxis.orbit.data.brain.BrainSensitivity
import com.praxis.orbit.data.brain.BrainSession
import com.praxis.orbit.data.brain.BrainSessionChannel
import com.praxis.orbit.data.brain.BrainSessionTurn
import com.praxis.orbit.memory.LocalSemanticEmbedder
import com.praxis.orbit.repository.BrainRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class BackupRestoreReport(
    val schemaVersion: Int,
    val restoredEntities: Int,
    val restoredEdges: Int,
    val restoredSessions: Int,
    val restoredTurns: Int,
    val restoredCommitments: Int,
    val restoredDecisions: Int,
    val restoredRhythms: Int
) {
    val totalRestoredItems: Int
        get() = restoredEntities + restoredEdges + restoredSessions + restoredTurns +
            restoredCommitments + restoredDecisions + restoredRhythms
}

/**
 * Brain v9 Full-Vault Recoverable Backup & Restore Service (`ORBIT_BACKUP_V3`, schema v9).
 * Exports & restores 100% of all 9 Brain v9 tables (rebuilding INT8 embeddings & FTS4 on restore)
 * AND transparently upgrades legacy v4–v8 `.orbitbackup` archives into Brain v9!
 */
class VaultBackupService(private val brainDao: BrainDao) {

    companion object {
        const val BACKUP_SCHEMA_VERSION = 9

        fun fromDatabase(db: TaskDatabase): VaultBackupService = VaultBackupService(db.brainDao())
    }

    suspend fun exportEncryptedBackup(passphrase: String): String {
        val plainJson = exportFullVaultJson()
        return EncryptedBackupManager.encryptBackupPayloadAsync(plainJson, passphrase)
    }

    suspend fun restoreFromEncryptedBackup(
        encryptedBundle: String,
        passphrase: String
    ): BackupRestoreReport {
        val plainJson = EncryptedBackupManager.decryptBackupPayloadAsync(encryptedBundle, passphrase)
        return restoreFromPlainJson(plainJson)
    }

    suspend fun exportFullVaultJson(): String = withContext(Dispatchers.IO) {
        val entities = brainDao.getAllEntitiesForBackup()
        val edges = brainDao.getAllEdgesForBackup()
        val sessions = brainDao.getAllSessionsForBackup()
        val turns = brainDao.getAllTurnsForBackup()
        val commitments = brainDao.getAllCommitments()
        val decisions = brainDao.getAllDecisionsForBackup()
        val rhythms = brainDao.getAllRhythms()

        val root = JSONObject()
        root.put("schemaVersion", BACKUP_SCHEMA_VERSION)
        root.put("exportedAtEpochMs", System.currentTimeMillis())

        root.put("brainEntities", JSONArray().apply {
            entities.forEach { e ->
                put(JSONObject().apply {
                    put("id", e.id)
                    put("type", e.type)
                    put("title", e.title)
                    put("normalizedTitle", e.normalizedTitle)
                    put("summary", e.summary)
                    put("attributesJson", e.attributesJson)
                    put("emotionalValence", e.emotionalValence.toDouble())
                    put("importance", e.importance.toDouble())
                    put("sensitivity", e.sensitivity)
                    put("trustOrigin", e.trustOrigin)
                    put("lastAccessedAt", e.lastAccessedAt)
                    put("createdAt", e.createdAt)
                    put("updatedAt", e.updatedAt)
                    put("deletedAt", e.deletedAt)
                })
            }
        })

        root.put("brainEdges", JSONArray().apply {
            edges.forEach { edge ->
                put(JSONObject().apply {
                    put("id", edge.id)
                    put("sourceId", edge.sourceId)
                    put("targetId", edge.targetId)
                    put("relation", edge.relation)
                    put("weight", edge.weight.toDouble())
                    put("emotionalValence", edge.emotionalValence.toDouble())
                    put("evidenceCount", edge.evidenceCount)
                    put("lastReinforcedAt", edge.lastReinforcedAt)
                    put("createdAt", edge.createdAt)
                })
            }
        })

        root.put("sessions", JSONArray().apply {
            sessions.forEach { s ->
                put(JSONObject().apply {
                    put("id", s.id)
                    put("channel", s.channel)
                    put("title", s.title)
                    put("summaryText", s.summaryText)
                    put("startMood", s.startMood)
                    put("endMood", s.endMood)
                    put("emotionalIntensity", s.emotionalIntensity.toDouble())
                    put("linkedEntityIdsJson", s.linkedEntityIdsJson)
                    put("openThreadsJson", s.openThreadsJson)
                    put("startedAt", s.startedAt)
                    put("endedAt", s.endedAt)
                })
            }
        })

        root.put("sessionTurns", JSONArray().apply {
            turns.forEach { t ->
                put(JSONObject().apply {
                    put("sessionId", t.sessionId)
                    put("role", t.role)
                    put("content", t.content)
                    put("detectedMood", t.detectedMood)
                    put("intent", t.intent)
                    put("timestamp", t.timestamp)
                })
            }
        })

        root.put("commitments", JSONArray().apply {
            commitments.forEach { c ->
                put(JSONObject().apply {
                    put("entityId", c.entityId)
                    put("sourceSessionId", c.sourceSessionId)
                    put("title", c.title)
                    put("normalizedTitle", c.normalizedTitle)
                    put("kind", c.kind)
                    put("dueDateIso", c.dueDateIso)
                    put("startTime", c.startTime)
                    put("durationMinutes", c.durationMinutes)
                    put("status", c.status)
                    put("postponeCount", c.postponeCount)
                    put("lastPostponeReason", c.lastPostponeReason)
                    put("calendarEventId", c.calendarEventId)
                    put("conflictStatus", c.conflictStatus)
                    put("createdAt", c.createdAt)
                    put("updatedAt", c.updatedAt)
                })
            }
        })

        root.put("decisions", JSONArray().apply {
            decisions.forEach { d ->
                put(JSONObject().apply {
                    put("entityId", d.entityId)
                    put("sourceSessionId", d.sourceSessionId)
                    put("topic", d.topic)
                    put("optionsSummary", d.optionsSummary)
                    put("criticAngle", d.criticAngle)
                    put("coachAngle", d.coachAngle)
                    put("emotionalState", d.emotionalState)
                    put("chosenOption", d.chosenOption)
                    put("followUpDateIso", d.followUpDateIso)
                    put("outcomeReflection", d.outcomeReflection)
                    put("status", d.status)
                    put("createdAt", d.createdAt)
                    put("updatedAt", d.updatedAt)
                })
            }
        })

        root.put("userRhythms", JSONArray().apply {
            rhythms.forEach { r ->
                put(JSONObject().apply {
                    put("key", r.key)
                    put("category", r.category)
                    put("valueText", r.valueText)
                    put("numericHour", r.numericHour)
                    put("confidence", r.confidence.toDouble())
                    put("sampleCount", r.sampleCount)
                    put("updatedAt", r.updatedAt)
                })
            }
        })

        root.toString()
    }

    suspend fun restoreFromPlainJson(plainJson: String): BackupRestoreReport = withContext(Dispatchers.IO) {
        val root = JSONObject(plainJson)
        val schemaVersion = root.optInt("schemaVersion", 0)
        require(schemaVersion in 4..BACKUP_SCHEMA_VERSION) {
            "Unsupported Orbit backup schema version: $schemaVersion"
        }

        val now = System.currentTimeMillis()
        val entitiesToInsert = mutableListOf<BrainEntity>()
        val edgesToInsert = mutableListOf<BrainEdge>()
        val sessionsToInsert = mutableListOf<BrainSession>()
        val turnsToInsert = mutableListOf<BrainSessionTurn>()
        val commitmentsToInsert = mutableListOf<BrainCommitment>()
        val decisionsToInsert = mutableListOf<BrainDecision>()
        val rhythmsToInsert = mutableListOf<BrainRhythm>()

        // --- Native Brain v9 arrays ---
        root.optJSONArray("brainEntities")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val id = obj.optString("id", "").trim().ifBlank { UUID.randomUUID().toString() }
                val title = obj.optString("title", "Untitled")
                entitiesToInsert += BrainEntity(
                    id = id,
                    type = obj.optString("type", BrainEntityType.FACT),
                    title = title,
                    normalizedTitle = obj.optString("normalizedTitle", BrainRepository.normalizeKey(title)),
                    summary = obj.optString("summary", ""),
                    attributesJson = obj.optString("attributesJson", "{}"),
                    emotionalValence = obj.optDouble("emotionalValence", 0.0).toFloat(),
                    importance = obj.optDouble("importance", 0.5).toFloat(),
                    sensitivity = obj.optString("sensitivity", BrainSensitivity.PRIVATE),
                    trustOrigin = obj.optString("trustOrigin", TrustOrigin.USER_DIRECT),
                    lastAccessedAt = obj.optLong("lastAccessedAt", now),
                    createdAt = obj.optLong("createdAt", now),
                    updatedAt = obj.optLong("updatedAt", now),
                    deletedAt = obj.optNullableLong("deletedAt")
                )
            }
        }

        // --- Backward-compatible restore for v4–v8 backups ---
        root.optJSONArray("lifeGraphNodes")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val id = obj.optString("id", "").trim().ifBlank { UUID.randomUUID().toString() }
                val title = obj.optString("title", "Untitled")
                entitiesToInsert += BrainEntity(
                    id = id,
                    type = obj.optString("type", BrainEntityType.FACT),
                    title = title,
                    normalizedTitle = obj.optString("normalizedTitle", BrainRepository.normalizeKey(title)),
                    summary = obj.optString("summary", ""),
                    attributesJson = obj.optString("metadataJson", "{}"),
                    emotionalValence = 0.0f,
                    importance = obj.optDouble("importanceScore", 0.5).toFloat(),
                    sensitivity = obj.optString("sensitivity", BrainSensitivity.PRIVATE),
                    trustOrigin = obj.optString("trustOrigin", TrustOrigin.USER_DIRECT),
                    lastAccessedAt = obj.optLong("updatedAtEpochMs", now),
                    createdAt = obj.optLong("createdAtEpochMs", now),
                    updatedAt = obj.optLong("updatedAtEpochMs", now),
                    deletedAt = obj.optNullableLong("deletedAtEpochMs")
                )
            }
        }
        root.optJSONArray("memories")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                if (obj.optString("category") == "financial") continue
                val subject = obj.optString("subject", "General")
                val isSecret = obj.optString("sensitivityTier") == "SECRET"
                entitiesToInsert += BrainEntity(
                    id = UUID.randomUUID().toString(),
                    type = if (isSecret) BrainEntityType.SECRET else BrainEntityType.FACT,
                    title = subject,
                    normalizedTitle = BrainRepository.normalizeKey(subject),
                    summary = obj.optString("content", ""),
                    sensitivity = if (isSecret) BrainSensitivity.SECRET else BrainSensitivity.PRIVATE,
                    trustOrigin = obj.optString("trustOrigin", TrustOrigin.USER_DIRECT),
                    lastAccessedAt = obj.optLong("createdAtEpochMs", now),
                    createdAt = obj.optLong("createdAtEpochMs", now),
                    updatedAt = obj.optLong("createdAtEpochMs", now),
                    deletedAt = if (obj.optBoolean("isDeleted", false)) now else null
                )
            }
        }
        root.optJSONArray("people")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val fullName = obj.optString("fullName", "").trim()
                if (fullName.isBlank()) continue
                val attrs = JSONObject().apply {
                    put("relationshipTag", obj.optString("relationshipTag", "friend"))
                    put("birthdayMmDd", obj.optString("birthdayMmDd", ""))
                    put("lastContactedEpochMs", obj.optLong("lastContactedEpochMs", 0L))
                    put("checkInCadenceDays", obj.optInt("checkInCadenceDays", 90))
                }
                entitiesToInsert += BrainEntity(
                    id = UUID.randomUUID().toString(),
                    type = BrainEntityType.PERSON,
                    title = fullName,
                    normalizedTitle = BrainRepository.normalizeKey(fullName),
                    summary = obj.optString("notes", ""),
                    attributesJson = attrs.toString(),
                    importance = 0.75f,
                    lastAccessedAt = obj.optLong("updatedAtEpochMs", now),
                    createdAt = obj.optLong("updatedAtEpochMs", now),
                    updatedAt = obj.optLong("updatedAtEpochMs", now)
                )
            }
        }

        if (entitiesToInsert.isNotEmpty()) {
            brainDao.insertEntitiesIgnore(entitiesToInsert)
            // Rebuild INT8 semantic embeddings for restored non-secret entities
            for (e in entitiesToInsert) {
                if (e.deletedAt == null && e.sensitivity != BrainSensitivity.SECRET) {
                    val emb = LocalSemanticEmbedder.embed("${e.title} ${e.summary}")
                    brainDao.upsertEmbedding(
                        BrainEmbedding(
                            entityId = e.id,
                            vectorInt8 = emb.vectorInt8,
                            normScale = emb.normScale,
                            modelVersion = emb.modelVersion,
                            updatedAt = now
                        )
                    )
                }
            }
        }

        val validEntityIds = brainDao.getAllEntitiesForBackup().map { it.id }.toSet()

        root.optJSONArray("brainEdges")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val src = obj.optString("sourceId", "")
                val dst = obj.optString("targetId", "")
                if (src in validEntityIds && dst in validEntityIds) {
                    edgesToInsert += BrainEdge(
                        id = obj.optString("id", UUID.randomUUID().toString()),
                        sourceId = src,
                        targetId = dst,
                        relation = obj.optString("relation", "MENTIONS"),
                        weight = obj.optDouble("weight", 0.5).toFloat(),
                        emotionalValence = obj.optDouble("emotionalValence", 0.0).toFloat(),
                        evidenceCount = obj.optInt("evidenceCount", 1),
                        lastReinforcedAt = obj.optLong("lastReinforcedAt", now),
                        createdAt = obj.optLong("createdAt", now)
                    )
                }
            }
        }
        root.optJSONArray("lifeGraphEdges")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val src = obj.optString("sourceId", "")
                val dst = obj.optString("targetId", "")
                if (src in validEntityIds && dst in validEntityIds) {
                    edgesToInsert += BrainEdge(
                        id = obj.optString("id", UUID.randomUUID().toString()),
                        sourceId = src,
                        targetId = dst,
                        relation = obj.optString("relation", "MENTIONS"),
                        weight = obj.optDouble("weight", 0.5).toFloat(),
                        emotionalValence = 0.0f,
                        evidenceCount = 1,
                        lastReinforcedAt = obj.optLong("createdAtEpochMs", now),
                        createdAt = obj.optLong("createdAtEpochMs", now)
                    )
                }
            }
        }
        if (edgesToInsert.isNotEmpty()) {
            brainDao.insertEdgesIgnore(edgesToInsert)
        }

        root.optJSONArray("sessions")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                sessionsToInsert += BrainSession(
                    id = obj.optString("id", UUID.randomUUID().toString()),
                    channel = obj.optString("channel", BrainSessionChannel.CHAT),
                    title = obj.optString("title", "Orbit Session"),
                    summaryText = obj.optString("summaryText", ""),
                    startMood = obj.optString("startMood", "NEUTRAL"),
                    endMood = obj.optString("endMood", "NEUTRAL"),
                    emotionalIntensity = obj.optDouble("emotionalIntensity", 0.0).toFloat(),
                    linkedEntityIdsJson = obj.optString("linkedEntityIdsJson", "[]"),
                    openThreadsJson = obj.optString("openThreadsJson", "[]"),
                    startedAt = obj.optLong("startedAt", now),
                    endedAt = obj.optLong("endedAt", now)
                )
            }
        }
        if (sessionsToInsert.isNotEmpty()) {
            brainDao.insertSessionsIgnore(sessionsToInsert)
        }

        val validSessionIds = brainDao.getAllSessionsForBackup().map { it.id }.toSet()

        root.optJSONArray("sessionTurns")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val sid = obj.optString("sessionId", "")
                if (sid in validSessionIds) {
                    turnsToInsert += BrainSessionTurn(
                        sessionId = sid,
                        role = obj.optString("role", "user"),
                        content = obj.optString("content", ""),
                        detectedMood = obj.optString("detectedMood", "NEUTRAL"),
                        intent = obj.optNullableString("intent"),
                        timestamp = obj.optLong("timestamp", now)
                    )
                }
            }
        }
        if (turnsToInsert.isNotEmpty()) {
            brainDao.insertTurnsIgnore(turnsToInsert)
        }

        root.optJSONArray("commitments")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val title = obj.optString("title", "Commitment")
                val eId = obj.optNullableString("entityId")?.takeIf { it in validEntityIds }
                val sId = obj.optNullableString("sourceSessionId")?.takeIf { it in validSessionIds }
                commitmentsToInsert += BrainCommitment(
                    entityId = eId,
                    sourceSessionId = sId,
                    title = title,
                    normalizedTitle = obj.optString("normalizedTitle", BrainRepository.normalizeKey(title)),
                    kind = obj.optString("kind", BrainCommitmentKind.REMINDER),
                    dueDateIso = obj.optNullableString("dueDateIso"),
                    startTime = obj.optNullableString("startTime"),
                    durationMinutes = obj.optNullableInt("durationMinutes"),
                    status = obj.optString("status", "PENDING"),
                    postponeCount = obj.optInt("postponeCount", 0),
                    lastPostponeReason = obj.optString("lastPostponeReason", ""),
                    calendarEventId = obj.optNullableString("calendarEventId"),
                    conflictStatus = obj.optString("conflictStatus", "NONE"),
                    createdAt = obj.optLong("createdAt", now),
                    updatedAt = obj.optLong("updatedAt", now)
                )
            }
        }
        root.optJSONArray("tasks")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val title = obj.optString("title", "Task")
                commitmentsToInsert += BrainCommitment(
                    title = title,
                    normalizedTitle = BrainRepository.normalizeKey(title),
                    kind = when (obj.optString("actionType")) {
                        "ALARM" -> BrainCommitmentKind.ALARM
                        "CALENDAR_EVENT" -> BrainCommitmentKind.CALENDAR
                        else -> BrainCommitmentKind.REMINDER
                    },
                    dueDateIso = obj.optNullableString("dateIso"),
                    startTime = obj.optNullableString("startTime"),
                    durationMinutes = obj.optNullableInt("durationMinutes"),
                    status = obj.optString("status", "PENDING"),
                    conflictStatus = obj.optString("conflictStatus", "NONE"),
                    createdAt = obj.optLong("createdAtEpochMs", now),
                    updatedAt = obj.optLong("createdAtEpochMs", now)
                )
            }
        }
        if (commitmentsToInsert.isNotEmpty()) {
            brainDao.insertCommitmentsIgnore(commitmentsToInsert)
        }

        root.optJSONArray("decisions")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val eId = obj.optNullableString("entityId")?.takeIf { it in validEntityIds }
                val sId = obj.optNullableString("sourceSessionId")?.takeIf { it in validSessionIds }
                decisionsToInsert += BrainDecision(
                    entityId = eId,
                    sourceSessionId = sId,
                    topic = obj.optString("topic", "Decision"),
                    optionsSummary = obj.optString("optionsSummary", ""),
                    criticAngle = obj.optString("criticAngle", ""),
                    coachAngle = obj.optString("coachAngle", ""),
                    emotionalState = obj.optString("emotionalState", "NEUTRAL"),
                    chosenOption = obj.optNullableString("chosenOption"),
                    followUpDateIso = obj.optNullableString("followUpDateIso"),
                    outcomeReflection = obj.optString("outcomeReflection", ""),
                    status = obj.optString("status", "OPEN"),
                    createdAt = obj.optLong("createdAt", now),
                    updatedAt = obj.optLong("updatedAt", now)
                )
            }
        }
        if (decisionsToInsert.isNotEmpty()) {
            brainDao.insertDecisionsIgnore(decisionsToInsert)
        }

        root.optJSONArray("userRhythms")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val key = obj.optString("key", "").trim()
                if (key.isNotBlank()) {
                    rhythmsToInsert += BrainRhythm(
                        key = key,
                        category = obj.optString("category", BrainRhythmCategory.PERSONA_STYLE),
                        valueText = obj.optString("valueText", ""),
                        numericHour = obj.optInt("numericHour", -1),
                        confidence = obj.optDouble("confidence", 0.5).toFloat(),
                        sampleCount = obj.optInt("sampleCount", 1),
                        updatedAt = obj.optLong("updatedAt", now)
                    )
                }
            }
        }
        root.optJSONArray("personaTraits")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val key = obj.optString("traitKey", "").trim()
                if (key.isNotBlank()) {
                    rhythmsToInsert += BrainRhythm(
                        key = key,
                        category = BrainRhythmCategory.PERSONA_STYLE,
                        valueText = obj.optString("traitValue", ""),
                        numericHour = -1,
                        confidence = obj.optDouble("confidence", 0.5).toFloat(),
                        sampleCount = obj.optInt("evidenceCount", 1),
                        updatedAt = obj.optLong("updatedAtEpochMs", now)
                    )
                }
            }
        }
        if (rhythmsToInsert.isNotEmpty()) {
            brainDao.insertRhythmsIgnore(rhythmsToInsert)
        }

        BackupRestoreReport(
            schemaVersion = schemaVersion,
            restoredEntities = entitiesToInsert.size,
            restoredEdges = edgesToInsert.size,
            restoredSessions = sessionsToInsert.size,
            restoredTurns = turnsToInsert.size,
            restoredCommitments = commitmentsToInsert.size,
            restoredDecisions = decisionsToInsert.size,
            restoredRhythms = rhythmsToInsert.size
        )
    }

    private fun JSONObject.optNullableString(key: String): String? =
        if (isNull(key) || !has(key)) null else optString(key).takeIf { it.isNotBlank() }

    private fun JSONObject.optNullableLong(key: String): Long? =
        if (isNull(key) || !has(key)) null else optLong(key)

    private fun JSONObject.optNullableInt(key: String): Int? =
        if (isNull(key) || !has(key)) null else optInt(key)
}
