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
import com.praxis.orbit.BuildConfig
import com.praxis.orbit.benchmark.BenchmarkCandidates
import com.praxis.orbit.personalization.UserPreferencesStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Background-resilient WorkManager model downloader.
 * Survives ViewModel destruction / screen lock, enforces Strict Offline Mode +
 * OkHttp NetworkEgressInterceptor, verifies SHA-256 on Dispatchers.IO, and
 * installs weights atomically.
 */
class ModelDownloadWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val modelId = inputData.getString(KEY_MODEL_ID) ?: return Result.failure()
        val allowMetered = inputData.getBoolean(KEY_ALLOW_METERED, false)
        val candidate = BenchmarkCandidates.findByModelId(modelId)?.manifest
            ?: return Result.failure(workDataOf(KEY_ERROR to "Unknown modelId: $modelId"))

        val prefsStore = UserPreferencesStore(applicationContext)
        val isStrictOffline = prefsStore.preferencesFlow.first().strictOfflineMode
        if (isStrictOffline) {
            return Result.failure(workDataOf(KEY_ERROR to "Blocked by Strict Offline Mode."))
        }

        runCatching { setForeground(createForegroundInfo(candidate.displayName, 0)) }

        val storage = ModelStorage(File(applicationContext.filesDir, "models"))
        val manager = ModelManager(
            storage = storage,
            downloader = ModelDownloader(),
            verifier = ModelVerifier(),
            networkMonitor = AndroidNetworkMonitor(applicationContext),
            metadataStore = DataStoreModelMetadataStore(applicationContext),
            appVersion = BuildConfig.VERSION_NAME,
            strictOfflineProvider = { prefsStore.preferencesFlow.first().strictOfflineMode }
        ).apply {
            setCandidateManifest(candidate)
        }

        return withContext(Dispatchers.IO) {
            when (val outcome = manager.confirmAndStartDownload(allowMetered = allowMetered)) {
                is ModelInstallState.Installed -> {
                    setProgress(workDataOf(KEY_PROGRESS_PERCENT to 100, KEY_MODEL_ID to modelId))
                    Result.success(workDataOf(KEY_MODEL_ID to modelId))
                }
                is ModelInstallState.Paused -> Result.retry()
                is ModelInstallState.Error -> {
                    if (outcome.retryable && runAttemptCount < 2) {
                        Result.retry()
                    } else {
                        Result.failure(workDataOf(KEY_ERROR to outcome.message))
                    }
                }
                else -> Result.failure(workDataOf(KEY_ERROR to "Unexpected download state."))
            }
        }
    }

    private fun createForegroundInfo(modelName: String, progressPercent: Int): ForegroundInfo {
        val channelId = CHANNEL_ID
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.createNotificationChannel(
                NotificationChannel(
                    channelId,
                    "Orbit AI Model Downloads",
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
        val notification = NotificationCompat.Builder(applicationContext, channelId)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Downloading $modelName")
            .setContentText("Verifying private offline AI weights ($progressPercent%)")
            .setProgress(100, progressPercent.coerceIn(0, 100), progressPercent == 0)
            .setOngoing(true)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "orbit_model_download_work"
        const val KEY_MODEL_ID = "model_id"
        const val KEY_ALLOW_METERED = "allow_metered"
        const val KEY_PROGRESS_PERCENT = "progress_percent"
        const val KEY_ERROR = "error_message"
        private const val CHANNEL_ID = "orbit_model_downloads"
        private const val NOTIFICATION_ID = 4102

        fun enqueue(context: Context, manifest: ModelManifest, allowMetered: Boolean) {
            val requiredNetwork = if (allowMetered) {
                WorkNetworkType.CONNECTED
            } else {
                WorkNetworkType.UNMETERED
            }
            val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(requiredNetwork)
                        .setRequiresStorageNotLow(true)
                        .build()
                )
                .setInputData(
                    workDataOf(
                        KEY_MODEL_ID to manifest.modelId,
                        KEY_ALLOW_METERED to allowMetered
                    )
                )
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                request
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(UNIQUE_WORK_NAME)
        }
    }
}
