package com.praxis.orbit.ingestion

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.praxis.orbit.data.TaskDatabase
import com.praxis.orbit.data.brain.BrainRhythmCategory
import java.util.concurrent.TimeUnit

/**
 * Brain v9 Battery-Friendly Routine & Inner-Circle Sync Worker (Zero Banking/SMS Scraping):
 * Captures opt-in UsageStats wake/sleep hours directly into `user_rhythms` and
 * opt-in CallLog inner-circle recency directly into `brain_entities` (`PERSON`).
 */
class PassiveIngestionWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val brainDao = TaskDatabase.getInstance(applicationContext).brainDao()
        val nowMs = System.currentTimeMillis()

        // 1. UsageStats wake/sleep rhythm (if opt-in Usage Access granted)
        UsageRoutineCollector.collectLast24h(applicationContext, nowMs)?.let { routine ->
            brainDao.upsertRhythm(
                key = "wake_hour",
                category = BrainRhythmCategory.TIME_ANCHOR,
                valueText = "${routine.firstActiveHour}:00",
                numericHour = routine.firstActiveHour,
                now = nowMs
            )
            brainDao.upsertRhythm(
                key = "sleep_hour",
                category = BrainRhythmCategory.TIME_ANCHOR,
                valueText = "${routine.lastActiveHour}:00",
                numericHour = routine.lastActiveHour,
                now = nowMs
            )
        }

        // 2. CallLog inner circle + deleted-contact reconciliation
        CallLogAnalyzer.syncRecentCalls(applicationContext, brainDao)
        CallLogAnalyzer.reconcileDeletedContacts(applicationContext, brainDao)

        // 3. Synthesize inner_circle rhythm
        UserPersonaSynthesizer.synthesize(brainDao, nowMs)
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "orbit_passive_ingestion"

        fun schedulePeriodic(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .build()
            val request = PeriodicWorkRequestBuilder<PassiveIngestionWorker>(6, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }

        fun runOnce(context: Context) {
            WorkManager.getInstance(context.applicationContext)
                .enqueue(OneTimeWorkRequestBuilder<PassiveIngestionWorker>().build())
        }
    }
}
