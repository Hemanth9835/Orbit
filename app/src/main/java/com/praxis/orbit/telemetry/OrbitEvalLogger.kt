package com.praxis.orbit.telemetry

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Dual-sink telemetry logger: emits to Android Logcat ("OrbitEval") AND persists to a
 * rolling on-device file (files/orbit_eval.log + orbit_eval.prev.log) so voice, GPU,
 * tool-call, and error traces survive OEM logcat ring-buffer rotation.
 */
object OrbitEvalLogger {

    private const val TAG = "OrbitEval"
    private const val LOG_FILE_NAME = "orbit_eval.log"
    private const val PREV_LOG_FILE_NAME = "orbit_eval.prev.log"
    private const val MAX_BYTES = 512 * 1024L

    private val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "orbit-eval-log").apply { isDaemon = true }
    }

    fun logSpeechResult(context: Context, surface: String, startNs: Long, raw: String, result: String) {
        if (com.praxis.orbit.BuildConfig.APPLICATION_ID != "com.praxis.orbit.stt") return
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        val changed = !raw.trim().equals(result.trim(), ignoreCase = true)
        log(context, "STT_RESULT | surface=$surface | correctionMs=$elapsedMs | changed=$changed")
    }

    fun log(context: Context, message: String) {
        Log.d(TAG, message)
        enqueueWrite(context, "D", message, flushSync = false)
    }

    fun logWarn(context: Context, message: String) {
        Log.w(TAG, message)
        enqueueWrite(context, "W", message, flushSync = false)
    }

    fun logError(context: Context, message: String, throwable: Throwable? = null) {
        Log.e(TAG, message, throwable)
        val stackSnippet = throwable?.let { err ->
            val topFrames = err.stackTrace.take(3).joinToString(" <- ") { "${it.fileName}:${it.lineNumber}" }
            " | ex=${err.javaClass.simpleName}: ${err.message} | trace=[$topFrames]"
        }.orEmpty()
        enqueueWrite(context, "E", "$message$stackSnippet", flushSync = true)
    }

    private fun enqueueWrite(context: Context, level: String, message: String, flushSync: Boolean) {
        val appCtx = context.applicationContext ?: context
        val logFile = File(appCtx.filesDir, LOG_FILE_NAME)
        val prevFile = File(appCtx.filesDir, PREV_LOG_FILE_NAME)
        val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        val line = "$stamp | $level | $message\n"
        val task = ioExecutor.submit {
            runCatching {
                logFile.parentFile?.mkdirs()
                if (logFile.exists() && logFile.length() > MAX_BYTES) {
                    prevFile.delete()
                    logFile.renameTo(prevFile)
                }
                logFile.appendText(line, Charsets.UTF_8)
            }
        }
        if (flushSync) {
            runCatching { task.get(350L, TimeUnit.MILLISECONDS) }
        }
    }
}
