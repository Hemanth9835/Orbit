package com.praxis.orbit.modelmanager

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType as WorkNetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.praxis.orbit.input.SherpaAsrDownloader
import com.praxis.orbit.personalization.UserPreferencesStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Silent Background Brain Sync Worker:
 * Prepares Whisper base.en fallback (153 MB) + Gemma 4 E4B GPU (3.12 GB) quietly in the background
 * while fresh users explore Orbit's instant starter missions and cross-app tools.
 */
class BackgroundBrainSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val prefs = UserPreferencesStore(applicationContext).preferencesFlow.first()
        if (prefs.strictOfflineMode) {
            return Result.failure(workDataOf(KEY_STATUS to "Paused in Strict Offline mode"))
        }

        val asrDir = SherpaAsrDownloader.asrDir(applicationContext.filesDir)
        val brainDir = File(applicationContext.filesDir, "litert_gpu")

        runCatching { setForeground(createForegroundInfo(0, "Preparing private Orbit voice & brain...")) }

        return withContext(Dispatchers.IO) {
            // Stage 1: Whisper base.en offline fallback + Silero Neural VAD (if missing)
            if (!SherpaAsrDownloader.isReady(asrDir)) {
                setProgress(workDataOf(KEY_PROGRESS to 2, KEY_STATUS to "Preparing offline voice pack..."))
                val asrRes = SherpaAsrDownloader.downloadZipformerEn(asrDir) { msg ->
                    setProgressAsync(workDataOf(KEY_PROGRESS to 5, KEY_STATUS to msg))
                }
                if (asrRes.isFailure) {
                    return@withContext Result.retry()
                }
            } else if (!SherpaAsrDownloader.hasSileroVad(asrDir)) {
                SherpaAsrDownloader.ensureSileroVad(asrDir)
            }

            // Stage 1B: Neural MiniLM INT8 Dense Embedder (~22.8 MB) for semantic vault & graph retrieval
            val embedderDir = com.praxis.orbit.memory.NeuralMiniLmEmbedder.embedderDir(applicationContext.filesDir)
            if (!com.praxis.orbit.memory.NeuralMiniLmEmbedder.isReady(embedderDir)) {
                com.praxis.orbit.memory.NeuralMiniLmEmbedder.downloadIfNeeded(embedderDir)
            }

            // Stage 1C: Sherpa-ONNX Neural VITS TTS (~41 MB, 3 flat files) for natural offline speech
            val ttsDir = com.praxis.orbit.voice.SherpaNeuralTtsEngine.ttsDir(applicationContext.filesDir)
            if (!com.praxis.orbit.voice.SherpaNeuralTtsEngine.isReady(ttsDir)) {
                com.praxis.orbit.voice.SherpaNeuralTtsEngine.downloadIfNeeded(ttsDir)
            }

            // Stage 2: Selected Gemma 4 tier (E4B full depth or E2B instant-voice fallback)
            val desiredTier = Gemma4GpuTier.fromId(prefs.preferredModelTier)
            if (!LiteRtModelDownloader.hasTierInstalled(brainDir, desiredTier)) {
                var lastPct = -1
                val brainRes = LiteRtModelDownloader.downloadGemma4Gpu(brainDir, desiredTier) { msg ->
                    val pctMatch = Regex("""(\d{1,3})%""").find(msg)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    if (pctMatch != null && pctMatch != lastPct) {
                        lastPct = pctMatch
                        val scaledPct = (6 + (pctMatch * 94) / 100).coerceIn(6, 99)
                        setProgressAsync(workDataOf(KEY_PROGRESS to scaledPct, KEY_STATUS to "Syncing deep brain: $scaledPct%"))
                        runCatching {
                            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                            nm.notify(NOTIF_ID, buildNotification(scaledPct, "Syncing Orbit's private brain ($scaledPct%)"))
                        }
                    }
                }
                if (brainRes.isFailure) {
                    return@withContext if (runAttemptCount < 3) Result.retry()
                    else Result.failure(workDataOf(KEY_STATUS to "Brain sync paused — tap Retry when on Wi-Fi."))
                }
            }

            setProgress(workDataOf(KEY_PROGRESS to 100, KEY_STATUS to "Deep Brain Ready ✓"))
            Result.success(workDataOf(KEY_PROGRESS to 100, KEY_STATUS to "Deep Brain Ready ✓"))
        }
    }

    private fun createForegroundInfo(pct: Int, status: String): ForegroundInfo {
        ensureChannel()
        val notification = buildNotification(pct, status)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIF_ID, notification)
        }
    }

    private fun buildNotification(pct: Int, status: String) =
        NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Orbit Private Brain Sync")
            .setContentText(status)
            .setOngoing(pct in 0..99)
            .setProgress(100, pct.coerceIn(0, 100), pct == 0)
            .setOnlyAlertOnce(true)
            .build()

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Orbit Brain Sync", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    companion object {
        const val WORK_NAME = "orbit_background_e4b_sync"
        const val KEY_PROGRESS = "brain_sync_pct"
        const val KEY_STATUS = "brain_sync_status"
        private const val CHANNEL_ID = "orbit_brain_sync"
        private const val NOTIF_ID = 4401

        fun enqueue(context: Context, allowCellular: Boolean = false, replaceExisting: Boolean = false) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(if (allowCellular) WorkNetworkType.CONNECTED else WorkNetworkType.UNMETERED)
                .setRequiresStorageNotLow(true)
                .build()
            val req = OneTimeWorkRequestBuilder<BackgroundBrainSyncWorker>()
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(
                    WORK_NAME,
                    if (allowCellular || replaceExisting) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                    req
                )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_NAME)
        }
    }
}
