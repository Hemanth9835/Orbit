package com.praxis.orbit.input

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

sealed interface VoiceEvent {
    data object ListeningStarted : VoiceEvent
    data class PartialTranscript(val text: String) : VoiceEvent
    data object Processing : VoiceEvent
    data class FinalTranscript(
        val text: String,
        val alternatives: List<String> = emptyList(),
        val confidence: Float? = null,
        val lastVoiceNs: Long? = null
    ) : VoiceEvent
    data class OfflineUnavailable(val message: String) : VoiceEvent
    data class Error(val message: String) : VoiceEvent
    data object Stopped : VoiceEvent
}

interface VoiceInputController {
    fun startListening(onEvent: (VoiceEvent) -> Unit)
    fun stopListening()
    fun release()
}

/**
 * Privacy-first Android speech input controller.
 * Only uses on-device speech recognition (API 31+); never falls back silently to cloud audio upload.
 */
class SpeechInputManager(
    private val context: Context
) : VoiceInputController {

    companion object {
        const val NO_SPEECH_TIMEOUT_MS = 6_500L
        const val PARTIAL_SILENCE_STOP_MS = 1_600L
        const val MAX_UTTERANCE_MS = 18_000L
        const val STOP_WATCHDOG_MS = 1_500L

        internal fun shouldFallbackToWhisper(
            errorCode: Int,
            partials: Int,
            maxRmsDb: Float,
            heardSpeech: Boolean
        ): Boolean {
            if (errorCode in setOf(
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                    SpeechRecognizer.ERROR_SERVER,
                    SpeechRecognizer.ERROR_CLIENT,
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                    SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                    SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
                    SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT,
                    SpeechRecognizer.ERROR_AUDIO,
                    11 // SpeechRecognizer.ERROR_SERVER_DISCONNECTED (API 31+)
                )
            ) {
                return true
            }
            // Google's on-device AiAi recognizer can get wedged returning ERROR_NO_MATCH with
            // zero RMS callbacks and zero partials (even when heardSpeech=true). Fall back to
            // local AudioRecord + Silero VAD + Whisper so voice never stays dead.
            return errorCode == SpeechRecognizer.ERROR_NO_MATCH &&
                partials == 0 &&
                (maxRmsDb <= -9.9f || heardSpeech)
        }

        internal fun shouldSalvagePartialOnError(errorCode: Int, lastPartial: String): Boolean {
            if (lastPartial.isBlank()) return false
            return errorCode == SpeechRecognizer.ERROR_NO_MATCH ||
                errorCode == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                errorCode == SpeechRecognizer.ERROR_CLIENT ||
                errorCode == SpeechRecognizer.ERROR_RECOGNIZER_BUSY
        }
    }

    private var recognizer: SpeechRecognizer? = null
    private var listenerCallback: ((VoiceEvent) -> Unit)? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var stopWatchdog: Runnable? = null
    private var noSpeechTimer: Runnable? = null
    private var partialSilenceTimer: Runnable? = null
    private var maxTurnTimer: Runnable? = null

    private var turnStartedAtMs: Long = 0L
    private var heardSpeech: Boolean = false
    private var partialCount: Int = 0
    private var lastPartialText: String = ""
    private var maxRmsDb: Float = -10f
    private var activeMode: String = "NONE"
    private var activeLangTag: String = "en-IN"
    private var activeBiasingCount: Int = 0
    private var finalDelivered: Boolean = false
    private var stopRequested: Boolean = false

    var allowNetworkStreaming: Boolean = false
    var onRmsChangedListener: ((Float) -> Unit)? = null
    var onBeginningOfSpeechListener: (() -> Unit)? = null

    override fun startListening(onEvent: (VoiceEvent) -> Unit) {
        listenerCallback = onEvent

        val useOnDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

        val useStreamingFallback = !useOnDevice &&
            allowNetworkStreaming &&
            SpeechRecognizer.isRecognitionAvailable(context)

        if (!useOnDevice && !useStreamingFallback) {
            onEvent(
                VoiceEvent.OfflineUnavailable(
                    "On-device offline speech pack is not available; switching to local Whisper fallback."
                )
            )
            return
        }

        releaseRecognizerOnly()

        val activeRecognizer = if (useOnDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        } else {
            SpeechRecognizer.createSpeechRecognizer(context)
        }
        recognizer = activeRecognizer
        activeRecognizer.setRecognitionListener(createRecognitionListener())

        val sysLocale = Locale.getDefault()
        val sysTag = sysLocale.toLanguageTag()
        val tzId = java.util.TimeZone.getDefault().id
        val isIndianContext = sysTag.equals("en-IN", ignoreCase = true) ||
            tzId == "Asia/Kolkata" || tzId == "Asia/Calcutta"
        val langTag = when {
            isIndianContext -> "en-IN"
            sysTag.startsWith("en", ignoreCase = true) -> sysTag
            else -> "en-IN"
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, langTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, langTag)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            if (useOnDevice) {
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            }
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1250L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1000L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val contactTerms = ContactHotwordsManager.getBiasingStrings(context)
                activeBiasingCount = contactTerms.size
                if (contactTerms.isNotEmpty()) {
                    putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, contactTerms)
                }
            } else {
                activeBiasingCount = 0
            }
        }

        turnStartedAtMs = System.currentTimeMillis()
        heardSpeech = false
        partialCount = 0
        lastPartialText = ""
        maxRmsDb = -10f
        activeMode = if (useOnDevice) "ON_DEVICE" else "STREAMING"
        activeLangTag = langTag
        finalDelivered = false
        stopRequested = false

        try {
            activeRecognizer.startListening(intent)
            scheduleTurnTimers()
            com.praxis.orbit.telemetry.OrbitEvalLogger.log(
                context,
                "ASR_START | mode=$activeMode | lang=$activeLangTag | biasing=$activeBiasingCount"
            )
            onEvent(VoiceEvent.ListeningStarted)
        } catch (ex: SecurityException) {
            releaseRecognizerOnly()
            onEvent(VoiceEvent.Error("Microphone access was denied by the system."))
        } catch (ex: Exception) {
            releaseRecognizerOnly()
            onEvent(VoiceEvent.OfflineUnavailable("Streaming speech recognizer failed to start."))
        }
    }

    override fun stopListening() {
        val active = recognizer
        if (active == null) {
            cancelAllTimers()
            deliverSalvageOrStopped("stop_no_recognizer")
            return
        }
        if (stopRequested) return
        stopRequested = true
        cancelTurnTimers()
        listenerCallback?.invoke(VoiceEvent.Processing)
        try {
            // Let RecognitionListener.onResults / onError deliver the final transcript,
            // but guard against vendor SpeechRecognizer hanging indefinitely after stopListening().
            active.stopListening()
            scheduleStopWatchdog()
        } catch (_: Exception) {
            val savedPartial = lastPartialText.trim()
            releaseRecognizerOnly()
            deliverSalvageOrStopped("stop_exception", savedPartial)
        }
    }

    private fun scheduleTurnTimers() {
        cancelTurnTimers()
        val noSpeech = Runnable {
            if (!finalDelivered && !stopRequested && !heardSpeech && lastPartialText.isBlank()) {
                logDiag("ASR_AUTO_STOP", "reason=no_speech_timeout")
                stopListening()
            }
        }
        val maxTurn = Runnable {
            if (!finalDelivered && !stopRequested) {
                logDiag("ASR_AUTO_STOP", "reason=max_turn_cap")
                stopListening()
            }
        }
        noSpeechTimer = noSpeech
        maxTurnTimer = maxTurn
        mainHandler.postDelayed(noSpeech, NO_SPEECH_TIMEOUT_MS)
        mainHandler.postDelayed(maxTurn, MAX_UTTERANCE_MS)
    }

    private fun resetPartialSilenceTimer() {
        partialSilenceTimer?.let { mainHandler.removeCallbacks(it) }
        noSpeechTimer?.let { mainHandler.removeCallbacks(it) }
        noSpeechTimer = null
        val silenceStop = Runnable {
            if (!finalDelivered && !stopRequested && lastPartialText.isNotBlank()) {
                logDiag("ASR_AUTO_STOP", "reason=partial_silence")
                stopListening()
            }
        }
        partialSilenceTimer = silenceStop
        mainHandler.postDelayed(silenceStop, PARTIAL_SILENCE_STOP_MS)
    }

    private fun scheduleStopWatchdog() {
        cancelStopWatchdog()
        val watchdog = Runnable {
            if (recognizer != null && !finalDelivered) {
                val savedPartial = lastPartialText.trim()
                logDiag("ASR_STOP_WATCHDOG", "salvaged=${savedPartial.isNotEmpty()}")
                releaseRecognizerOnly()
                deliverSalvageOrStopped("watchdog", savedPartial)
            }
        }
        stopWatchdog = watchdog
        mainHandler.postDelayed(watchdog, STOP_WATCHDOG_MS)
    }

    private fun deliverSalvageOrStopped(reason: String, savedPartial: String = lastPartialText.trim()) {
        if (finalDelivered) return
        if (savedPartial.isNotEmpty()) {
            finalDelivered = true
            logDiag("ASR_SALVAGE", "reason=$reason | text=\"$savedPartial\"")
            listenerCallback?.invoke(
                VoiceEvent.FinalTranscript(
                    text = savedPartial,
                    alternatives = listOf(savedPartial),
                    confidence = null
                )
            )
        } else {
            listenerCallback?.invoke(VoiceEvent.Stopped)
        }
    }

    private fun cancelStopWatchdog() {
        stopWatchdog?.let { mainHandler.removeCallbacks(it) }
        stopWatchdog = null
    }

    private fun cancelTurnTimers() {
        noSpeechTimer?.let { mainHandler.removeCallbacks(it) }
        noSpeechTimer = null
        partialSilenceTimer?.let { mainHandler.removeCallbacks(it) }
        partialSilenceTimer = null
        maxTurnTimer?.let { mainHandler.removeCallbacks(it) }
        maxTurnTimer = null
    }

    private fun cancelAllTimers() {
        cancelTurnTimers()
        cancelStopWatchdog()
    }

    private fun logDiag(tag: String, extra: String) {
        val elapsedMs = if (turnStartedAtMs > 0L) (System.currentTimeMillis() - turnStartedAtMs).coerceAtLeast(0L) else 0L
        val rmsStr = if (maxRmsDb <= -9.9f) "na" else "%.1f".format(Locale.US, maxRmsDb)
        com.praxis.orbit.telemetry.OrbitEvalLogger.log(
            context,
            "$tag | mode=$activeMode | elapsed=${elapsedMs}ms | heard=$heardSpeech | partials=$partialCount | maxRms=$rmsStr | $extra"
        )
    }

    override fun release() {
        releaseRecognizerOnly()
        listenerCallback = null
    }

    private fun releaseRecognizerOnly() {
        cancelAllTimers()
        try {
            recognizer?.destroy()
        } catch (_: Exception) {
            // Ignore teardown errors from vendor speech services.
        } finally {
            recognizer = null
        }
    }

    private fun createRecognitionListener(): RecognitionListener {
        return object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit

            override fun onBeginningOfSpeech() {
                heardSpeech = true
                noSpeechTimer?.let { mainHandler.removeCallbacks(it) }
                noSpeechTimer = null
                onBeginningOfSpeechListener?.invoke()
            }

            override fun onRmsChanged(rmsdB: Float) {
                if (rmsdB > maxRmsDb) maxRmsDb = rmsdB
                onRmsChangedListener?.invoke(rmsdB)
            }

            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                if (!finalDelivered) {
                    cancelTurnTimers()
                    listenerCallback?.invoke(VoiceEvent.Processing)
                    scheduleStopWatchdog()
                }
            }

            override fun onError(error: Int) {
                if (finalDelivered) {
                    releaseRecognizerOnly()
                    return
                }
                val message = mapSpeechError(error)
                val savedPartial = lastPartialText.trim()
                val capturedPartials = partialCount
                val capturedMaxRms = maxRmsDb
                val capturedHeard = heardSpeech
                logDiag("ASR_ERROR", "code=$error | salvaged=${shouldSalvagePartialOnError(error, savedPartial)} | msg=\"$message\"")
                releaseRecognizerOnly()
                if (shouldSalvagePartialOnError(error, savedPartial)) {
                    deliverSalvageOrStopped("error_$error", savedPartial)
                    return
                }
                val shouldTriggerFallback = shouldFallbackToWhisper(
                    errorCode = error,
                    partials = capturedPartials,
                    maxRmsDb = capturedMaxRms,
                    heardSpeech = capturedHeard
                )
                if (shouldTriggerFallback) {
                    listenerCallback?.invoke(VoiceEvent.OfflineUnavailable(message))
                } else {
                    listenerCallback?.invoke(VoiceEvent.Error(message))
                }
            }

            override fun onResults(results: Bundle?) {
                if (finalDelivered) {
                    releaseRecognizerOnly()
                    return
                }
                val allBeams = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    .orEmpty()
                    .map { it.replace(Regex("""[\\/]+(?=\s|$)"""), "").trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .take(3)
                val confidenceScores = results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
                // Android SpeechRecognizer reports 0.0f when confidence is unavailable; only accept > 0.0f
                val topConfidence = confidenceScores
                    ?.firstOrNull()
                    ?.takeIf { it > 0.0f && it <= 1.0f }

                val transcript = allBeams.firstOrNull().orEmpty()
                val savedPartial = lastPartialText.trim()

                releaseRecognizerOnly()
                if (transcript.isNotEmpty()) {
                    finalDelivered = true
                    if (allBeams.size > 1 || topConfidence != null) {
                        com.praxis.orbit.telemetry.OrbitEvalLogger.log(
                            context,
                            "ASR_N_BEST | conf=${topConfidence?.let { "%.2f".format(Locale.US, it) } ?: "na"} | beams=${allBeams.joinToString(" || ")}"
                        )
                    }
                    logDiag("ASR_OK", "beams=${allBeams.size}")
                    listenerCallback?.invoke(
                        VoiceEvent.FinalTranscript(
                            text = transcript,
                            alternatives = allBeams,
                            confidence = topConfidence
                        )
                    )
                } else if (savedPartial.isNotEmpty()) {
                    deliverSalvageOrStopped("empty_results", savedPartial)
                } else {
                    listenerCallback?.invoke(VoiceEvent.Error("No speech was detected. Try again or type your task."))
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (partial.isNotEmpty()) {
                    heardSpeech = true
                    partialCount += 1
                    val changed = partial != lastPartialText
                    lastPartialText = partial
                    if (changed && !stopRequested) {
                        resetPartialSilenceTimer()
                    }
                    listenerCallback?.invoke(VoiceEvent.PartialTranscript(partial))
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        }
    }

    private fun mapSpeechError(code: Int): String {
        return when (code) {
            SpeechRecognizer.ERROR_AUDIO -> "Microphone audio error. Check that no other app is recording."
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is required for voice input."
            SpeechRecognizer.ERROR_NO_MATCH -> "Didn't catch that. Please try speaking again or type your task."
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Listening timed out with no speech detected."
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer is busy. Please wait a moment and retry."
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "Current language is not available for offline speech recognition."
            SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT -> "Unable to verify offline speech support on this device."
            else -> "Voice recognition failed (code $code). Please use text input."
        }
    }
}
