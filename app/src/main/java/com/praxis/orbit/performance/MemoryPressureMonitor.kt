package com.praxis.orbit.performance

import android.app.ActivityManager
import android.content.Context

data class MemorySnapshot(
    val availableMb: Long,
    val totalMb: Long,
    val isLowMemory: Boolean
)

/**
 * 4 GB budget-device memory & battery guard for M14.
 * Determines when idle SLM weights should be released to preserve system stability.
 */
object MemoryPressureMonitor {

    fun capture(context: Context): MemorySnapshot {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(info)
        return MemorySnapshot(
            availableMb = info.availMem / (1024L * 1024L),
            totalMb = info.totalMem / (1024L * 1024L),
            isLowMemory = info.lowMemory
        )
    }

    fun shouldUnloadIdleModel(snapshot: MemorySnapshot, minAvailableMb: Long = 512L): Boolean {
        return snapshot.isLowMemory || snapshot.availableMb < minAvailableMb
    }
}
