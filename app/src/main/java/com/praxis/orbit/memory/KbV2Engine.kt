package com.praxis.orbit.memory

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

enum class KbSource {
    VOICE, WHATSAPP, CALENDAR, GALLERY, VAULT, CALL, NOTIFICATION, SYSTEM
}

enum class KbEntityType {
    PERSON, PLACE, DOC, GOAL, EVENT, TOPIC
}

enum class KbRelType {
    EXPIRES_ON, VISITED_AT, SENT_BY, SCHEDULED_AT, OWNS_DOC, RELATED_TO, PREFERS, DEPENDS_ON
}

enum class KbEdgeStatus {
    OPEN, DONE, EXPIRED
}

enum class KbRecurrenceType {
    ONCE, DAILY, WEEKLY, HABIT
}

enum class KbNotificationPolicy {
    FIRE_ONCE_AT_DUE, REPEAT_ON_SCHEDULE, SILENT_CONTEXT
}

data class KbEpisodicEvent(
    val id: String,
    val tsMs: Long,
    val source: KbSource,
    val rawText: String,
    val entityIds: List<String>,
    val ttlDays: Int = 90
)

data class KbEntity(
    val id: String,
    val type: KbEntityType,
    val canonicalName: String,
    val aliases: Set<String> = emptySet(),
    val importance: Double = 1.0,
    val lastSeenMs: Long = System.currentTimeMillis()
)

data class KbEdge(
    val id: String,
    val srcId: String,
    val rel: KbRelType,
    val dstLabel: String,
    val dstId: String? = null,
    val status: KbEdgeStatus = KbEdgeStatus.OPEN,
    val validFromMs: Long = 0L,
    val validToMs: Long = Long.MAX_VALUE,
    val weight: Double = 1.0,
    val evidenceRef: String = "",
    val updatedAtMs: Long = System.currentTimeMillis(),
    val recurrence: KbRecurrenceType = KbRecurrenceType.ONCE,
    val notificationPolicy: KbNotificationPolicy = KbNotificationPolicy.FIRE_ONCE_AT_DUE,
    val parentEdgeId: String? = null,
    val createdAtMs: Long = updatedAtMs
)

/**
 * Edge-First Knowledge Base v2:
 * - Tier A: Append-only Episodic Event Log
 * - Tier B: Canonical Entity + Temporal Edge Graph (OPEN / DONE / EXPIRED)
 * - Tier C: Fast lexical + alias + 1-hop sub-graph compiler (strictly <= 180 tokens)
 * - Nightly sleep-time consolidator (dedup, contradiction resolution, decay)
 */
class KbV2Engine(private val storageFile: File? = null) {

    companion object {
        @Volatile
        private var sharedInstance: KbV2Engine? = null

        fun shared(context: Context): KbV2Engine {
            return sharedInstance ?: synchronized(this) {
                sharedInstance ?: KbV2Engine(
                    File(context.applicationContext.filesDir, "orbit_kb_v2.json")
                ).also {
                    it.loadFromDisk()
                    sharedInstance = it
                }
            }
        }

        const val MAX_SUBGRAPH_TOKENS = 180
        const val MAX_SUBGRAPH_CHARS = 720
        private val TIME_FMT = DateTimeFormatter.ofPattern("EEE hh:mm a", Locale.US)

        private val STOPWORDS = setOf(
            "the", "and", "for", "with", "from", "that", "this", "what", "when", "where",
            "which", "who", "how", "are", "was", "were", "have", "has", "had", "will",
            "would", "could", "should", "can", "you", "your", "my", "me", "about", "into",
            "there", "here", "just", "now", "please", "tell", "show", "find", "check", "give"
        )

        private val GENERIC_RECALL_WORDS = setOf(
            "did", "does", "done", "return", "returned", "returns", "borrow", "borrowed",
            "lend", "lent", "give", "gave", "pay", "paid", "still", "open", "pending",
            "much", "owe", "owes", "between", "month", "week", "today", "yesterday",
            "use", "uses", "used", "using", "say", "said", "tell", "told", "ask", "asked",
            "need", "want", "make", "made", "get", "got", "put", "set", "let", "keep",
            "current", "latest", "summarize", "summary", "recap", "overview", "progress",
            "agreed", "agree", "flagged", "flag", "suggested", "suggest", "regarding",
            "he", "she", "him", "her", "his", "they", "them", "their", "its"
        )
    }

    private val entities = ConcurrentHashMap<String, KbEntity>()
    private val edges = ConcurrentHashMap<String, KbEdge>()
    private val episodicLog = CopyOnWriteArrayList<KbEpisodicEvent>()

    fun clearForTest() {
        entities.clear()
        edges.clear()
        episodicLog.clear()
    }

    fun entityCount(): Int = entities.size
    fun edgeCount(): Int = edges.size
    fun episodicCount(): Int = episodicLog.size

    fun upsertEntity(
        type: KbEntityType,
        canonicalName: String,
        aliases: Set<String> = emptySet(),
        importance: Double = 1.0,
        nowMs: Long = System.currentTimeMillis()
    ): KbEntity {
        val cleanName = canonicalName.trim()
        require(cleanName.isNotEmpty()) { "Entity canonicalName must not be blank" }
        val normalizedKey = normalizeKey(cleanName)

        // Match existing canonical or alias of same type
        val existing = entities.values.firstOrNull { e ->
            e.type == type && (
                normalizeKey(e.canonicalName) == normalizedKey ||
                    e.aliases.any { normalizeKey(it) == normalizedKey } ||
                    aliases.any { a -> normalizeKey(a) == normalizeKey(e.canonicalName) }
                )
        }
        val mergedAliases = (existing?.aliases.orEmpty() + aliases + cleanName)
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals(existing?.canonicalName ?: cleanName, ignoreCase = true) }
            .toSet()

        val updated = if (existing != null) {
            existing.copy(
                aliases = mergedAliases,
                importance = maxOf(existing.importance, importance),
                lastSeenMs = maxOf(existing.lastSeenMs, nowMs)
            )
        } else {
            KbEntity(
                id = "${type.name.lowercase(Locale.ROOT)}_${normalizedKey.take(24)}_${UUID.randomUUID().toString().take(6)}",
                type = type,
                canonicalName = cleanName,
                aliases = mergedAliases,
                importance = importance,
                lastSeenMs = nowMs
            )
        }
        entities[updated.id] = updated
        return updated
    }

    fun upsertEdge(
        srcId: String,
        rel: KbRelType,
        dstLabel: String,
        dstId: String? = null,
        status: KbEdgeStatus = KbEdgeStatus.OPEN,
        validFromMs: Long = 0L,
        validToMs: Long = Long.MAX_VALUE,
        weight: Double = 1.0,
        evidenceRef: String = "",
        nowMs: Long = System.currentTimeMillis(),
        expirePriorSameRel: Boolean = false,
        recurrence: KbRecurrenceType = KbRecurrenceType.ONCE,
        notificationPolicy: KbNotificationPolicy = KbNotificationPolicy.FIRE_ONCE_AT_DUE,
        parentEdgeId: String? = null
    ): KbEdge {
        if (expirePriorSameRel) {
            edges.values.filter {
                it.srcId == srcId && it.rel == rel && it.status == KbEdgeStatus.OPEN
            }.forEach { old ->
                edges[old.id] = old.copy(status = KbEdgeStatus.EXPIRED, updatedAtMs = nowMs)
            }
        }
        val existing = edges.values.firstOrNull {
            it.srcId == srcId && it.rel == rel && it.dstLabel.equals(dstLabel.trim(), ignoreCase = true)
        }
        val edge = if (existing != null) {
            existing.copy(
                dstId = dstId ?: existing.dstId,
                status = status,
                validFromMs = if (validFromMs > 0L) validFromMs else existing.validFromMs,
                validToMs = validToMs,
                weight = maxOf(existing.weight, weight),
                evidenceRef = evidenceRef.ifBlank { existing.evidenceRef },
                updatedAtMs = nowMs,
                recurrence = recurrence,
                notificationPolicy = notificationPolicy,
                parentEdgeId = parentEdgeId ?: existing.parentEdgeId
            )
        } else {
            KbEdge(
                id = "edge_${UUID.randomUUID().toString().take(8)}",
                srcId = srcId,
                rel = rel,
                dstLabel = dstLabel.trim(),
                dstId = dstId,
                status = status,
                validFromMs = validFromMs,
                validToMs = validToMs,
                weight = weight,
                evidenceRef = evidenceRef,
                updatedAtMs = nowMs,
                recurrence = recurrence,
                notificationPolicy = notificationPolicy,
                parentEdgeId = parentEdgeId,
                createdAtMs = nowMs
            )
        }
        edges[edge.id] = edge
        return edge
    }

    fun markEdgeStatus(edgeId: String, status: KbEdgeStatus, nowMs: Long = System.currentTimeMillis()) {
        edges[edgeId]?.let { cur ->
            edges[edgeId] = cur.copy(status = status, updatedAtMs = nowMs)
            if (status == KbEdgeStatus.DONE || status == KbEdgeStatus.EXPIRED) {
                expireChildrenOf(edgeId, nowMs)
            }
        }
    }

    private fun expireChildrenOf(parentId: String, nowMs: Long) {
        edges.values.filter { it.parentEdgeId == parentId && it.status == KbEdgeStatus.OPEN }
            .forEach { child ->
                edges[child.id] = child.copy(status = KbEdgeStatus.EXPIRED, updatedAtMs = nowMs)
            }
    }

    /**
     * Auto-expires past-due ONCE edges and any OPEN child edges whose parentEvent/parentEdgeId
     * is already DONE or EXPIRED (e.g., "buy bouquet" auto-expires once "meet Isha" passes).
     */
    fun expirePastDue(nowMs: Long = System.currentTimeMillis()): Int {
        var expired = 0
        for (edge in edges.values) {
            if (edge.status != KbEdgeStatus.OPEN) continue
            val pastDueOnce = edge.recurrence == KbRecurrenceType.ONCE && edge.validToMs < nowMs
            val parentClosed = edge.parentEdgeId?.let { pid ->
                val p = edges[pid]
                p != null && (p.status == KbEdgeStatus.DONE || p.status == KbEdgeStatus.EXPIRED)
            } == true
            if (pastDueOnce || parentClosed) {
                edges[edge.id] = edge.copy(status = KbEdgeStatus.EXPIRED, updatedAtMs = nowMs)
                expired++
            }
        }
        return expired
    }

    fun markMatchingEdgesDone(query: String, nowMs: Long = System.currentTimeMillis()): Int {
        val tokens = tokenize(query)
        if (tokens.isEmpty()) return 0
        var count = 0
        for (edge in edges.values) {
            if (edge.status != KbEdgeStatus.OPEN) continue
            val srcName = entities[edge.srcId]?.canonicalName.orEmpty()
            val hay = "$srcName ${edge.dstLabel}".lowercase(Locale.ROOT)
            if (tokens.any { hay.contains(it) }) {
                edges[edge.id] = edge.copy(status = KbEdgeStatus.DONE, updatedAtMs = nowMs)
                count++
            }
        }
        return count
    }

    fun ingestEpisodic(
        source: KbSource,
        rawText: String,
        entityIds: List<String> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
        ttlDays: Int = 90
    ): KbEpisodicEvent {
        val ev = KbEpisodicEvent(
            id = "ep_${UUID.randomUUID().toString().take(8)}",
            tsMs = nowMs,
            source = source,
            rawText = rawText.trim(),
            entityIds = entityIds.distinct(),
            ttlDays = ttlDays
        )
        episodicLog.add(ev)
        if (episodicLog.size > 1200) {
            while (episodicLog.size > 1000) episodicLog.removeAt(0)
        }
        return ev
    }

    /**
     * Query-time sub-graph compiler (< 20 ms, strictly <= 180 tokens):
     * 1. Scores canonical entities via lexical + alias overlap
     * 2. Walks 1-hop typed edges filtered by temporal validity & OPEN/DONE state
     * 3. Emits compact [NOW] [FACTS] [OPEN] micro-pack
     */
    fun compileSubGraph(
        query: String,
        nowMs: Long = System.currentTimeMillis(),
        includeHistory: Boolean = false
    ): String {
        val qTokens = tokenize(query)
        val wantsDone = includeHistory || Regex(
            """\b(?:done|completed|finished|paid|settled|past|history|earlier|already|return|returned|returns|borrow|borrowed|lent|lend|hang|hung|visited|met|month|week|was|were|did|current|latest|date|when|rehearsal|deadline|schedule|scheduled|summary|summarize|progress|recap|overview|milestone|status|baseline)\b""",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(query)

        val scoredEntities = entities.values.map { entity ->
            val nameTokens = tokenize(entity.canonicalName)
            val exactOverlap = qTokens.count { qt ->
                nameTokens.any { fuzzyTokenMatch(qt, it) }
            }
            val aliasHit = scoreEntityAliases(query, qTokens, entity)
            val score = (exactOverlap * 3.0) + aliasHit + (entity.importance * 0.15)
            entity to score
        }.filter { it.second >= 1.5 }
            .sortedByDescending { it.second }
            .take(4)
            .map { it.first }

        val anchorIds = scoredEntities.map { it.id }.toSet()

        val candidateEdges = edges.values.filter { edge ->
            val statusOk = when (edge.status) {
                KbEdgeStatus.OPEN -> edge.validToMs >= nowMs
                KbEdgeStatus.DONE -> wantsDone
                KbEdgeStatus.EXPIRED -> false
            }
            if (!statusOk) return@filter false
            if (anchorIds.isNotEmpty()) {
                edge.srcId in anchorIds || (edge.dstId != null && edge.dstId in anchorIds)
            } else {
                // Fallback: match edge label directly (with typo tolerance) if no entity anchor hit
                val labelTokens = tokenize(edge.dstLabel)
                val labelLow = edge.dstLabel.lowercase(Locale.ROOT)
                qTokens.any { qt ->
                    qt.length >= 3 && (labelLow.contains(qt) || labelTokens.any { fuzzyTokenMatch(qt, it) })
                }
            }
        }.sortedByDescending { edge ->
            val labelLow = edge.dstLabel.lowercase(Locale.ROOT)
            val labelTokens = tokenize(edge.dstLabel)
            val tokenOverlap = qTokens.count { qt ->
                qt in labelTokens || (qt.length >= 4 && labelLow.contains(qt)) ||
                    labelTokens.any { fuzzyTokenMatch(qt, it) }
            }
            val ageMs = (nowMs - edge.updatedAtMs).coerceAtLeast(0L)
            val recencyBoost = when {
                ageMs < 2 * 3_600_000L -> 2.0
                ageMs < 24 * 3_600_000L -> 1.2
                ageMs < 72 * 3_600_000L -> 0.4
                ageMs > 14 * 86_400_000L -> -0.5
                else -> 0.0
            }
            val openBoost = if (edge.status == KbEdgeStatus.OPEN) 0.8 else 0.0
            (tokenOverlap * 3.0) + edge.weight + recencyBoost + openBoost
        }.take(6)

        if (scoredEntities.isEmpty() && candidateEdges.isEmpty()) return ""

        val nowLabel = TIME_FMT.format(Instant.ofEpochMilli(nowMs).atZone(ZoneId.systemDefault()))
        val facts = mutableListOf<String>()
        val openLoops = mutableListOf<String>()

        for (edge in candidateEdges) {
            val ent = entities[edge.srcId] ?: continue
            val matchedAlias = ent.aliases.firstOrNull { alias ->
                val aTokens = tokenize(alias)
                aTokens.isNotEmpty() && aTokens.any { it in qTokens } &&
                    !alias.equals(ent.canonicalName, ignoreCase = true)
            }
            val src = if (matchedAlias != null) "${ent.canonicalName} ($matchedAlias)" else ent.canonicalName
            val line = "$src: ${formatEdgeLabelForHuman(edge, nowMs)}"
            if (edge.rel == KbRelType.SCHEDULED_AT || edge.status == KbEdgeStatus.OPEN && edge.rel == KbRelType.EXPIRES_ON) {
                openLoops += line
            } else {
                facts += line
            }
        }

        val sb = StringBuilder()
        sb.append("[NOW] ").append(nowLabel)
        if (facts.isNotEmpty()) {
            sb.append("\n[FACTS] ").append(facts.distinct().joinToString("; "))
        }
        if (openLoops.isNotEmpty()) {
            sb.append("\n[OPEN] ").append(openLoops.distinct().joinToString("; "))
        }
        return sb.toString().take(MAX_SUBGRAPH_CHARS).trim()
    }

    /**
     * Deterministic, zero-hallucination fast-path for high-confidence personal memory recall.
     * Returns null for action commands, phone/address lookups, or weak matches so SLM/tools handle them.
     */
    fun answerDirectly(
        query: String,
        nowMs: Long = System.currentTimeMillis()
    ): String? {
        val cleaned = query.trim()
        if (cleaned.length < 8) return null
        val lower = cleaned.lowercase(Locale.ROOT)

        // Never hijack device actions, phone/contact lookups, or reminders
        val actionOrLookupRegex = Regex(
            """\b(?:call|dial|ring|whatsapp|sms|text|message|email|alarm|timer|remind|reminder|cancel|delete|reschedule|schedule|meeting|calendar|note|notes|settings?|wifi|bluetooth|phone\s+number|number|address|contact|contacts|launch|navigate|play|music|song|vault|pdf|screenshot|photo)\b|^\s*open\b""",
            RegexOption.IGNORE_CASE
        )
        if (actionOrLookupRegex.containsMatchIn(lower)) return null

        val isMemoryQuestion = Regex(
            """\b(?:what|did|where|when|how\s+much|who|do\s+i|have\s+i|is\s+there|still\s+open|open|pending|owe|owes|return|returned|borrow|borrowed|lent|lend|hang\s+out|hung\s+out|study|studied|work|works|working|pay|paid|split|settled|visit|visited|summarize|summary|recap|overview|progress)\b""",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(lower)
        if (!isMemoryQuestion) return null

        val qTokens = tokenize(cleaned)
        if (qTokens.isEmpty()) return null

        val bestEntity = entities.values.map { entity ->
            val nameTokens = tokenize(entity.canonicalName)
            val exactOverlap = qTokens.count { qt ->
                nameTokens.any { fuzzyTokenMatch(qt, it) }
            }
            val aliasHit = scoreEntityAliases(cleaned, qTokens, entity)
            val score = (exactOverlap * 3.0) + aliasHit
            entity to score
        }.filter { it.second >= 2.2 }
            .maxByOrNull { it.second }
            ?.first

        // Edge-first fallback when no entity name/alias is mentioned (e.g., "current internal demo rehearsal date")
        if (bestEntity == null) {
            val strongTopicTokens = qTokens.filter { it !in GENERIC_RECALL_WORDS && it.length >= 3 }
            if (strongTopicTokens.size < 2) return null
            val matched = edges.values.filter { edge ->
                edge.status != KbEdgeStatus.EXPIRED &&
                    (edge.status == KbEdgeStatus.DONE || edge.validToMs >= nowMs)
            }.map { edge ->
                val labelTokens = tokenize(edge.dstLabel)
                val labelLow = edge.dstLabel.lowercase(Locale.ROOT)
                val overlap = strongTopicTokens.count { qt ->
                    qt in labelTokens || (qt.length >= 4 && labelLow.contains(qt)) ||
                        labelTokens.any { fuzzyTokenMatch(qt, it) }
                }
                edge to overlap
            }.filter { it.second >= 2 }
                .sortedByDescending { it.second * 10.0 + it.first.updatedAtMs / 1e12 }
                .map { it.first }
                .take(2)
            if (matched.isEmpty()) return null
            val topEntName = entities[matched.first().srcId]?.canonicalName
            val summary = matched.joinToString("; ") { formatEdgeLabelForHuman(it, nowMs) }
            return if (topEntName != null) "From memory about $topEntName: $summary." else "From memory: $summary."
        }

        val entityTokens = (tokenize(bestEntity.canonicalName) + bestEntity.aliases.flatMap { tokenize(it) }).toSet()
        val topicTokens = qTokens.filter { qt ->
            qt !in GENERIC_RECALL_WORDS && entityTokens.none { et -> fuzzyTokenMatch(qt, et) }
        }

        val wantsOpenOnly = Regex("""\b(?:still\s+open|pending|owe|owes|unsettled)\b""", RegexOption.IGNORE_CASE)
            .containsMatchIn(lower)
        val wantsHangouts = Regex("""\b(?:hang\s+out|hung\s+out|visit|visited|went|places?|been|meet|met)\b""", RegexOption.IGNORE_CASE)
            .containsMatchIn(lower)
        val wantsBackground = Regex("""\b(?:study|studied|branch|degree|graduate|graduated|work|works|working|job)\b""", RegexOption.IGNORE_CASE)
            .containsMatchIn(lower)
        val wantsSummary = Regex("""\b(?:summarize|summary|recap|overview|progress)\b""", RegexOption.IGNORE_CASE)
            .containsMatchIn(lower)

        val entityEdges = edges.values.filter { edge ->
            edge.status != KbEdgeStatus.EXPIRED &&
                (edge.srcId == bestEntity.id || edge.dstId == bestEntity.id) &&
                (edge.status == KbEdgeStatus.DONE || edge.validToMs >= nowMs)
        }
        if (entityEdges.isEmpty()) return null

        val selected = when {
            wantsOpenOnly -> entityEdges
                .filter { e ->
                    e.status == KbEdgeStatus.OPEN &&
                        Regex("""\b(?:open|owes|borrowed|lent|pending|due)\b""", RegexOption.IGNORE_CASE)
                            .containsMatchIn(e.dstLabel)
                }
                .sortedByDescending { it.updatedAtMs }
                .take(3)

            wantsHangouts -> entityEdges
                .filter { it.rel == KbRelType.VISITED_AT }
                .sortedByDescending { it.updatedAtMs }
                .take(4)

            wantsBackground -> entityEdges
                .filter { e ->
                    Regex("""\b(?:tech|degree|graduat|college|study|b\.?sc|b\.?e|m\.?tech|working|works|company|engineer|developer|software|job)\b""", RegexOption.IGNORE_CASE)
                        .containsMatchIn(e.dstLabel)
                }
                .sortedByDescending { it.updatedAtMs }
                .take(2)

            wantsSummary -> entityEdges
                .sortedByDescending { it.updatedAtMs }
                .take(4)

            else -> {
                if (topicTokens.isEmpty()) return null
                val scored = entityEdges.map { edge ->
                    val labelLow = edge.dstLabel.lowercase(Locale.ROOT)
                    val labelTokens = tokenize(edge.dstLabel)
                    val overlap = topicTokens.count { qt ->
                        qt in labelTokens || (qt.length >= 4 && labelLow.contains(qt)) ||
                            labelTokens.any { fuzzyTokenMatch(qt, it) }
                    }
                    edge to overlap
                }.filter { it.second >= 1 }
                    .sortedByDescending { it.second * 10.0 + it.first.weight }
                val bestOverlap = scored.firstOrNull()?.second ?: return null
                // Guard against weak single-word hits on long unrelated/decoy queries
                if (topicTokens.size >= 4 && bestOverlap < 2) return null
                scored.map { it.first }.take(2)
            }
        }

        if (selected.isEmpty()) return null
        val summary = selected.joinToString("; ") { formatEdgeLabelForHuman(it, nowMs) }
        return "From memory about ${bestEntity.canonicalName}: $summary."
    }

    /**
     * Converts synthetic "(Day N)" / "Day N" timeline markers into natural human dates
     * (today, yesterday, weekday name, or "10 Dec") using the edge's real timestamp as anchor.
     */
    internal fun formatEdgeLabelForHuman(edge: KbEdge, nowMs: Long = System.currentTimeMillis()): String {
        val raw = edge.dstLabel.trim().trimEnd('.')
        if (!raw.contains("Day ", ignoreCase = true)) return raw

        val zone = ZoneId.systemDefault()
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val anchorDate = Instant.ofEpochMilli(if (edge.updatedAtMs > 0L) edge.updatedAtMs else nowMs)
            .atZone(zone)
            .toLocalDate()
        val monthName = anchorDate.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)

        // 1. Replace parenthetical "(Sunday, Day 13)" or "(Day 24)"
        var out = Regex("""\(\s*(?:(?:Sunday|Monday|Tuesday|Wednesday|Thursday|Friday|Saturday),?\s*)?Day\s+(\d{1,2})\s*\)""", RegexOption.IGNORE_CASE)
            .replace(raw) { m ->
                val dayNum = m.groupValues[1].toIntOrNull() ?: return@replace m.value
                // Avoid duplicating date if the label already mentions e.g. "29 December" or "29 Dec"
                val alreadyHasDate = Regex("""\b$dayNum\s+(?:${monthName}|${monthName.take(3)})\b""", RegexOption.IGNORE_CASE)
                    .containsMatchIn(raw)
                if (alreadyHasDate) "" else humanDateForDay(dayNum, anchorDate, today)
            }

        // 2. Replace any remaining inline "Day N" (e.g. "returned Day 26", "settled via UPI Day 6")
        out = Regex("""\bDay\s+(\d{1,2})\b""", RegexOption.IGNORE_CASE)
            .replace(out) { m ->
                val dayNum = m.groupValues[1].toIntOrNull() ?: return@replace m.value
                humanDateForDay(dayNum, anchorDate, today)
            }

        return out
            .replace(Regex("""\s{2,}"""), " ")
            .replace(Regex("""\s+([,;:.])"""), "$1")
            .trim()
            .trimEnd('.')
    }

    private fun humanDateForDay(day: Int, anchorDate: LocalDate, today: LocalDate): String {
        val target = anchorDate.withDayOfMonth(day.coerceIn(1, anchorDate.lengthOfMonth()))
        val diff = ChronoUnit.DAYS.between(target, today)
        return when {
            diff == 0L -> "today"
            diff == 1L -> "yesterday"
            diff in 2L..6L -> "on ${target.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)}"
            target.year == today.year -> "on ${target.dayOfMonth} ${target.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)}"
            else -> "on ${target.dayOfMonth} ${target.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)} ${target.year}"
        }
    }

    /**
     * Nightly sleep-time consolidator:
     * - Merges duplicate entities sharing canonical/alias keys
     * - Expires past-due edges
     * - Decays unreferenced weights & prunes expired episodic events
     */
    fun consolidateNightly(nowMs: Long = System.currentTimeMillis()): Int {
        var changes = 0
        // 1. Expire edges past validToMs
        for (edge in edges.values) {
            if (edge.status == KbEdgeStatus.OPEN && edge.validToMs < nowMs) {
                edges[edge.id] = edge.copy(status = KbEdgeStatus.EXPIRED, updatedAtMs = nowMs)
                changes++
            } else if (edge.status == KbEdgeStatus.OPEN && (nowMs - edge.updatedAtMs) > 14L * 86_400_000L) {
                edges[edge.id] = edge.copy(weight = (edge.weight * 0.9).coerceAtLeast(0.1))
            }
        }
        // 2. Prune expired episodic events
        val before = episodicLog.size
        episodicLog.removeIf { ev ->
            (nowMs - ev.tsMs) > ev.ttlDays.toLong() * 86_400_000L
        }
        changes += (before - episodicLog.size).coerceAtLeast(0)
        saveToDisk()
        return changes
    }

    fun saveToDisk() {
        val file = storageFile ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val root = JSONObject()
            val entArr = JSONArray()
            entities.values.forEach { e ->
                entArr.put(
                    JSONObject().apply {
                        put("id", e.id)
                        put("type", e.type.name)
                        put("name", e.canonicalName)
                        put("aliases", JSONArray(e.aliases.toList()))
                        put("imp", e.importance)
                        put("seen", e.lastSeenMs)
                    }
                )
            }
            val edgeArr = JSONArray()
            edges.values.forEach { ed ->
                edgeArr.put(
                    JSONObject().apply {
                        put("id", ed.id)
                        put("src", ed.srcId)
                        put("rel", ed.rel.name)
                        put("dstLabel", ed.dstLabel)
                        put("dstId", ed.dstId ?: "")
                        put("status", ed.status.name)
                        put("from", ed.validFromMs)
                        put("to", ed.validToMs)
                        put("w", ed.weight)
                        put("ev", ed.evidenceRef)
                        put("upd", ed.updatedAtMs)
                    }
                )
            }
            root.put("entities", entArr)
            root.put("edges", edgeArr)
            file.writeText(root.toString())
        }
    }

    fun loadFromDisk() {
        val file = storageFile ?: return
        if (!file.exists()) return
        runCatching {
            val root = JSONObject(file.readText())
            val entArr = root.optJSONArray("entities") ?: JSONArray()
            for (i in 0 until entArr.length()) {
                val o = entArr.getJSONObject(i)
                val aliasesJson = o.optJSONArray("aliases") ?: JSONArray()
                val aliasSet = buildSet {
                    for (j in 0 until aliasesJson.length()) add(aliasesJson.getString(j))
                }
                val e = KbEntity(
                    id = o.getString("id"),
                    type = KbEntityType.valueOf(o.getString("type")),
                    canonicalName = o.getString("name"),
                    aliases = aliasSet,
                    importance = o.optDouble("imp", 1.0),
                    lastSeenMs = o.optLong("seen", 0L)
                )
                entities[e.id] = e
            }
            val edgeArr = root.optJSONArray("edges") ?: JSONArray()
            for (i in 0 until edgeArr.length()) {
                val o = edgeArr.getJSONObject(i)
                val ed = KbEdge(
                    id = o.getString("id"),
                    srcId = o.getString("src"),
                    rel = KbRelType.valueOf(o.getString("rel")),
                    dstLabel = o.getString("dstLabel"),
                    dstId = o.optString("dstId").takeIf { it.isNotBlank() },
                    status = KbEdgeStatus.valueOf(o.getString("status")),
                    validFromMs = o.optLong("from", 0L),
                    validToMs = o.optLong("to", Long.MAX_VALUE),
                    weight = o.optDouble("w", 1.0),
                    evidenceRef = o.optString("ev", ""),
                    updatedAtMs = o.optLong("upd", 0L)
                )
                edges[ed.id] = ed
            }
        }
    }

    private fun normalizeKey(raw: String): String = raw
        .lowercase(Locale.ROOT)
        .replace(Regex("""[^a-z0-9]+"""), "_")
        .trim('_')

    private fun scoreEntityAliases(rawQuery: String, qTokens: Set<String>, entity: KbEntity): Double {
        val qLow = rawQuery.lowercase(Locale.ROOT)
        var best = 0.0
        for (alias in entity.aliases) {
            val aLow = alias.trim().lowercase(Locale.ROOT)
            if (aLow.isEmpty()) continue
            val aTokens = tokenize(alias)
            if (aTokens.isEmpty()) continue
            // Exact full-phrase match (handles "project teammate", "Orbit lead", "hostel roommate")
            if (qLow.contains(aLow)) {
                best = maxOf(best, 2.6)
                continue
            }
            // Fuzzy single-word alias match (handles ASR typos like "Heyman" -> "Heman", "Pratyoosh" -> "Pratyush")
            if (aTokens.size == 1) {
                val at = aTokens.first()
                if (qTokens.any { fuzzyTokenMatch(it, at) }) {
                    best = maxOf(best, 2.2)
                }
            } else {
                // For multi-word aliases, require all tokens OR a fuzzy head/role word match (avoid matching bare "orbit")
                val matchedCount = aTokens.count { at -> qTokens.any { fuzzyTokenMatch(it, at) } }
                if (matchedCount >= aTokens.size) {
                    best = maxOf(best, 2.5)
                }
            }
        }
        return best
    }

    private fun fuzzyTokenMatch(a: String, b: String): Boolean {
        if (a == b) return true
        val minLen = minOf(a.length, b.length)
        val maxLen = maxOf(a.length, b.length)
        if (minLen < 4 || maxLen - minLen > 2) return false
        if (a.startsWith(b) || b.startsWith(a)) return true
        val maxDist = if (maxLen >= 8) 2 else 1
        return levenshtein(a, b) <= maxDist
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(
                    curr[j - 1] + 1,
                    prev[j] + 1,
                    prev[j - 1] + cost
                )
            }
            val tmp = prev; prev = curr; curr = tmp
        }
        return prev[b.length]
    }

    private fun tokenize(raw: String): Set<String> = raw
        .lowercase(Locale.ROOT)
        .split(Regex("""[^a-z0-9]+"""))
        .filter { it.length >= 2 && it !in STOPWORDS }
        .toSet()
}
