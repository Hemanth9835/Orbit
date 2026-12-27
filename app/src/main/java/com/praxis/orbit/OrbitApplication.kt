package com.praxis.orbit

import android.app.Application
import android.content.ComponentCallbacks2
import android.os.StrictMode
import com.praxis.orbit.call.OrbitCallScheduler
import com.praxis.orbit.companion.CounterfactualNightWorker
import com.praxis.orbit.ingestion.PassiveIngestionWorker
import com.praxis.orbit.memory.NeuralMiniLmEmbedder
import com.praxis.orbit.perception.OcrPerceptionService
import com.praxis.orbit.performance.MemoryPressureMonitor
import com.praxis.orbit.productivity.ProactiveBriefingScheduler
import com.praxis.orbit.voice.SherpaNeuralTtsEngine
import dagger.hilt.android.HiltAndroidApp

/**
 * Root Application entry point for ORBIT.
 * Initializes Hilt DI, enforces StrictMode in debug builds, monitors OS memory pressure
 * to release idle perception clients on 4 GB devices, and registers periodic background workers.
 */
@HiltAndroidApp
class OrbitApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            enableDebugStrictMode()
        }
        ProactiveBriefingScheduler.scheduleDaily(this)
        PassiveIngestionWorker.schedulePeriodic(this)
        CounterfactualNightWorker.scheduleNightly(this)
        com.praxis.orbit.vault.GalleryDocumentIndexer.schedulePeriodic(this)
        OrbitCallScheduler.syncDailySchedulesAsync(this)
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val criticalTrim = level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
        val uiHidden = level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        val snapshot = MemoryPressureMonitor.capture(this)
        if (criticalTrim || uiHidden || MemoryPressureMonitor.shouldUnloadIdleModel(snapshot)) {
            OcrPerceptionService.closeClients()
            SherpaNeuralTtsEngine.releaseAllIdle()
            NeuralMiniLmEmbedder.releaseAllActive()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        OcrPerceptionService.closeClients()
        SherpaNeuralTtsEngine.releaseAllIdle()
        NeuralMiniLmEmbedder.releaseAllActive()
    }

    private fun enableDebugStrictMode() {
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy.Builder()
                .detectDiskReads()
                .detectDiskWrites()
                .detectNetwork()
                .penaltyLog()
                .build()
        )
        StrictMode.setVmPolicy(
            StrictMode.VmPolicy.Builder()
                .detectLeakedSqlLiteObjects()
                .detectLeakedClosableObjects()
                .detectActivityLeaks()
                .penaltyLog()
                .build()
        )
    }
}
