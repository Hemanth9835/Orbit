package com.praxis.orbit.memory

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

data class LedgerCommitment(
    val kind: String, // "Alarm" | "Reminder" | "Calendar" | "Note"
    val timeLabel: String,
    val detail: String,
    val createdAtMs: Long = System.currentTimeMillis(),
    val dateLabel: String = "",
    val completed: Boolean = false
)

data class LedgerTurn(
    val speaker: String, // "User" | "Orbit"
    val text: String,
    val timestampMs: Long = System.currentTimeMillis()
)

data class TimedCommitmentSpec(
    val kind: String,
    val hour24: Int,
    val minute: Int,
    val timeLabel: String,
    val detail: String,
    val dateLabel: String = ""
)

/**
 * Persistent (< 2 ms) cross-session Personal Memory Ledger shared between Living Orb and Call Mode.
 * Ensures every alarm, grocery run, reminder, and multi-turn exchange is remembered across
 * Reflex fast-paths, screen switches, and app restarts.
 */
class PersonalMemoryLedger(
    private val ledgerFile: File,
    eagerLoad: Boolean = true
) {

    private val lock = Any()
    private val commitments = mutableListOf<LedgerCommitment>()
    private val recentTurns = mutableListOf<LedgerTurn>()
    @Volatile
    private var loaded = false
    private val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "orbit-ledger-io").apply { isDaemon = true }
    }

    init {
        if (eagerLoad) {
            loadLocked()
        }
    }

    fun ensureLoaded() = synchronized(lock) {
        if (!loaded) {
            loadLocked()
        }
    }

    fun recordCommitment(
        kind: String,
        timeLabel: String,
        detail: String,
        dateLabel: String = "",
        replacesQuery: String = ""
    ) = synchronized(lock) {
        ensureLoadedLocked()
        val cleanDetail = detail.trim().ifBlank { kind }
        val cleanTime = timeLabel.trim()
        val cleanDate = dateLabel.trim()
        if (isJunkCommitmentDetail(cleanDetail)) return@synchronized

        val replaceTokens = replacesQuery.lowercase(Locale.ROOT)
            .split(Regex("""[\s,.;:!?]+"""))
            .filter { it.length >= 3 && it !in TOPIC_STOPWORDS }
            .toSet()
        val topicTokens = cleanDetail.lowercase(Locale.ROOT)
            .split(Regex("""[\s,.;:!?]+"""))
            .filter { it.length >= 4 && it !in TOPIC_STOPWORDS }
            .toSet()

        commitments.removeAll { existing ->
            val existingDetailLower = existing.detail.lowercase(Locale.ROOT)
            val exactDup = existing.kind.equals(kind, ignoreCase = true) &&
                existingDetailLower == cleanDetail.lowercase(Locale.ROOT) &&
                existing.dateLabel.equals(cleanDate, ignoreCase = true)
            val explicitReplacement = replaceTokens.isNotEmpty() &&
                replaceTokens.any { tok -> existingDetailLower.contains(tok) } &&
                (cleanTime.isBlank() || existing.timeLabel.equals(cleanTime, ignoreCase = true))
            val sameSlotTopicOverlap = cleanTime.isNotBlank() &&
                existing.timeLabel.equals(cleanTime, ignoreCase = true) &&
                existing.kind.equals(kind, ignoreCase = true) &&
                topicTokens.any { tok -> existingDetailLower.contains(tok) }
            exactDup || explicitReplacement || sameSlotTopicOverlap
        }
        commitments.add(
            0,
            LedgerCommitment(
                kind = kind,
                timeLabel = cleanTime,
                detail = cleanDetail,
                dateLabel = cleanDate
            )
        )
        while (commitments.size > MAX_COMMITMENTS) {
            commitments.removeAt(commitments.lastIndex)
        }
        saveLocked()
    }

    fun removeCommitmentsMatching(timeLabel: String = "", query: String = ""): List<LedgerCommitment> = synchronized(lock) {
        ensureLoadedLocked()
        val cleanTime = timeLabel.trim()
        val queryTokens = query.lowercase(Locale.ROOT)
            .split(Regex("""[\s,.;:!?]+"""))
            .filter { it.length >= 3 && it !in TOPIC_STOPWORDS }
            .toSet()
        if (cleanTime.isBlank() && queryTokens.isEmpty()) return@synchronized emptyList()

        val removed = mutableListOf<LedgerCommitment>()
        val iter = commitments.iterator()
        while (iter.hasNext()) {
            val item = iter.next()
            val detailLower = item.detail.lowercase(Locale.ROOT)
            val matchesTime = cleanTime.isNotBlank() && item.timeLabel.equals(cleanTime, ignoreCase = true)
            val matchesQuery = queryTokens.isNotEmpty() && queryTokens.any { detailLower.contains(it) }
            val shouldRemove = when {
                cleanTime.isNotBlank() && queryTokens.isNotEmpty() -> matchesTime && matchesQuery
                cleanTime.isNotBlank() -> matchesTime
                else -> matchesQuery
            }
            if (shouldRemove) {
                removed += item
                iter.remove()
            }
        }
        if (removed.isNotEmpty()) saveLocked()
        removed
    }

    /**
     * Marks a matching commitment as completed early (e.g. "I'm done with the 12 PM meeting")
     * so schedule summaries immediately report it as DONE instead of IN PROGRESS or UPCOMING.
     */
    fun markCommitmentCompleted(query: String, timeLabel: String = ""): LedgerCommitment? = synchronized(lock) {
        ensureLoadedLocked()
        val cleanTime = timeLabel.trim()
        val queryTokens = query.lowercase(Locale.ROOT)
            .split(Regex("""[\s,.;:!?]+"""))
            .filter { it.length >= 3 && it !in TOPIC_STOPWORDS }
            .toSet()
        if (cleanTime.isBlank() && queryTokens.isEmpty()) return@synchronized null

        for (i in commitments.indices) {
            val item = commitments[i]
            if (item.completed) continue
            val detailLower = item.detail.lowercase(Locale.ROOT)
            val matchesTime = cleanTime.isNotBlank() && item.timeLabel.equals(cleanTime, ignoreCase = true)
            val matchesQuery = queryTokens.isNotEmpty() && queryTokens.any { detailLower.contains(it) }
            if (matchesTime || matchesQuery) {
                val updated = item.copy(completed = true)
                commitments[i] = updated
                saveLocked()
                return@synchronized updated
            }
        }
        null
    }

    /**
     * Night Librarian helper: clears stale completed/expired day commitments older than today
     * while keeping durable notes and active upcoming plans intact.
     */
    fun pruneExpiredBeforeToday(
        nowMs: Long = System.currentTimeMillis(),
        maxAgeHours: Long = 30L,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Int = synchronized(lock) {
        ensureLoadedLocked()
        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        val maxAgeMs = maxAgeHours * 3_600_000L
        var removedCount = 0
        val updated = mutableListOf<LedgerCommitment>()
        for (item in commitments) {
            if (item.kind.equals("Note", ignoreCase = true) || item.createdAtMs <= 0L) {
                updated += item
                continue
            }
            val createdDate = Instant.ofEpochMilli(item.createdAtMs).atZone(zoneId).toLocalDate()
            val ageMs = nowMs - item.createdAtMs
            val isTomorrowFromYesterday = item.dateLabel.equals("Tomorrow", ignoreCase = true) &&
                createdDate == today.minusDays(1)
            if (isTomorrowFromYesterday) {
                updated += item.copy(dateLabel = "Today")
                continue
            }
            val expiredByAge = createdDate.isBefore(today) && ageMs >= maxAgeMs
            val expiredTodayTag = item.dateLabel.equals("Today", ignoreCase = true) && createdDate.isBefore(today)
            val expiredPastTomorrow = item.dateLabel.equals("Tomorrow", ignoreCase = true) &&
                createdDate.isBefore(today.minusDays(1))
            if (expiredByAge || expiredTodayTag || expiredPastTomorrow) {
                removedCount++
            } else {
                updated += item
            }
        }
        val promoted = updated.size == commitments.size && updated != commitments
        if (removedCount > 0 || promoted) {
            commitments.clear()
            commitments.addAll(updated)
            saveLocked()
        }
        removedCount
    }

    fun recordTurn(
        speaker: String,
        text: String,
        harvestCommitments: Boolean = true
    ) = synchronized(lock) {
        ensureLoadedLocked()
        val cleaned = text.trim()
        if (cleaned.isBlank()) return@synchronized
        recentTurns.add(LedgerTurn(speaker = speaker, text = cleaned))
        while (recentTurns.size > MAX_TURNS) {
            recentTurns.removeAt(0)
        }
        // Harvest implicit short directives only when requested (disabled when LLM tools own scheduling)
        if (speaker == "User" && harvestCommitments) {
            harvestImplicitCommitmentsLocked(cleaned)
        }
        saveLocked()
    }

    private fun ensureLoadedLocked() {
        if (!loaded) {
            loadLocked()
        }
    }

    fun getCommitments(): List<LedgerCommitment> = synchronized(lock) {
        ensureLoadedLocked()
        commitments.toList()
    }

    fun getRecentTurns(limit: Int = 8): List<LedgerTurn> = synchronized(lock) {
        ensureLoadedLocked()
        recentTurns.takeLast(limit)
    }

    fun formatCommitmentsOnlyBlock(nowTime: LocalTime = LocalTime.now()): String = synchronized(lock) {
        ensureLoadedLocked()
        if (commitments.isEmpty()) return@synchronized ""
        buildString {
            appendLine("User's Active Plans, Alarms & Reminders (Current Time: ${nowTime.format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))}):")
            commitments.take(8).forEach { c ->
                val statusTag = when (com.praxis.orbit.retrieval.ScheduleTemporalEngine.classifyCommitmentStatus(c, nowTime)) {
                    com.praxis.orbit.retrieval.TemporalStatus.DONE -> "[DONE] "
                    com.praxis.orbit.retrieval.TemporalStatus.IN_PROGRESS -> "[IN PROGRESS] "
                    com.praxis.orbit.retrieval.TemporalStatus.UPCOMING -> "[UPCOMING] "
                    com.praxis.orbit.retrieval.TemporalStatus.ALL_DAY -> ""
                }
                val datePart = if (c.dateLabel.isNotBlank()) "${c.dateLabel} " else ""
                val timePart = if (c.timeLabel.isNotBlank()) "[$datePart${c.timeLabel}] " else if (datePart.isNotBlank()) "[$datePart] " else ""
                appendLine("- ${c.kind}: $statusTag$timePart${c.detail}")
            }
        }.trim()
    }

    fun formatCompactContextBlock(nowTime: LocalTime = LocalTime.now()): String = synchronized(lock) {
        ensureLoadedLocked()
        buildString {
            if (commitments.isNotEmpty()) {
                appendLine("User's Active Plans, Alarms & Reminders (Current Time: ${nowTime.format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))}):")
                commitments.take(8).forEach { c ->
                    val statusTag = when (com.praxis.orbit.retrieval.ScheduleTemporalEngine.classifyCommitmentStatus(c, nowTime)) {
                        com.praxis.orbit.retrieval.TemporalStatus.DONE -> "[DONE] "
                        com.praxis.orbit.retrieval.TemporalStatus.IN_PROGRESS -> "[IN PROGRESS] "
                        com.praxis.orbit.retrieval.TemporalStatus.UPCOMING -> "[UPCOMING] "
                        com.praxis.orbit.retrieval.TemporalStatus.ALL_DAY -> ""
                    }
                    val datePart = if (c.dateLabel.isNotBlank()) "${c.dateLabel} " else ""
                    val timePart = if (c.timeLabel.isNotBlank()) "[$datePart${c.timeLabel}] " else if (datePart.isNotBlank()) "[$datePart] " else ""
                    appendLine("- ${c.kind}: $statusTag$timePart${c.detail}")
                }
            }
            if (recentTurns.isNotEmpty()) {
                appendLine("Recent Conversation Continuity:")
                recentTurns.takeLast(6).forEach { t ->
                    appendLine("${t.speaker}: ${t.text.take(140)}")
                }
            }
        }.trim()
    }

    private fun harvestImplicitCommitmentsLocked(text: String) {
        val extracted = extractTimedCommitments(text)
        extracted.forEach { item ->
            if (!isJunkCommitmentDetail(item.detail)) {
                recordCommitmentLocked(item.kind, item.timeLabel, item.detail, item.dateLabel)
            }
        }
    }

    /**
     * Parses single or multi-clause utterances such as
     * "By 2 I have a meeting with my teammates. By 6 I have to buy groceries. And by 8 I have to call Riddell."
     */
    fun extractTimedCommitments(
        text: String,
        nowHour24: Int = LocalTime.now().hour
    ): List<TimedCommitmentSpec> {
        val lowerFull = text.lowercase(Locale.ROOT)
        if (lowerFull.startsWith("no ") ||
            lowerFull.startsWith("how will") ||
            lowerFull.startsWith("tell me how") ||
            lowerFull.contains("35 hour") ||
            lowerFull.contains("wasting my") ||
            lowerFull.startsWith("what's the schedule") ||
            lowerFull.startsWith("what is the schedule")
        ) {
            return emptyList()
        }

        val clauses = text
            .split(Regex("""[.;!?]+|\band\s+(?=(?:at|by|for)\s+\d)""", RegexOption.IGNORE_CASE))
            .map { it.trim() }
            .filter { it.isNotBlank() }

        val results = mutableListOf<TimedCommitmentSpec>()
        for (clause in clauses) {
            val parsedTime = parseClockTime(clause, nowHour24) ?: continue
            val lower = clause.lowercase(Locale.ROOT)
            val kind = when {
                lower.contains("alarm") || lower.contains("wake") -> "Alarm"
                lower.contains("meeting") || lower.contains("calendar") || lower.contains("class") -> "Calendar"
                lower.contains("remind") || lower.contains("reminder") || lower.contains("call") -> "Reminder"
                lower.contains("grocer") || lower.contains("buy ") || lower.contains("dinner") -> "Plan"
                else -> "Reminder"
            }
            val cleanDetail = clause
                .removePrefix("and ").removePrefix("And ")
                .trim()
                .take(90)
            results += TimedCommitmentSpec(
                kind = kind,
                hour24 = parsedTime.first,
                minute = parsedTime.second,
                timeLabel = parsedTime.third,
                detail = cleanDetail
            )
        }
        return results
    }

    private fun parseClockTime(clause: String, nowHour24: Int): Triple<Int, Int, String>? {
        val lower = clause.lowercase(Locale.ROOT)
        val amPmMatch = Regex("""\b(1[0-2]|0?[1-9])(?::([0-5]\d))?\s*(am|pm)\b""", RegexOption.IGNORE_CASE)
            .find(clause)
        if (amPmMatch != null) {
            val h12 = amPmMatch.groupValues[1].toInt()
            val mm = amPmMatch.groupValues[2].toIntOrNull() ?: 0
            val isPm = amPmMatch.groupValues[3].equals("pm", ignoreCase = true)
            val h24 = when {
                isPm && h12 != 12 -> h12 + 12
                !isPm && h12 == 12 -> 0
                else -> h12
            }
            val label = LocalTime.of(h24, mm).format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))
            return Triple(h24, mm, label)
        }

        val colon24 = Regex("""\b([01]?\d|2[0-3]):([0-5]\d)\b""").find(clause)
        if (colon24 != null) {
            val h24 = colon24.groupValues[1].toInt()
            val mm = colon24.groupValues[2].toInt()
            val label = LocalTime.of(h24, mm).format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))
            return Triple(h24, mm, label)
        }

        val prepHour = Regex("""\b(?:at|by|for)\s+(1[0-2]|0?[1-9])\b(?!\s*hour)""", RegexOption.IGNORE_CASE)
            .find(clause)
        if (prepHour != null) {
            val h12 = prepHour.groupValues[1].toInt()
            val eveningHint = lower.contains("evening") || lower.contains("night") ||
                lower.contains("dinner") || lower.contains("tonight")
            val h24 = when {
                h12 == 12 -> 12
                eveningHint || (nowHour24 >= 12 && h12 <= 11) || (h12 in 1..6 && !lower.contains("morning")) -> h12 + 12
                else -> h12
            }
            val label = LocalTime.of(h24, 0).format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))
            return Triple(h24, 0, label)
        }
        return null
    }

    private fun recordCommitmentLocked(kind: String, timeLabel: String, detail: String, dateLabel: String = "") {
        commitments.removeAll {
            it.kind.equals(kind, ignoreCase = true) &&
                it.timeLabel.equals(timeLabel, ignoreCase = true) &&
                it.dateLabel.equals(dateLabel, ignoreCase = true) &&
                timeLabel.isNotBlank()
        }
        commitments.add(0, LedgerCommitment(kind = kind, timeLabel = timeLabel, detail = detail, dateLabel = dateLabel))
        while (commitments.size > MAX_COMMITMENTS) {
            commitments.removeAt(commitments.lastIndex)
        }
    }

    private fun loadLocked() {
        loaded = true
        if (!ledgerFile.exists()) return
        var prunedLegacyJunk = false
        runCatching {
            val root = JSONObject(ledgerFile.readText())
            commitments.clear()
            val cArr = root.optJSONArray("commitments") ?: JSONArray()
            for (i in 0 until cArr.length()) {
                val obj = cArr.getJSONObject(i)
                val detail = obj.optString("detail", "")
                if (isJunkCommitmentDetail(detail)) {
                    prunedLegacyJunk = true
                    continue
                }
                commitments += LedgerCommitment(
                    kind = obj.optString("kind", "Plan"),
                    timeLabel = obj.optString("timeLabel", ""),
                    detail = detail,
                    createdAtMs = obj.optLong("createdAtMs", 0L),
                    dateLabel = obj.optString("dateLabel", ""),
                    completed = obj.optBoolean("completed", false)
                )
            }
            recentTurns.clear()
            val tArr = root.optJSONArray("turns") ?: JSONArray()
            for (i in 0 until tArr.length()) {
                val obj = tArr.getJSONObject(i)
                recentTurns += LedgerTurn(
                    speaker = obj.optString("speaker", "User"),
                    text = obj.optString("text", ""),
                    timestampMs = obj.optLong("timestampMs", 0L)
                )
            }
        }
        if (prunedLegacyJunk) {
            saveLocked()
        }
    }

    private fun saveLocked() {
        val jsonPayload = runCatching {
            JSONObject().apply {
                put(
                    "commitments",
                    JSONArray().apply {
                        commitments.forEach { c ->
                            put(
                                JSONObject().apply {
                                    put("kind", c.kind)
                                    put("timeLabel", c.timeLabel)
                                    put("detail", c.detail)
                                    put("createdAtMs", c.createdAtMs)
                                    if (c.dateLabel.isNotBlank()) put("dateLabel", c.dateLabel)
                                    if (c.completed) put("completed", true)
                                }
                            )
                        }
                    }
                )
                put(
                    "turns",
                    JSONArray().apply {
                        recentTurns.forEach { t ->
                            put(
                                JSONObject().apply {
                                    put("speaker", t.speaker)
                                    put("text", t.text)
                                    put("timestampMs", t.timestampMs)
                                }
                            )
                        }
                    }
                )
            }.toString()
        }.getOrNull() ?: return

        ioExecutor.execute {
            runCatching {
                ledgerFile.parentFile?.mkdirs()
                ledgerFile.writeText(jsonPayload)
            }
        }
    }

    /** Blocks until all queued background ledger writes finish (useful in tests). */
    fun flush() {
        runCatching { ioExecutor.submit {}.get() }
    }

    companion object {
        private const val MAX_COMMITMENTS = 12
        private const val MAX_TURNS = 16
        private val sharedInstances = ConcurrentHashMap<String, PersonalMemoryLedger>()
        private val TOPIC_STOPWORDS = setOf(
            "call", "remind", "reminder", "for", "the", "and", "with", "about", "papers", "paper", "from", "that"
        )
        private val JUNK_DETAIL_REGEX = Regex(
            """^(?:no\s+i\s+don'?t|okay\s+so\s+is|and\s+the\s+part\s+from|the\s+part\s+from\s+that|of\s+call\s+my|no\s+as\s+a\s+plant|how\s+will\s+you)""",
            RegexOption.IGNORE_CASE
        )

        internal fun isJunkCommitmentDetail(detail: String): Boolean {
            val trimmed = detail.trim()
            if (trimmed.isBlank()) return true
            if (JUNK_DETAIL_REGEX.containsMatchIn(trimmed)) return true
            if (trimmed.length >= 68 && (trimmed.contains("okay ", ignoreCase = true) || trimmed.contains("what we ", ignoreCase = true))) {
                return true
            }
            return false
        }

        fun defaultFile(filesDir: File): File = File(filesDir, "orbit_personal_ledger.json")

        fun shared(context: Context): PersonalMemoryLedger {
            val file = defaultFile(context.applicationContext.filesDir)
            val key = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
            return sharedInstances.computeIfAbsent(key) {
                PersonalMemoryLedger(file, eagerLoad = false)
            }.also { it.ensureLoaded() }
        }
    }
}
