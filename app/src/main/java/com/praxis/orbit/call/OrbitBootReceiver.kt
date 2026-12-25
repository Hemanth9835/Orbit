package com.praxis.orbit.call

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.praxis.orbit.companion.CounterfactualNightWorker
import com.praxis.orbit.productivity.ProactiveBriefingScheduler

/**
 * Re-arms all AlarmManager proactive check-ins, reminder calls, and overnight consolidation
 * workers automatically after device reboot or APK upgrade.
 */
class OrbitBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            OrbitCallScheduler.rehydrateAllOnBoot(context)
            CounterfactualNightWorker.scheduleNightly(context)
            ProactiveBriefingScheduler.scheduleDaily(context)
        }
    }
}
