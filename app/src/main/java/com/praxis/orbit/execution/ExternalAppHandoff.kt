package com.praxis.orbit.execution

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings

/**
 * Category C External App Handoffs & Category B System Panels:
 * Gallery/Viewer, Phone Dialer, Maps Navigation, Settings Panels, Messaging/WhatsApp,
 * Installed App Launcher, and Media Play-From-Search.
 */
object ExternalAppHandoff {

    fun openContentInViewer(
        context: Context,
        contentUri: Uri,
        mimeType: String
    ): ActionExecutionResult {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startSafe(context, intent, "Opened original item in external app.", "No installed app can open $mimeType.")
    }

    fun openDialer(
        context: Context,
        phoneNumber: String
    ): ActionExecutionResult {
        val intent = Intent(Intent.ACTION_DIAL).apply {
            data = Uri.parse("tel:${Uri.encode(phoneNumber.trim())}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startSafe(context, intent, "Opened Dialer for $phoneNumber.", "No Phone Dialer app found.")
    }

    fun openNavigation(
        context: Context,
        destinationQuery: String
    ): ActionExecutionResult {
        val cleaned = destinationQuery.trim()
        if (cleaned.isBlank()) return ActionExecutionResult.Unavailable("Destination is missing.")
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(cleaned)}")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startSafe(context, intent, "Opened Maps for \"$cleaned\".", "No Maps or navigation app found.")
    }

    fun openDeviceSetting(
        context: Context,
        rawQuery: String
    ): ActionExecutionResult {
        val lower = rawQuery.lowercase()
        val action = when {
            lower.contains("wi-fi") || lower.contains("wifi") || lower.contains("internet") -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Settings.Panel.ACTION_INTERNET_CONNECTIVITY
                } else {
                    Settings.ACTION_WIFI_SETTINGS
                }
            }
            lower.contains("bluetooth") -> Settings.ACTION_BLUETOOTH_SETTINGS
            lower.contains("sound") || lower.contains("volume") -> Settings.ACTION_SOUND_SETTINGS
            lower.contains("display") || lower.contains("brightness") -> Settings.ACTION_DISPLAY_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        val intent = Intent(action).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        return startSafe(context, intent, "Opened device settings.", "Unable to open device settings.")
    }

    fun launchInstalledAppByName(
        context: Context,
        appNameQuery: String
    ): ActionExecutionResult {
        val target = appNameQuery.lowercase().trim()
        if (target.isBlank()) return ActionExecutionResult.Unavailable("App name is missing.")

        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(mainIntent, 0)
        val matched = apps.firstOrNull { info ->
            val label = info.loadLabel(pm).toString().lowercase()
            label.contains(target) || target.contains(label)
        } ?: return ActionExecutionResult.Unavailable("No installed app matching \"$appNameQuery\" found.")

        val launchIntent = pm.getLaunchIntentForPackage(matched.activityInfo.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } ?: return ActionExecutionResult.Unavailable("Cannot launch ${matched.loadLabel(pm)}.")

        return startSafe(context, launchIntent, "Opened ${matched.loadLabel(pm)}.", "Failed to launch app.")
    }

    fun openMediaSearch(
        context: Context,
        mediaQuery: String
    ): ActionExecutionResult {
        val cleaned = mediaQuery.trim()
        val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
            putExtra(android.app.SearchManager.QUERY, cleaned)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startSafe(context, intent, "Requested media playback for \"$cleaned\".", "No media player supports voice/search playback.")
    }

    fun openEmailComposer(
        context: Context,
        recipient: String = "",
        subject: String = "",
        body: String = ""
    ): ActionExecutionResult {
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:${Uri.encode(recipient)}")
            if (subject.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, subject)
            if (body.isNotBlank()) putExtra(Intent.EXTRA_TEXT, body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startSafe(context, intent, "Opened Email composer.", "No email app found on this device.")
    }

    private fun startSafe(
        context: Context,
        intent: Intent,
        successMsg: String,
        notFoundMsg: String
    ): ActionExecutionResult {
        return try {
            context.startActivity(intent)
            ActionExecutionResult.Launched(successMsg)
        } catch (_: ActivityNotFoundException) {
            ActionExecutionResult.Unavailable(notFoundMsg)
        } catch (se: SecurityException) {
            ActionExecutionResult.Unavailable("Access denied: ${se.message}")
        }
    }
}
