package com.praxis.orbit.ingestion

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CallLog
import androidx.core.content.ContextCompat
import com.praxis.orbit.data.TrustOrigin
import com.praxis.orbit.data.brain.BrainDao
import com.praxis.orbit.data.brain.BrainEntity
import com.praxis.orbit.data.brain.BrainEntityType
import com.praxis.orbit.data.brain.BrainSensitivity
import com.praxis.orbit.repository.BrainRepository
import org.json.JSONObject

data class StaleContactNudge(
    val name: String,
    val daysSinceLastCall: Long,
    val missedCount: Int
)

/**
 * Stage 2 CallLog Analyzer (READ_CALL_LOG opt-in):
 * Updates inner-circle `PERSON` entities in Brain v9 with call frequency, missed calls,
 * last duration, and recency — and detects stale inner-circle contacts for warm nudges.
 */
object CallLogAnalyzer {

    private data class CallStats(
        val totalCalls: Int,
        val missedCalls: Int,
        val lastDateMs: Long,
        val lastDurationSec: Long,
        val lastType: Int
    )

    suspend fun syncRecentCalls(
        context: Context,
        brainDao: BrainDao,
        limit: Int = 80
    ): List<String> {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CALL_LOG
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) return emptyList()

        val freq = mutableMapOf<String, CallStats>()
        val projection = arrayOf(
            CallLog.Calls.CACHED_NAME,
            CallLog.Calls.DATE,
            CallLog.Calls.TYPE,
            CallLog.Calls.DURATION
        )
        runCatching {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                projection,
                null,
                null,
                "${CallLog.Calls.DATE} DESC"
            )?.use { cursor ->
                var count = 0
                val nameIdx = cursor.getColumnIndex(CallLog.Calls.CACHED_NAME)
                val dateIdx = cursor.getColumnIndex(CallLog.Calls.DATE)
                val typeIdx = cursor.getColumnIndex(CallLog.Calls.TYPE)
                val durIdx = cursor.getColumnIndex(CallLog.Calls.DURATION)
                while (cursor.moveToNext() && count < limit) {
                    count++
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx)?.trim().orEmpty() else ""
                    if (name.isBlank()) continue
                    val dateMs = if (dateIdx >= 0) cursor.getLong(dateIdx) else System.currentTimeMillis()
                    val callType = if (typeIdx >= 0) cursor.getInt(typeIdx) else CallLog.Calls.INCOMING_TYPE
                    val durationSec = if (durIdx >= 0) cursor.getLong(durIdx) else 0L
                    val isMissed = callType == CallLog.Calls.MISSED_TYPE
                    val prev = freq[name]
                    freq[name] = if (prev == null) {
                        CallStats(
                            totalCalls = 1,
                            missedCalls = if (isMissed) 1 else 0,
                            lastDateMs = dateMs,
                            lastDurationSec = durationSec,
                            lastType = callType
                        )
                    } else {
                        val newer = dateMs > prev.lastDateMs
                        CallStats(
                            totalCalls = prev.totalCalls + 1,
                            missedCalls = prev.missedCalls + if (isMissed) 1 else 0,
                            lastDateMs = maxOf(prev.lastDateMs, dateMs),
                            lastDurationSec = if (newer) durationSec else prev.lastDurationSec,
                            lastType = if (newer) callType else prev.lastType
                        )
                    }
                }
            }
        }

        val repo = BrainRepository(brainDao)
        val topContacts = freq.entries.sortedByDescending { it.value.totalCalls }.take(8)
        for ((name, stats) in topContacts) {
            val attrs = JSONObject().apply {
                put("relationshipTag", "inner_circle")
                put("callCount", stats.totalCalls)
                put("missedCount", stats.missedCalls)
                put("lastContactedMs", stats.lastDateMs)
                put("lastDurationSec", stats.lastDurationSec)
                put("lastCallType", callTypeLabel(stats.lastType))
            }.toString()
            val summary = buildString {
                append("Inner circle (${stats.totalCalls} recent calls")
                if (stats.missedCalls > 0) append(", ${stats.missedCalls} missed")
                if (stats.lastDurationSec > 0) append(", last ${stats.lastDurationSec}s")
                append(")")
            }
            repo.upsertEntityWithEmbedding(
                type = BrainEntityType.PERSON,
                title = name,
                summary = summary,
                attributesJson = attrs,
                importance = (0.65f + (stats.totalCalls * 0.04f)).coerceAtMost(0.95f),
                sensitivity = BrainSensitivity.PRIVATE,
                trustOrigin = TrustOrigin.USER_DIRECT,
                now = stats.lastDateMs
            )
        }
        return topContacts.map { it.key }
    }

    /**
     * Reconciles contact-synced `PERSON` nodes against the live phonebook:
     * invalidates hotword/phonetic cache and soft-deletes synced inner-circle entries
     * whose contact was removed from Contacts (never touches user-spoken promises/notes).
     */
    suspend fun reconcileDeletedContacts(
        context: Context,
        brainDao: BrainDao
    ): Int {
        val hasContacts = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasContacts) return 0

        com.praxis.orbit.execution.InnerCircleContactCorrector.invalidateCache()
        val liveContacts = com.praxis.orbit.execution.InnerCircleContactCorrector.loadPhoneContactsCached(context)
        if (liveContacts.isEmpty()) return 0

        val liveNames = liveContacts.map { it.displayName.trim().lowercase(java.util.Locale.ROOT) }.toSet()
        val people = runCatching { brainDao.getEntitiesByType(BrainEntityType.PERSON) }.getOrDefault(emptyList())
        val toSoftDelete = findDeletedSyncedContactIds(people, liveNames)
        for (id in toSoftDelete) {
            brainDao.softDeleteEntity(id)
        }
        return toSoftDelete.size
    }

    internal fun findDeletedSyncedContactIds(
        people: List<BrainEntity>,
        liveContactNamesLower: Set<String>
    ): List<String> {
        if (liveContactNamesLower.isEmpty()) return emptyList()
        return people.mapNotNull { p ->
            val attrs = runCatching { JSONObject(p.attributesJson) }.getOrNull() ?: return@mapNotNull null
            val isCallSynced = attrs.optString("relationshipTag", "") == "inner_circle" && attrs.has("callCount")
            if (isCallSynced && p.normalizedTitle !in liveContactNamesLower) p.id else null
        }
    }

    suspend fun findStaleInnerCircleContacts(
        brainDao: BrainDao,
        staleAfterDays: Long = 14L,
        nowMs: Long = System.currentTimeMillis()
    ): List<StaleContactNudge> {
        val people = runCatching { brainDao.getEntitiesByType(BrainEntityType.PERSON) }.getOrDefault(emptyList())
        return detectStaleFromEntities(people, staleAfterDays, nowMs)
    }

    internal fun detectStaleFromEntities(
        people: List<BrainEntity>,
        staleAfterDays: Long = 14L,
        nowMs: Long = System.currentTimeMillis()
    ): List<StaleContactNudge> {
        val dayMs = 86_400_000L
        return people.mapNotNull { p ->
            val attrs = runCatching { JSONObject(p.attributesJson) }.getOrNull() ?: return@mapNotNull null
            val tag = attrs.optString("relationshipTag", "")
            val callCount = attrs.optInt("callCount", 0)
            val lastMs = attrs.optLong("lastContactedMs", 0L)
            val missed = attrs.optInt("missedCount", 0)
            if ((tag == "inner_circle" || callCount >= 2) && lastMs > 0L) {
                val days = ((nowMs - lastMs) / dayMs).coerceAtLeast(0L)
                if (days >= staleAfterDays) {
                    StaleContactNudge(name = p.title, daysSinceLastCall = days, missedCount = missed)
                } else null
            } else null
        }.sortedByDescending { it.daysSinceLastCall }
    }

    private fun callTypeLabel(type: Int): String = when (type) {
        CallLog.Calls.INCOMING_TYPE -> "incoming"
        CallLog.Calls.OUTGOING_TYPE -> "outgoing"
        CallLog.Calls.MISSED_TYPE -> "missed"
        else -> "other"
    }
}
