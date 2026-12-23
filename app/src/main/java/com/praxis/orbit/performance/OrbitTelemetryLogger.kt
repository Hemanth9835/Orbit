package com.praxis.orbit.performance

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import com.praxis.orbit.BuildConfig
import java.io.File
import java.time.Instant
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

data class OrbitTurnTelemetry(
    val sessionId: String,
    val turnId: String,
    val inputMode: String,
    val modelName: String,
    val inferenceMs: Long,
    val intent: String,
    val actionType: String? = null,
    val parseValid: Boolean = true,
    val missingFields: List<String> = emptyList(),
    val executionResult: String? = null,
    val errorCategory: String? = null
)

/**
 * Privacy-preserving per-turn JSONL telemetry logger.
 * Writes one JSON object per turn to filesDir/logs/orbit_telemetry_YYYY-MM-DD.jsonl
 * without storing raw user prompts, transcriptions, OCR text, or vault secrets.
 */
object OrbitTelemetryLogger {

    private const val LOG_DIR = "logs"
    private const val RETENTION_DAYS = 7L

    fun logTurn(context: Context, telemetry: OrbitTurnTelemetry) {
        runCatching {
            val logDir = File(context.filesDir, LOG_DIR).apply { mkdirs() }
            pruneOldLogs(logDir)

            val today = LocalDate.now().toString()
            val outFile = File(logDir, "orbit_telemetry_$today.jsonl")
            val json = buildJson(context, telemetry)
            outFile.appendText(json.toString() + "\n", Charsets.UTF_8)
        }
    }

    internal fun buildJson(context: Context?, telemetry: OrbitTurnTelemetry): JSONObject {
        val obj = JSONObject()
        obj.put("timestamp", Instant.now().toString())
        obj.put("device_model", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
        obj.put("android_version", Build.VERSION.RELEASE ?: Build.VERSION.SDK_INT.toString())
        obj.put("abi", Build.SUPPORTED_ABIS?.firstOrNull() ?: "unknown")
        obj.put("app_version", BuildConfig.VERSION_NAME)
        obj.put("build_type", BuildConfig.BUILD_TYPE)

        obj.put("session_id", telemetry.sessionId)
        obj.put("turn_id", telemetry.turnId)
        obj.put("input_mode", telemetry.inputMode)
        obj.put("model_name", telemetry.modelName)
        obj.put("inference_ms", telemetry.inferenceMs)
        obj.put("intent", telemetry.intent)
        obj.put("action_type", telemetry.actionType ?: JSONObject.NULL)
        obj.put("parse_valid", telemetry.parseValid)
        obj.put("missing_fields", JSONArray(telemetry.missingFields))
        obj.put("execution_result", telemetry.executionResult ?: JSONObject.NULL)
        obj.put("error_category", telemetry.errorCategory ?: JSONObject.NULL)

        if (context != null) {
            appendDeviceMetrics(context, obj)
        }
        return obj
    }

    private fun appendDeviceMetrics(context: Context, obj: JSONObject) {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        if (am != null) {
            val memInfo = ActivityManager.MemoryInfo()
            am.getMemoryInfo(memInfo)
            obj.put("physical_ram_mb", memInfo.totalMem / (1024L * 1024L))
        }

        val pssKb = Debug.getPss()
        obj.put("app_total_pss_after_mb", (pssKb / 1024.0).let { kotlin.math.round(it * 10) / 10.0 })
        val nativeAllocMb = Debug.getNativeHeapAllocatedSize() / (1024.0 * 1024.0)
        obj.put("app_native_heap_alloc_after_mb", kotlin.math.round(nativeAllocMb * 10) / 10.0)

        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (batteryIntent != null) {
            val level = batteryIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = batteryIntent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level >= 0 && scale > 0) {
                obj.put("battery_pct", (level * 100) / scale)
            }
            val tempTenths = batteryIntent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)
            if (tempTenths > 0) {
                obj.put("battery_temp_c", tempTenths / 10.0)
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm != null) {
                obj.put("thermal_status", pm.currentThermalStatus)
            }
        }
    }

    private fun pruneOldLogs(logDir: File) {
        val cutoff = LocalDate.now().minusDays(RETENTION_DAYS).toString()
        logDir.listFiles()?.forEach { file ->
            if (file.name.startsWith("orbit_telemetry_") && file.name.endsWith(".jsonl")) {
                val datePart = file.name.removePrefix("orbit_telemetry_").removeSuffix(".jsonl")
                if (datePart < cutoff) {
                    file.delete()
                }
            }
        }
    }
}
