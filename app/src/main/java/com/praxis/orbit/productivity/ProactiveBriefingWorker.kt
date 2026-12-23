package com.praxis.orbit.productivity

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.praxis.orbit.agents.LegalAgent
import com.praxis.orbit.agents.PeopleAgent
import com.praxis.orbit.data.TaskDatabase
import java.util.concurrent.TimeUnit

/**
 * Brain v9 Proactive Daily Heartbeat:
 * Scans the unified 9-table Brain for upcoming birthdays, neglected friends,
 * postponed commitments, and active document deadlines.
 */
class ProactiveBriefingWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val brainDao = TaskDatabase.getInstance(applicationContext).brainDao()
        val peopleAgent = PeopleAgent(brainDao)
        val legalAgent = LegalAgent(brainDao)

        val topLoops = com.praxis.orbit.companion.PaOpenLoopEngine.getTopLoops(applicationContext, limit = 3)
        val summary = if (topLoops.isNotEmpty()) {
            topLoops.joinToString("\n") { "• ${it.title}${if (it.subtitle.isNotBlank()) " — ${it.subtitle}" else ""}" }
        } else {
            val birthdays = peopleAgent.getUpcomingBirthdays()
            val neglected = peopleAgent.getNeglectedContacts()
            val postponed = brainDao.getActivePostponements(limit = 5).filter { it.postponeCount >= 2 }
            val documents = legalAgent.getActiveObligations()
            formatBriefingNotification(
                birthdaysCount = birthdays.size,
                neglectedCount = neglected.size,
                unpaidBillsCount = 0,
                legalCount = documents.size,
                postponedCount = postponed.size
            )
        } ?: return Result.success()

        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Orbit Daily Briefing", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }

        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(if (topLoops.isNotEmpty()) "Orbit PA — ${topLoops.size} ready" else "Orbit Daily Briefing")
            .setContentText(summary.lineSequence().firstOrNull().orEmpty())
            .setStyle(NotificationCompat.BigTextStyle().bigText(summary))
            .setAutoCancel(true)
            .build()

        manager.notify(NOTIFICATION_ID, notification)
        return Result.success()
    }

    companion object {
        const val CHANNEL_ID = "orbit_daily_briefing"
        const val NOTIFICATION_ID = 4001

        fun formatBriefingNotification(
            birthdaysCount: Int,
            neglectedCount: Int,
            unpaidBillsCount: Int,
            legalCount: Int,
            postponedCount: Int = 0
        ): String? {
            val parts = mutableListOf<String>()
            if (birthdaysCount > 0) parts += "$birthdaysCount upcoming birthday(s)"
            if (neglectedCount > 0) parts += "$neglectedCount friend(s) to catch up with"
            if (unpaidBillsCount > 0) parts += "$unpaidBillsCount pending bill(s)"
            if (postponedCount > 0) parts += "$postponedCount postponed task(s)"
            if (legalCount > 0) parts += "$legalCount active document deadline(s)"
            if (parts.isEmpty()) return null
            return "You have ${parts.joinToString(", ")}."
        }
    }
}

object ProactiveBriefingScheduler {
    private const val UNIQUE_WORK_NAME = "orbit_proactive_daily_briefing"

    fun scheduleDaily(context: Context) {
        val request = PeriodicWorkRequestBuilder<ProactiveBriefingWorker>(24L, TimeUnit.HOURS)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }
}
