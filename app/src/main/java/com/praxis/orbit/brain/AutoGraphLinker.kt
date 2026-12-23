package com.praxis.orbit.brain

import com.praxis.orbit.companion.CapturedCallMemoryItem
import com.praxis.orbit.companion.MoodDetector
import com.praxis.orbit.companion.UserMood
import com.praxis.orbit.data.TrustOrigin
import com.praxis.orbit.data.brain.BrainDao
import com.praxis.orbit.data.brain.BrainEdgeRelation
import com.praxis.orbit.data.brain.BrainEntityType
import com.praxis.orbit.data.brain.BrainRhythmCategory
import com.praxis.orbit.data.brain.BrainSensitivity
import com.praxis.orbit.memory.MemoryWriteGate
import com.praxis.orbit.repository.BrainRepository
import java.util.Locale

data class AutoLinkResult(
    val touchedEntityIds: List<String>,
    val createdOrReinforcedEdges: Int,
    val capturedItems: List<CapturedCallMemoryItem>,
    val recordedPostponements: List<String>,
    val detectedMood: UserMood
)

/**
 * Automatic Cognitive Graph Linker for ORBIT Brain v9.
 * Solves the "disconnected notes" problem by automatically:
 * 1. Extracting & upserting People, Goals, Habits, Facts, and Postponed Commitments into `brain_entities` & `commitments`.
 * 2. Matching existing entities mentioned casually in conversation.
 * 3. Creating & reinforcing weighted, emotionally-valenced edges in `brain_edges`
 *    (e.g., Goal --INVOLVES--> Person, Habit --POSTPONED_BECAUSE--> Goal).
 * 4. Updating entity emotional valence via EMA so Orbit learns what stresses vs. calms the user.
 * 5. Strictly isolating SECRET entities so they NEVER form public edges.
 */
object AutoGraphLinker {

    private val goalCueRegex = Regex(
        """\b(?:i\s+want\s+to|my\s+goal\s+is|i'?m\s+trying\s+to|i\s+need\s+to\s+finish|i\s+promised\s+to|working\s+on|preparing\s+for)\s+([^.!?\n,;]{4,60})""",
        RegexOption.IGNORE_CASE
    )

    private val postponementRegex = Regex(
        """\b(?:skipped|postponed|pushed|delayed|put\s+off|avoided|didn'?t\s+do|missed)\s+(?:my\s+|the\s+)?([a-zA-Z0-9\s]{3,40}?)(?:\s+(?:again|today|yesterday|for\s+now|to\s+tomorrow|because)|[.!?,;]|$)""",
        RegexOption.IGNORE_CASE
    )

    private val personRoleRegex = Regex(
        """\b(?:(?:Prof\.|Dr\.|Mr\.|Ms\.|Manager|Advocate|Mentor)\s+[A-Z][a-z]{2,20}|(?:with|told|called|met|from|for|to)\s+([A-Z][a-z]{2,20}))\b"""
    )

    private val kinshipRegex = Regex("""\b(Mom|Dad|Mother|Father|Sister|Brother)\b""", RegexOption.IGNORE_CASE)

    private val nonPersonWords = setOf(
        "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
        "january", "february", "march", "april", "may", "june", "july", "august",
        "september", "october", "november", "december", "today", "tomorrow", "yesterday",
        "orbit", "android", "google", "gym", "work", "office", "home", "college", "school",
        "capstone", "exam", "interview", "project", "meeting", "morning", "evening", "night"
    )

    fun moodToValence(mood: UserMood): Float = when (mood) {
        UserMood.EXCITED -> 0.85f
        UserMood.GRATEFUL -> 0.75f
        UserMood.CALM -> 0.35f
        UserMood.NEUTRAL -> 0.0f
        UserMood.TIRED -> -0.35f
        UserMood.STRESSED -> -0.70f
        UserMood.LOW -> -0.75f
    }

    suspend fun processUtterance(
        text: String,
        sessionId: String?,
        brainDao: BrainDao,
        now: Long = System.currentTimeMillis()
    ): AutoLinkResult {
        val cleaned = text.trim()
        if (cleaned.isBlank()) {
            return AutoLinkResult(emptyList(), 0, emptyList(), emptyList(), UserMood.NEUTRAL)
        }

        val repo = BrainRepository(brainDao)
        val mood = MoodDetector.detect(cleaned)
        val valence = moodToValence(mood)

        val touchedIds = linkedSetOf<String>()
        val touchedTypes = mutableMapOf<String, String>() // entityId -> BrainEntityType
        val capturedItems = mutableListOf<CapturedCallMemoryItem>()
        val postponements = mutableListOf<String>()
        var postponedEntityId: String? = null

        // 1. Match any already-known non-secret entities mentioned in this utterance
        val lowerText = cleaned.lowercase(Locale.ROOT)
        val existingEntities = brainDao.getRecentNonSecretEntities(limit = 120)
        for (entity in existingEntities) {
            if (entity.normalizedTitle.length >= 3 && lowerText.contains(entity.normalizedTitle)) {
                touchedIds += entity.id
                touchedTypes[entity.id] = entity.type
                if (valence != 0.0f) {
                    val blended = BrainDao.blendValence(entity.emotionalValence, valence)
                    brainDao.updateEntityValence(entity.id, blended, now)
                }
            }
        }

        // 2. Extract People (kinship + titled names + preposition-linked capitalized names)
        val detectedPeople = linkedSetOf<String>()
        kinshipRegex.findAll(cleaned).forEach { m ->
            detectedPeople += m.groupValues[1].replaceFirstChar { it.titlecase(Locale.ROOT) }
        }
        personRoleRegex.findAll(cleaned).forEach { m ->
            val candidate = if (m.groupValues[1].isNotBlank()) m.groupValues[1] else m.value
            val cleanName = candidate.trim().trimEnd(',', '.', '!', '?')
            val lower = cleanName.lowercase(Locale.ROOT)
            if (cleanName.length >= 3 && lower !in nonPersonWords) {
                detectedPeople += cleanName
            }
        }
        for (personName in detectedPeople.take(3)) {
            val id = repo.upsertEntityWithEmbedding(
                type = BrainEntityType.PERSON,
                title = personName,
                summary = cleaned.take(180),
                emotionalValence = valence,
                importance = 0.72f,
                sensitivity = BrainSensitivity.PRIVATE,
                trustOrigin = TrustOrigin.USER_DIRECT,
                now = now
            )
            touchedIds += id
            touchedTypes[id] = BrainEntityType.PERSON
            capturedItems += CapturedCallMemoryItem(id, personName, "person")
        }

        // 3. Extract Explicit Goals / Projects
        goalCueRegex.find(cleaned)?.groupValues?.getOrNull(1)?.trim()?.let { rawGoal ->
            val prettyGoal = rawGoal.trim().trimEnd(',', '.', '!', '?')
                .replaceFirstChar { it.titlecase(Locale.ROOT) }
            if (prettyGoal.length >= 4) {
                val id = repo.upsertEntityWithEmbedding(
                    type = BrainEntityType.GOAL,
                    title = prettyGoal.take(56),
                    summary = cleaned.take(200),
                    emotionalValence = valence,
                    importance = 0.85f,
                    sensitivity = BrainSensitivity.PRIVATE,
                    trustOrigin = TrustOrigin.USER_DIRECT,
                    now = now
                )
                touchedIds += id
                touchedTypes[id] = BrainEntityType.GOAL
                capturedItems += CapturedCallMemoryItem(id, prettyGoal.take(56), "goal")
            }
        }

        // 4. Extract Postponed / Avoided Commitments -> linked directly to brain_entities via entityId FK!
        postponementRegex.find(cleaned)?.groupValues?.getOrNull(1)?.trim()?.let { rawItem ->
            val cleanItem = rawItem.trim().trimEnd(',', '.', '!', '?')
            if (cleanItem.length >= 3) {
                val pretty = cleanItem.replaceFirstChar { it.titlecase(Locale.ROOT) }
                val habitId = repo.upsertEntityWithEmbedding(
                    type = BrainEntityType.HABIT,
                    title = pretty.take(48),
                    summary = "Deferred commitment: ${cleaned.take(160)}",
                    emotionalValence = minOf(valence, -0.25f),
                    importance = 0.75f,
                    sensitivity = BrainSensitivity.PRIVATE,
                    trustOrigin = TrustOrigin.USER_DIRECT,
                    now = now
                )
                postponedEntityId = habitId
                touchedIds += habitId
                touchedTypes[habitId] = BrainEntityType.HABIT
                postponements += pretty
                brainDao.recordPostponement(
                    title = pretty,
                    reason = cleaned.take(100),
                    entityId = habitId,
                    sessionId = sessionId,
                    now = now
                )
            }
        }

        // 5. Declarative personal facts / preferences / secrets via MemoryWriteGate (skips finance)
        MemoryWriteGate.evaluate(cleaned)?.let { candidate ->
            if (candidate.category != "financial") {
                val brainType = when {
                    candidate.category == "secret" -> BrainEntityType.SECRET
                    candidate.category == "preference" -> BrainEntityType.PREFERENCE
                    candidate.category == "document" -> BrainEntityType.DOCUMENT
                    else -> BrainEntityType.FACT
                }
                val brainSensitivity = if (brainType == BrainEntityType.SECRET) {
                    BrainSensitivity.SECRET
                } else {
                    BrainSensitivity.PRIVATE
                }
                val id = repo.upsertEntityWithEmbedding(
                    type = brainType,
                    title = candidate.subject,
                    summary = candidate.content,
                    emotionalValence = if (brainSensitivity == BrainSensitivity.SECRET) 0.0f else valence,
                    importance = if (brainSensitivity == BrainSensitivity.SECRET) 0.9f else 0.65f,
                    sensitivity = brainSensitivity,
                    trustOrigin = TrustOrigin.USER_DIRECT,
                    now = now
                )
                // NEVER add SECRET entities to public graph edges!
                if (brainSensitivity != BrainSensitivity.SECRET) {
                    touchedIds += id
                    touchedTypes[id] = brainType
                }
                capturedItems += CapturedCallMemoryItem(id, candidate.subject, candidate.category)
            }
        }

        // 6. AUTOMATIC GRAPH EDGE CREATION between co-mentioned non-secret entities!
        val linkableIds = touchedIds.toList().take(5)
        var edgeCount = 0
        for (i in linkableIds.indices) {
            for (j in i + 1 until linkableIds.size) {
                val a = linkableIds[i]
                val b = linkableIds[j]
                val typeA = touchedTypes[a] ?: BrainEntityType.FACT
                val typeB = touchedTypes[b] ?: BrainEntityType.FACT
                val (src, dst, rel) = inferDirectedRelation(
                    a = a,
                    typeA = typeA,
                    b = b,
                    typeB = typeB,
                    postponedEntityId = postponedEntityId,
                    valence = valence
                )
                repo.linkEntities(
                    sourceId = src,
                    targetId = dst,
                    relation = rel,
                    emotionalValence = valence,
                    weightStep = 0.15f,
                    now = now
                )?.let { edgeCount++ }
            }
        }

        // 7. Learn emotional trigger/calm patterns in user_rhythms
        if (linkableIds.isNotEmpty() && kotlin.math.abs(valence) >= 0.65f) {
            val primaryTitle = brainDao.getEntityById(linkableIds.first())?.title.orEmpty()
            if (primaryTitle.isNotBlank()) {
                val rhythmKey = if (valence < 0f) "recent_stress_trigger" else "recent_energy_boost"
                brainDao.upsertRhythm(
                    key = rhythmKey,
                    category = BrainRhythmCategory.EMOTION_PATTERN,
                    valueText = primaryTitle,
                    numericHour = -1,
                    now = now
                )
            }
        }

        return AutoLinkResult(
            touchedEntityIds = linkableIds,
            createdOrReinforcedEdges = edgeCount,
            capturedItems = capturedItems.distinctBy { it.label.lowercase(Locale.ROOT) },
            recordedPostponements = postponements.distinct(),
            detectedMood = mood
        )
    }

    private fun inferDirectedRelation(
        a: String,
        typeA: String,
        b: String,
        typeB: String,
        postponedEntityId: String?,
        valence: Float
    ): Triple<String, String, String> {
        // Postponed habit/commitment linked to a goal/project -> POSTPONED_BECAUSE
        if (postponedEntityId != null) {
            if (a == postponedEntityId && (typeB == BrainEntityType.GOAL || typeB == BrainEntityType.PROJECT)) {
                return Triple(a, b, BrainEdgeRelation.POSTPONED_BECAUSE)
            }
            if (b == postponedEntityId && (typeA == BrainEntityType.GOAL || typeA == BrainEntityType.PROJECT)) {
                return Triple(b, a, BrainEdgeRelation.POSTPONED_BECAUSE)
            }
        }
        // Goal/Project + Person -> INVOLVES
        if ((typeA == BrainEntityType.GOAL || typeA == BrainEntityType.PROJECT) && typeB == BrainEntityType.PERSON) {
            return Triple(a, b, BrainEdgeRelation.INVOLVES)
        }
        if ((typeB == BrainEntityType.GOAL || typeB == BrainEntityType.PROJECT) && typeA == BrainEntityType.PERSON) {
            return Triple(b, a, BrainEdgeRelation.INVOLVES)
        }
        // Strong emotional link to a Person/Habit
        if (valence <= -0.65f) return Triple(a, b, BrainEdgeRelation.STRESSES)
        if (valence >= 0.70f) return Triple(a, b, BrainEdgeRelation.CALMS)
        // Habit + Goal -> SUPPORTS_GOAL
        if (typeA == BrainEntityType.HABIT && typeB == BrainEntityType.GOAL) {
            return Triple(a, b, BrainEdgeRelation.SUPPORTS_GOAL)
        }
        if (typeB == BrainEntityType.HABIT && typeA == BrainEntityType.GOAL) {
            return Triple(b, a, BrainEdgeRelation.SUPPORTS_GOAL)
        }
        return Triple(a, b, BrainEdgeRelation.MENTIONS)
    }
}
