package com.praxis.orbit.ui

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.praxis.orbit.MainActivity
import com.praxis.orbit.R

/**
 * 1-second Home-Screen Omnibox Widget:
 * Launches Orbit directly into Ask, Voice capture, or Camera OCR with 0 background polling.
 */
class OrbitOmniboxWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        for (appWidgetId in appWidgetIds) {
            val views = RemoteViews(context.packageName, R.layout.orbit_omnibox_widget)
            views.setOnClickPendingIntent(R.id.widget_ask_btn, buildLaunchIntent(context, "ask", 101))
            views.setOnClickPendingIntent(R.id.widget_voice_btn, buildLaunchIntent(context, "voice", 102))
            views.setOnClickPendingIntent(R.id.widget_camera_btn, buildLaunchIntent(context, "camera", 103))
            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }

    private fun buildLaunchIntent(context: Context, action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_WIDGET_ACTION, action)
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    companion object {
        const val EXTRA_WIDGET_ACTION = "orbit_widget_action"
    }
}
