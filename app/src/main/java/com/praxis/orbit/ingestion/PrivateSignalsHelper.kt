package com.praxis.orbit.ingestion

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.praxis.orbit.call.OrbitCallScheduler
import com.praxis.orbit.data.TaskDatabase
import com.praxis.orbit.vault.ConfidentialVaultService
import com.praxis.orbit.vault.GalleryDocumentIndexer
import java.util.Locale

data class OemGuidance(
    val brandLabel: String,
    val steps: List<String>
)

data class NotificationAppOption(
    val key: String,
    val label: String,
    val packages: Set<String>
)

data class PrivateSignalStatus(
    val notificationAccessEnabled: Boolean,
    val exactAlarmsReady: Boolean,
    val batteryUnrestricted: Boolean,
    val galleryAccessGranted: Boolean,
    val pdfFolderConnected: Boolean,
    val smsAccessGranted: Boolean,
    val callLogAccessGranted: Boolean
) {
    val coreReadyCount: Int
        get() = listOf(
            notificationAccessEnabled,
            exactAlarmsReady,
            batteryUnrestricted,
            galleryAccessGranted,
            pdfFolderConnected
        ).count { it }
}

/**
 * Multi-OEM Private Signals Setup Helper (optimized for manual sideload APK testing
 * across Xiaomi/HyperOS, Samsung, OnePlus/Oppo/Realme, Vivo, and Pixel devices).
 *
 * Manages:
 * - Live readiness checks for Notification Access, Exact Alarms, Battery Unrestricted,
 *   Gallery OCR, and optional sideload-only SMS & Call Log backfill.
 * - Manufacturer-specific sideload setup tips (including Android 13–16 "Allow restricted settings").
 * - Per-app notification allowlist enforced synchronously inside [OrbitNotificationListenerService].
 * - Instant local "Aha!" discoveries from encrypted Brain v9.
 */
object PrivateSignalsHelper {

    private const val PREFS_NAME = "orbit_private_signal_prefs"
    private const val KEY_DISABLED_APPS = "disabled_notification_app_keys"

    val APP_OPTIONS: List<NotificationAppOption> = listOf(
        NotificationAppOption("whatsapp", "WhatsApp", setOf("com.whatsapp", "com.whatsapp.w4b")),
        NotificationAppOption("gmail", "Gmail", setOf("com.google.android.gm")),
        NotificationAppOption("messages", "Messages / SMS", setOf("com.google.android.apps.messaging", "com.android.mms")),
        NotificationAppOption("slack", "Slack", setOf("com.Slack")),
        NotificationAppOption("teams", "Teams", setOf("com.microsoft.teams")),
        NotificationAppOption("telegram", "Telegram", setOf("org.telegram.messenger")),
        NotificationAppOption("phone", "Phone / Missed Calls", setOf("com.google.android.dialer", "com.android.contacts", "com.android.incallui"))
    )

    fun captureStatus(context: Context): PrivateSignalStatus {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val batteryFree = runCatching { pm?.isIgnoringBatteryOptimizations(context.packageName) == true }
            .getOrDefault(false)
        val smsOk = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
        val callLogOk = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED
        return PrivateSignalStatus(
            notificationAccessEnabled = OrbitNotificationListenerService.isNotificationAccessEnabled(context),
            exactAlarmsReady = OrbitCallScheduler.canScheduleExactAlarms(context),
            batteryUnrestricted = batteryFree,
            galleryAccessGranted = GalleryDocumentIndexer.hasMediaPermission(context),
            pdfFolderConnected = GalleryDocumentIndexer.hasPdfTreePermission(context),
            smsAccessGranted = smsOk,
            callLogAccessGranted = callLogOk
        )
    }

    fun getOemGuidance(manufacturer: String = Build.MANUFACTURER.orEmpty()): OemGuidance {
        val m = manufacturer.trim().lowercase(Locale.ROOT)
        return when {
            m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") -> OemGuidance(
                brandLabel = "Xiaomi / HyperOS / MIUI",
                steps = listOf(
                    "Sideload APK tip: Open App info → tap ⋮ (top-right) → Allow restricted settings before toggling Notification access.",
                    "Set Battery saver → No restrictions and turn Autostart ON so 12:00 PM reminders wake and ring on time."
                )
            )
            m.contains("samsung") -> OemGuidance(
                brandLabel = "Samsung One UI",
                steps = listOf(
                    "If Notification access is greyed out, open App info → ⋮ → Allow restricted settings first.",
                    "Set Battery → Unrestricted and keep Orbit out of Sleeping / Deep sleeping apps."
                )
            )
            m.contains("oneplus") || m.contains("oppo") || m.contains("realme") -> OemGuidance(
                brandLabel = "OnePlus / Oppo / Realme",
                steps = listOf(
                    "If Notification access is greyed out, open App info → ⋮ → Allow restricted settings first.",
                    "Enable Auto-launch / Allow background activity so locked-screen calls ring exactly on time."
                )
            )
            m.contains("vivo") || m.contains("iqoo") -> OemGuidance(
                brandLabel = "Vivo / iQOO",
                steps = listOf(
                    "If Notification access is greyed out, open App info → ⋮ → Allow restricted settings first.",
                    "Allow Autostart and High background power usage so reminders don't stall when screen is off."
                )
            )
            else -> OemGuidance(
                brandLabel = "Android (Pixel / Stock)",
                steps = listOf(
                    "For manual APK installs on Android 13–16: App info → ⋮ → Allow restricted settings before toggling Notification access.",
                    "Keep Battery set to Unrestricted and Alarms & reminders allowed for exact-second calls."
                )
            )
        }
    }

    fun getDisabledAppKeys(context: Context): Set<String> {
        return runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getStringSet(KEY_DISABLED_APPS, emptySet())
                ?.toSet()
                .orEmpty()
        }.getOrDefault(emptySet())
    }

    fun setAppEnabled(context: Context, appKey: String, enabled: Boolean) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val current = prefs.getStringSet(KEY_DISABLED_APPS, emptySet())?.toMutableSet() ?: mutableSetOf()
        if (enabled) current.remove(appKey) else current.add(appKey)
        prefs.edit().putStringSet(KEY_DISABLED_APPS, current).apply()
    }

    fun isPackageAllowed(context: Context, packageName: String): Boolean {
        val disabled = getDisabledAppKeys(context)
        return isPackageAllowedForDisabledSet(packageName, disabled)
    }

    internal fun isPackageAllowedForDisabledSet(packageName: String, disabledKeys: Set<String>): Boolean {
        if (disabledKeys.isEmpty()) return true
        val matchingOption = APP_OPTIONS.firstOrNull { packageName in it.packages } ?: return true
        return matchingOption.key !in disabledKeys
    }

    fun openAppDetailsSettings(context: Context): Boolean {
        return runCatching {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.isSuccess
    }

    suspend fun buildAhaInsights(context: Context): List<String> {
        val insights = mutableListOf<String>()
        runCatching {
            ConfidentialVaultService.findExpiringDocuments(context, withinDays = 30L).firstOrNull()?.let { doc ->
                val whenStr = if (doc.daysRemaining <= 0) "due/expired" else "in ${doc.daysRemaining}d"
                insights += "Vault expiry: ${doc.title} ($whenStr)"
            }
        }
        OrbitNotificationListenerService.getUrgentSignals(limit = 1).firstOrNull()?.let { sig ->
            insights += sig.summary.take(90)
        }
        runCatching {
            val brainDao = TaskDatabase.getInstance(context).brainDao()
            CallLogAnalyzer.findStaleInnerCircleContacts(brainDao, staleAfterDays = 14L).firstOrNull()?.let { c ->
                insights += "Catch up with ${c.name} (last call ${c.daysSinceLastCall}d ago)"
            }
        }
        if (insights.isEmpty()) {
            val docCount = runCatching { ConfidentialVaultService.getVaultCount(context) }.getOrDefault(0)
            if (docCount > 0) {
                insights += "$docCount encrypted document(s) indexed locally and ready to query."
            }
        }
        return insights.take(3)
    }
}
