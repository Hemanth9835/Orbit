package com.praxis.orbit.input

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.praxis.orbit.modelmanager.AndroidNetworkMonitor
import com.praxis.orbit.modelmanager.NetworkType
import com.praxis.orbit.telemetry.OrbitEvalLogger
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dual-path Voice Controller (Phase 2):
 * 1. Primary (when !strictOfflineOnly and network != OFFLINE): Android streaming SpeechRecognizer
 *    for instant word-by-word partial transcripts and strong Indian-English/name recognition.
 * 2. Automatic Whisper Offline Fallback (or mandatory when Strict Offline Only is enabled):
 *    SherpaStreamingVoiceController (Whisper base.en INT8, AudioSource.VOICE_RECOGNITION).
 */
class HybridVoiceController(
    private val context: Context,
    private val strictOfflineProvider: () -> Boolean
) : VoiceInputController {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val networkMonitor = AndroidNetworkMonitor(context.applicationContext)
    private val streamingController = SpeechInputManager(context)
    private val whisperController = SherpaStreamingVoiceController(context)
    private val liveEngine = OrbitLiveVoiceEngine.shared(context)

    private val usingLiveEngine = AtomicBoolean(false)
    private val usingWhisperForTurn = AtomicBoolean(false)
    private val stoppedByCaller = AtomicBoolean(false)
    private val voicePrefs = context.applicationContext.getSharedPreferences("orbit_voice_prefs", Context.MODE_PRIVATE)
    @Volatile
    private var streamingCooldownUntilMs: Long = voicePrefs.getLong("streaming_cooldown_until_ms", 0L)

    val guardedCall get() = context.packageName == "com.praxis.orbit.stt" && inCallMode
    val hasVoiceReference get() = whisperController.hasReference
    var inCallMode: Boolean = false
        set(value) {
            if (guardedCall && !value) whisperController.endGuardedCall()
            field = value
        }

    var onRmsChangedListener: ((Float) -> Unit)? = null
        set(value) {
            field = value
            streamingController.onRmsChangedListener = value
            whisperController.onRmsChangedListener = value
            liveEngine.onRmsChangedListener = value
        }

    var onBeginningOfSpeechListener: (() -> Unit)? = null
        set(value) {
            field = value
            streamingController.onBeginningOfSpeechListener = value
            whisperController.onBeginningOfSpeechListener = value
            liveEngine.onBeginningOfSpeechListener = value
        }

    var onBargeInListener: (() -> Unit)? = null
        set(value) {
            field = value
            liveEngine.onBargeInListener = value
        }

    fun isLiveStreamingReady(): Boolean = !guardedCall && liveEngine.isStreamingReady()

    fun warmUpLiveVoice() {
        liveEngine.warmUpAsync()
    }

    fun setOrbitSpeaking(speaking: Boolean) {
        if (usingLiveEngine.get()) {
            liveEngine.setOrbitSpeaking(speaking)
        }
    }

    fun setThinking(thinking: Boolean) {
        if (usingLiveEngine.get()) {
            liveEngine.setThinking(thinking)
        }
    }

    fun closeLiveSession() {
        if (guardedCall) whisperController.pauseGuardedCall()
        usingLiveEngine.set(false)
        liveEngine.stopSession()
    }

    override fun startListening(onEvent: (VoiceEvent) -> Unit) {
        stoppedByCaller.set(false)
        if (guardedCall) {
            usingLiveEngine.set(false)
            usingWhisperForTurn.set(true)
            whisperController.startGuardedCall(onEvent)
            return
        }
        val strictOffline = strictOfflineProvider()
        val networkType = networkMonitor.currentNetworkType()

        // Preferred path: Own-the-mic full-duplex Hybrid (Zipformer streaming + immediate-unload Whisper rescue)
        if (liveEngine.isStreamingReady()) {
            usingLiveEngine.set(true)
            usingWhisperForTurn.set(false)
            val mode = if (inCallMode) LiveVoiceMode.CALL else LiveVoiceMode.RING
            OrbitEvalLogger.log(
                context,
                "HYBRID_ASR | path=LIVE_ZIPFORMER_TWO_STAGE | mode=$mode | whisperReady=${liveEngine.isWhisperReady()} | strict=$strictOffline | net=$networkType"
            )
            liveEngine.startSession(mode) { event ->
                if (event is VoiceEvent.OfflineUnavailable && whisperController.isSherpaReady()) {
                    usingLiveEngine.set(false)
                    usingWhisperForTurn.set(true)
                    OrbitEvalLogger.log(
                        context,
                        "HYBRID_ASR | path=WHISPER_FALLBACK | reason=\"${event.message}\""
                    )
                    whisperController.startListening(onEvent)
                } else {
                    onEvent(event)
                }
            }
            return
        }

        usingLiveEngine.set(false)
        val inStreamingCooldown = System.currentTimeMillis() < streamingCooldownUntilMs
        val preferWhisper = strictOffline ||
            ((networkType == NetworkType.OFFLINE || inStreamingCooldown) && whisperController.isSherpaReady())

        if (preferWhisper) {
            usingWhisperForTurn.set(true)
            OrbitEvalLogger.log(
                context,
                "HYBRID_ASR | path=WHISPER_OFFLINE | strict=$strictOffline | cooldown=$inStreamingCooldown | net=$networkType"
            )
            whisperController.startListening(onEvent)
            return
        }

        usingWhisperForTurn.set(false)
        streamingController.allowNetworkStreaming = true
        OrbitEvalLogger.log(context, "HYBRID_ASR | path=STREAMING | strict=$strictOffline | net=$networkType")

        mainHandler.post {
            if (stoppedByCaller.get()) return@post
            streamingController.startListening { event ->
                if (stoppedByCaller.get() &&
                    event !is VoiceEvent.FinalTranscript &&
                    event !is VoiceEvent.Processing
                ) {
                    onEvent(VoiceEvent.Stopped)
                    return@startListening
                }
                when (event) {
                    is VoiceEvent.OfflineUnavailable -> {
                        if (stoppedByCaller.get()) return@startListening
                        if (whisperController.isSherpaReady()) {
                            // Remember missing offline pack for 24h (or transient error for 5 min) so
                            // future taps/launches go straight to Whisper without clipping the first words.
                            val missingPack = event.message.contains("not available for offline", ignoreCase = true)
                            val cooldownMs = if (missingPack) 24 * 60 * 60_000L else 5 * 60_000L
                            val untilMs = System.currentTimeMillis() + cooldownMs
                            streamingCooldownUntilMs = untilMs
                            voicePrefs.edit().putLong("streaming_cooldown_until_ms", untilMs).apply()
                            usingWhisperForTurn.set(true)
                            OrbitEvalLogger.log(
                                context,
                                "HYBRID_ASR | path=WHISPER_FALLBACK | reason=\"${event.message}\""
                            )
                            whisperController.startListening(onEvent)
                        } else {
                            onEvent(event)
                        }
                    }
                    else -> onEvent(event)
                }
            }
        }
    }

    override fun stopListening() {
        stoppedByCaller.set(true)
        when {
            usingLiveEngine.get() -> liveEngine.forceEndOfTurn()
            usingWhisperForTurn.get() -> whisperController.stopListening()
            else -> mainHandler.post { streamingController.stopListening() }
        }
    }

    override fun release() {
        stoppedByCaller.set(true)
        usingLiveEngine.set(false)
        liveEngine.stopSession()
        mainHandler.post { streamingController.release() }
        whisperController.release()
    }
}
