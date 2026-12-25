package com.praxis.orbit.companion

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.praxis.orbit.data.TaskDatabase
import com.praxis.orbit.data.TrustOrigin
import com.praxis.orbit.data.brain.BrainCommitment
import com.praxis.orbit.data.brain.BrainDecision
import com.praxis.orbit.data.brain.BrainEntityType
import com.praxis.orbit.data.brain.BrainSensitivity
import com.praxis.orbit.data.brain.BrainSession
import com.praxis.orbit.data.brain.BrainSessionChannel
import com.praxis.orbit.repository.BrainRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/**
 * Brain v9 Overnight Counterfactual Reflection Worker (Zero Daytime Battery/Thermal Cost):
 * Runs ONLY while AC charging (`requiresCharging = true`) between 02:00 and 05:00.
 * Synthesizes recent sessions, postponement patterns, and due decisions into a unified
 * `NIGHT_REPLAY` session for next morning's empathetic greeting.
 */
class CounterfactualNightWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val nowZdt = ZonedDateTime.now()
        val todayIso = nowZdt.toLocalDate().toString()
        val prefs = applicationContext.getSharedPreferences(PREFS_NIGHT, Context.MODE_PRIVATE)
        if (!shouldRunInWindow(nowZdt.hour, todayIso, prefs.getString(KEY_LAST_RUN, null))) {
            return@withContext Result.success()
        }

        return@withContext runCatching {
            val brainDao = TaskDatabase.getInstance(applicationContext).brainDao()

            val recentSessions = brainDao.getRecentSummarizedSessions(limit = 5)
            val postponements = brainDao.getActivePostponements(limit = 3)
            val dueDecisions = brainDao.getDecisionsDueForFollowUp(todayIso)
            val expiringDocs = com.praxis.orbit.vault.ConfidentialVaultService.findExpiringDocuments(
                context = applicationContext,
                withinDays = 30L,
                today = nowZdt.toLocalDate()
            )
            val urgentAlert = com.praxis.orbit.ingestion.OrbitNotificationListenerService.getUrgentSignals(limit = 1)
                .firstOrNull()?.summary
            val openLoops = PaOpenLoopEngine.getTopLoops(applicationContext, limit = 5)

            val extraRadarSummary = buildList {
                expiringDocs.firstOrNull()?.let { doc ->
                    val whenLabel = if (doc.daysRemaining <= 0) "due/expired" else "in ${doc.daysRemaining} day(s)"
                    add("Vault expiry: ${doc.title} ($whenLabel).")
                }
                if (openLoops.isNotEmpty()) {
                    add("Open loops: ${openLoops.joinToString("; ") { it.title }}.")
                }
                if (!urgentAlert.isNullOrBlank()) add(urgentAlert)
            }.joinToString(" ").ifBlank { null }

            // PA-2: Run real on-device Gemma 4 consolidation when available & charging (45s hard cap)
            val gemmaOutcome = runCatching {
                val fn = activeConsolidator ?: return@runCatching null
                val prompt = buildNightlyConsolidationPrompt(
                    summaries = recentSessions,
                    postponements = postponements,
                    dueDecisions = dueDecisions,
                    openLoops = openLoops
                )
                val raw = withTimeoutOrNull(45_000L) { fn(prompt) } ?: return@runCatching null
                if (raw.isBlank()) return@runCatching null
                parseNightlyConsolidation(raw)
            }.getOrNull()

            if (gemmaOutcome != null && gemmaOutcome.extractedFacts.isNotEmpty()) {
                val repo = BrainRepository(brainDao)
                val nowFact = System.currentTimeMillis()
                gemmaOutcome.extractedFacts.take(3).forEach { fact ->
                    runCatching {
                        repo.upsertEntityWithEmbedding(
                            type = BrainEntityType.FACT,
                            title = fact.title.take(56),
                            summary = fact.detail.take(220),
                            attributesJson = """{"source":"nightly_gemma4","factType":"${fact.type}","date":"$todayIso"}""",
                            importance = 0.78f,
                            sensitivity = BrainSensitivity.PRIVATE,
                            trustOrigin = TrustOrigin.USER_DIRECT,
                            now = nowFact
                        )
                    }
                }
            }

            val gemmaMorning = gemmaOutcome?.morningReflection?.takeIf { it.isNotBlank() }
            val reflection = gemmaMorning ?: buildMorningReflection(
                recentSessions,
                postponements,
                dueDecisions,
                proactiveSummary = extraRadarSummary
            )
            if (reflection.isNotBlank()) {
                val topThreads = buildList {
                    openLoops.firstOrNull()?.title?.let { add(it) }
                    expiringDocs.firstOrNull()?.title?.let { add(it) }
                    postponements.firstOrNull()?.title?.let { add(it) }
                    dueDecisions.firstOrNull()?.topic?.let { add(it) }
                }.distinct()

                val now = System.currentTimeMillis()
                PaOpenLoopEngine.saveDossier(
                    context = applicationContext,
                    snapshot = PaDossierSnapshot(
                        whisperText = reflection.take(120),
                        generatedBy = if (gemmaMorning != null) "gemma4" else "ranked",
                        dateIso = todayIso,
                        updatedAtMs = now
                    )
                )
                val lastMood = recentSessions.firstOrNull()?.endMood ?: UserMood.CALM.name
                brainDao.upsertSessionCascadeSafe(
                    BrainSession(
                        id = "night_replay_$todayIso",
                        channel = BrainSessionChannel.NIGHT_REPLAY,
                        title = "Overnight Reflection",
                        summaryText = reflection,
                        startMood = lastMood,
                        endMood = lastMood,
                        emotionalIntensity = 0.4f,
                        linkedEntityIdsJson = "[]",
                        openThreadsJson = JSONArray(topThreads).toString(),
                        startedAt = now,
                        endedAt = now
                    )
                )
            }
            prefs.edit().putString(KEY_LAST_RUN, todayIso).apply()
            // Hard-prune soft-deleted Vault documents older than 7 days so deleted text never lingers
            runCatching {
                val sevenDaysAgoMs = System.currentTimeMillis() - (7L * 86_400_000L)
                brainDao.pruneSoftDeletedDocumentsOlderThan(sevenDaysAgoMs)
            }
            Result.success()
        }.getOrElse {
            Result.retry()
        }
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "orbit_counterfactual_night_replay"
        private const val PREFS_NIGHT = "orbit_night_worker_prefs"
        private const val KEY_LAST_RUN = "last_run_iso_date"

        @Volatile
        private var activeConsolidator: (suspend (String) -> String?)? = null

        fun registerConsolidator(consolidator: (suspend (String) -> String?)?) {
            activeConsolidator = consolidator
        }

        data class NightlyExtractedFact(
            val type: String,
            val title: String,
            val detail: String
        )

        data class NightlyConsolidationOutcome(
            val morningReflection: String,
            val extractedFacts: List<NightlyExtractedFact>
        )

        fun shouldRunInWindow(hour24: Int, todayIso: String, lastRunDate: String?): Boolean {
            if (lastRunDate == todayIso) return false
            return hour24 in 2..5 || hour24 in 6..10
        }

        fun computeDelayToNextOvernightSlotMs(now: ZonedDateTime): Long {
            var target = now.withHour(2).withMinute(30).withSecond(0).withNano(0)
            if (!target.isAfter(now)) {
                target = target.plusDays(1)
            }
            return java.time.Duration.between(now, target).toMillis().coerceAtLeast(60_000L)
        }

        fun parseNightlyConsolidation(raw: String): NightlyConsolidationOutcome {
            var morning = ""
            val facts = mutableListOf<NightlyExtractedFact>()
            raw.lines().forEach { line ->
                val trimmed = line.trim()
                when {
                    trimmed.startsWith("MORNING:", ignoreCase = true) -> {
                        morning = trimmed.substringAfter(":").trim()
                    }
                    trimmed.startsWith("FACT:", ignoreCase = true) -> {
                        val parts = trimmed.substringAfter(":").split("|").map { it.trim() }
                        if (parts.size >= 3) {
                            facts += NightlyExtractedFact(
                                type = parts[0].uppercase(),
                                title = parts[1],
                                detail = parts.drop(2).joinToString(" | ")
                            )
                        }
                    }
                }
            }
            return NightlyConsolidationOutcome(morningReflection = morning, extractedFacts = facts)
        }

        fun buildNightlyConsolidationPrompt(
            summaries: List<BrainSession> = emptyList(),
            postponements: List<BrainCommitment> = emptyList(),
            dueDecisions: List<BrainDecision> = emptyList(),
            ledgerCommitments: List<com.praxis.orbit.memory.LedgerCommitment> = emptyList(),
            ledgerTurns: List<com.praxis.orbit.memory.LedgerTurn> = emptyList(),
            openLoops: List<PaOpenLoopItem> = emptyList()
        ): String = buildString {
            appendLine("Consolidate today's personal context into one MORNING: line and up to 3 FACT: TYPE | Title | Detail lines.")
            if (openLoops.isNotEmpty()) appendLine("Open loops: ${openLoops.joinToString("; ") { "${it.title} (${it.subtitle})" }}")
            if (summaries.isNotEmpty()) appendLine("Sessions: ${summaries.joinToString("; ") { it.summaryText }}")
            if (postponements.isNotEmpty()) appendLine("Postponements: ${postponements.joinToString("; ") { "${it.title} (${it.postponeCount}x)" }}")
            if (dueDecisions.isNotEmpty()) appendLine("Decisions: ${dueDecisions.joinToString("; ") { it.topic }}")
            if (ledgerCommitments.isNotEmpty()) appendLine("Commitments: ${ledgerCommitments.joinToString("; ") { "${it.timeLabel} ${it.detail}" }}")
            if (ledgerTurns.isNotEmpty()) appendLine("Turns: ${ledgerTurns.joinToString("; ") { "${it.speaker}: ${it.text}" }}")
            appendLine("Format strictly as:\nMORNING: <1 warm check-in sentence>\nFACT: <TYPE> | <Title> | <Detail>")
        }

        fun buildMorningReflection(
            sessions: List<BrainSession> = emptyList(),
            postponements: List<BrainCommitment> = emptyList(),
            dueDecisions: List<BrainDecision> = emptyList(),
            proactiveSummary: String? = null,
            summaries: List<BrainSession> = sessions
        ): String {
            val activeSessions = if (sessions.isNotEmpty()) sessions else summaries
            if (activeSessions.isEmpty() && postponements.isEmpty() && dueDecisions.isEmpty() && proactiveSummary.isNullOrBlank()) return ""
            return buildString {
                postponements.firstOrNull { it.postponeCount >= 2 }?.let { p ->
                    append("Watchlist: '${p.title}' has been pushed ${p.postponeCount} times—shrink it to a 10-minute start or drop it today. ")
                }
                dueDecisions.firstOrNull()?.let { d ->
                    append("Decision check-in due on '${d.topic}'. ")
                }
                if (!proactiveSummary.isNullOrBlank()) {
                    append("${proactiveSummary.trim()} ")
                }
                activeSessions.firstOrNull()?.let { s ->
                    append("Continuity from last talk: ${s.summaryText.take(120)}")
                }
            }.trim()
        }

        fun scheduleNightly(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiresCharging(true)
                .setRequiresBatteryNotLow(true)
                .build()
            val request = PeriodicWorkRequestBuilder<CounterfactualNightWorker>(
                repeatInterval = 12,
                repeatIntervalTimeUnit = TimeUnit.HOURS
            )
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
