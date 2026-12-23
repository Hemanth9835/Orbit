package com.praxis.orbit.ingestion

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.Process
import java.time.Instant
import java.time.ZoneId

data class DailyRoutineSnapshot(
    val firstActiveHour: Int,
    val lastActiveHour: Int,
    val topPackage: String?
)

/**
 * Lightweight UsageStats collector (zero background polling).
 * Reads only the last 24h of UsageEvents when PACKAGE_USAGE_STATS is granted.
 */
object UsageRoutineCollector {

    fun hasUsageAccess(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun collectLast24h(context: Context, nowMs: Long = System.currentTimeMillis()): DailyRoutineSnapshot? {
        if (!hasUsageAccess(context)) return null
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        val startMs = nowMs - 86_400_000L
        val events = usm.queryEvents(startMs, nowMs) ?: return null

        var firstTs = Long.MAX_VALUE
        var lastTs = Long.MIN_VALUE
        val pkgCounts = mutableMapOf<String, Int>()
        val event = UsageEvents.Event()

        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) {
                if (event.timeStamp < firstTs) firstTs = event.timeStamp
                if (event.timeStamp > lastTs) lastTs = event.timeStamp
                val pkg = event.packageName ?: continue
                if (!pkg.contains("launcher") && pkg != context.packageName) {
                    pkgCounts[pkg] = (pkgCounts[pkg] ?: 0) + 1
                }
            }
        }

        if (firstTs == Long.MAX_VALUE || lastTs == Long.MIN_VALUE) return null
        val zone = ZoneId.systemDefault()
        val firstHour = Instant.ofEpochMilli(firstTs).atZone(zone).hour
        val lastHour = Instant.ofEpochMilli(lastTs).atZone(zone).hour
        val topPkg = pkgCounts.maxByOrNull { it.value }?.key
        return DailyRoutineSnapshot(firstHour, lastHour, topPkg)
    }
}
