package com.praxis.orbit.input

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.praxis.orbit.telemetry.OrbitEvalLogger
import com.praxis.orbit.voice.VoiceTranscriptNormalizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

enum class LiveVoiceMode {
    RING,
    CALL
}

/**
 * Own-the-mic, full-duplex, two-stage streaming voice engine shared by Living Ring & Call Mode:
 * - Single persistent 16 kHz AudioRecord (no Android SpeechRecognizer IPC hangs)
 * - Mode-aware HW AEC/NS (enabled in Call Mode; bypassed outside Call Mode for MTK/Xiaomi mic gain)
 * - Always-on Silero Neural VAD (32 ms frames) + 512 ms pre-speech ring buffer
 * - Stage 1: Sherpa-ONNX Streaming Zipformer INT8 + contact/domain hotword boosting
 * - Stage 2: Lazy Whisper Base EN INT8 re-score ONLY on unclear/Hinglish/high-stakes turns
 * - True voice barge-in while Orbit is speaking
 */
class OrbitLiveVoiceEngine private constructor(context: Context) {

    companion object {
        @Volatile
        private var instance: OrbitLiveVoiceEngine? = null

        fun shared(context: Context): OrbitLiveVoiceEngine {
            return instance ?: synchronized(this) {
                instance ?: OrbitLiveVoiceEngine(context.applicationContext).also { instance = it }
            }
        }

        private const val SAMPLE_RATE = 16_000
        private const val FRAME_SAMPLES = 512 // 32 ms at 16 kHz (native Silero VAD window)
        private const val PRE_SPEECH_FRAMES = 16 // ~512 ms rolling ring buffer
        private const val MAX_UTTERANCE_SAMPLES = SAMPLE_RATE * 22 // 22 s cap (~1.4 MB float)
        private const val MIN_PARTIAL_EMIT_INTERVAL_MS = 100L
    }

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val sessionSeq = AtomicLong(0L)
    private val running = AtomicBoolean(false)
    private val orbitSpeaking = AtomicBoolean(false)
    private val forceEndRequested = AtomicBoolean(false)
    @Volatile
    private var pausedForThinking = AtomicBoolean(false)
    @Volatile
    private var thinkingStartedAtMs: Long = 0L

    @Volatile
    private var activeMode: LiveVoiceMode = LiveVoiceMode.RING

    @Volatile
    private var activeCallback: ((VoiceEvent) -> Unit)? = null

    @Volatile
    private var loopJob: Job? = null

    @Volatile
    private var whisperUnloadJob: Job? = null

    private val zipformerInitLock = Any()
    private val warmupStarted = AtomicBoolean(false)

    @Volatile
    private var zipformerRecognizer: OnlineRecognizer? = null

    @Volatile
    private var whisperRecognizer: OfflineRecognizer? = null

    @Volatile
    private var lastWhisperUsedMs: Long = 0L

    @Volatile
    private var knownHotwordTokens: Set<String> = emptySet()

    var onRmsChangedListener: ((Float) -> Unit)? = null
    var onBeginningOfSpeechListener: (() -> Unit)? = null
    var onBargeInListener: (() -> Unit)? = null

    private fun streamDir(): File = StreamingZipformerDownloader.streamDir(appContext.filesDir)
    private fun whisperDir(): File = SherpaAsrDownloader.asrDir(appContext.filesDir)

    fun isStreamingReady(): Boolean = StreamingZipformerDownloader.isReady(streamDir())
    fun isWhisperReady(): Boolean = SherpaAsrDownloader.isReady(whisperDir())
    fun isZipformerLoaded(): Boolean = zipformerRecognizer != null
    fun isSessionActive(): Boolean = running.get()

    /**
     * Pre-warms Stage-1 Streaming Zipformer on a background thread so the very first tap
     * opens the microphone instantly instead of waiting for ONNX graph init.
     */
    fun warmUpAsync(delayMs: Long = 1_500L) {
        if (!isStreamingReady() || zipformerRecognizer != null) return
        if (!warmupStarted.compareAndSet(false, true)) return
        scope.launch {
            if (delayMs > 0L) delay(delayMs)
            ensureZipformer()
        }
    }

    fun setOrbitSpeaking(speaking: Boolean) {
        orbitSpeaking.set(speaking)
        if (!speaking) {
            // Re-open listening smoothly after TTS finishes without reopening AudioRecord
            pausedForThinking.set(false)
        }
    }

    fun setThinking(thinking: Boolean) {
        pausedForThinking.set(thinking)
        if (thinking) {
            thinkingStartedAtMs = System.currentTimeMillis()
        }
    }

    fun forceEndOfTurn() {
        if (running.get()) {
            forceEndRequested.set(true)
        }
    }

    fun startSession(
        mode: LiveVoiceMode,
        onEvent: (VoiceEvent) -> Unit
    ) {
        val hasMic = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            onEvent(VoiceEvent.Error("Microphone permission is required."))
            return
        }
        if (!isStreamingReady()) {
            onEvent(VoiceEvent.OfflineUnavailable("Live Zipformer pack not downloaded yet."))
            return
        }

        // If already running in the same mode and just paused/listening, re-arm smoothly!
        if (running.get() && activeMode == mode) {
            activeCallback = onEvent
            pausedForThinking.set(false)
            forceEndRequested.set(false)
            mainHandler.post { onEvent(VoiceEvent.ListeningStarted) }
            return
        }

        val previousJob = loopJob
        val mySeq = sessionSeq.incrementAndGet()
        activeMode = mode
        activeCallback = onEvent
        running.set(true)
        orbitSpeaking.set(false)
        pausedForThinking.set(false)
        forceEndRequested.set(false)

        loopJob = scope.launch {
            runCatching { previousJob?.cancelAndJoin() }
            if (!isActive || sessionSeq.get() != mySeq) return@launch

            if (zipformerRecognizer == null) {
                mainHandler.post { onEvent(VoiceEvent.Processing) }
            }
            val onlineRec = ensureZipformer()
            if (onlineRec == null) {
                running.set(false)
                mainHandler.post { onEvent(VoiceEvent.OfflineUnavailable("Zipformer init failed.")) }
                return@launch
            }

            runAudioLoop(
                mySeq = mySeq,
                mode = mode,
                onlineRec = onlineRec
            )
        }
    }

    fun stopSession() {
        running.set(false)
        orbitSpeaking.set(false)
        pausedForThinking.set(false)
        forceEndRequested.set(false)
        sessionSeq.incrementAndGet()
        val job = loopJob
        loopJob = null
        scope.launch {
            runCatching { job?.cancelAndJoin() }
        }
        mainHandler.post { activeCallback?.invoke(VoiceEvent.Stopped) }
    }

    fun release() {
        stopSession()
        releaseWhisper()
        runCatching { zipformerRecognizer?.release() }
        zipformerRecognizer = null
        activeCallback = null
    }

    private fun ensureZipformer(): OnlineRecognizer? = synchronized(zipformerInitLock) {
        zipformerRecognizer?.let { return it }
        val dir = streamDir()
        if (!StreamingZipformerDownloader.isReady(dir)) return null
        val startMs = System.currentTimeMillis()
        val hotwordsFile = ContactHotwordsManager.syncHotwordsFile(appContext, whisperDir())
        knownHotwordTokens = buildHotwordTokenSet(hotwordsFile)
        // Sherpa-ONNX streaming BPE Zipformer calls C++ exit(-1) if hotwordsFile is passed
        // with modified_beam_search without a matching modelingUnit="bpe" + bpe.vocab file.
        val bpeVocabFile = File(dir, "bpe.vocab").takeIf { it.exists() && it.length() > 100L }
        val useHotwords = bpeVocabFile != null && hotwordsFile != null
        return try {
            val config = OnlineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(
                        encoder = StreamingZipformerDownloader.encoderFile(dir).absolutePath,
                        decoder = StreamingZipformerDownloader.decoderFile(dir).absolutePath,
                        joiner = StreamingZipformerDownloader.joinerFile(dir).absolutePath
                    ),
                    tokens = StreamingZipformerDownloader.tokensFile(dir).absolutePath,
                    numThreads = 2,
                    debug = false,
                    provider = "cpu",
                    modelType = "", // Auto-detect from ONNX metadata (safe for zipformer/zipformer2/transducer)
                    modelingUnit = if (useHotwords) "bpe" else "",
                    bpeVocab = if (useHotwords) bpeVocabFile!!.absolutePath else ""
                ),
                decodingMethod = if (useHotwords) "modified_beam_search" else "greedy_search",
                maxActivePaths = 4,
                hotwordsFile = if (useHotwords) hotwordsFile!!.absolutePath else "",
                hotwordsScore = if (useHotwords) 2.0f else 0.0f,
                enableEndpoint = false // Smart End-of-Turn handled cleanly by TwoStageEndpointPolicy
            )
            OnlineRecognizer(assetManager = null, config = config).also {
                zipformerRecognizer = it
                OrbitEvalLogger.log(
                    appContext,
                    "LIVE_ZIPFORMER_READY | loadMs=${System.currentTimeMillis() - startMs} | decode=${if (useHotwords) "bpe_hotwords" else "greedy_fast"} | hotwords=${knownHotwordTokens.size} | silero=${SherpaAsrDownloader.hasSileroVad(whisperDir())} | whisper=${isWhisperReady()}"
                )
            }
        } catch (t: Throwable) {
            OrbitEvalLogger.logError(appContext, "LIVE_ZIPFORMER_INIT_FAIL | ${t.message}", t)
            null
        }
    }

    private fun ensureWhisperLazy(): OfflineRecognizer? {
        whisperRecognizer?.let {
            lastWhisperUsedMs = System.currentTimeMillis()
            scheduleWhisperIdleUnload()
            return it
        }
        val dir = whisperDir()
        if (!SherpaAsrDownloader.isReady(dir)) return null
        return try {
            val startMs = System.currentTimeMillis()
            val config = OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = OfflineModelConfig(
                    whisper = OfflineWhisperModelConfig(
                        encoder = File(dir, SherpaAsrDownloader.ENCODER_FILE).absolutePath,
                        decoder = File(dir, SherpaAsrDownloader.DECODER_FILE).absolutePath,
                        language = "en",
                        task = "transcribe",
                        tailPaddings = -1
                    ),
                    tokens = File(dir, SherpaAsrDownloader.TOKENS_FILE).absolutePath,
                    numThreads = 4,
                    debug = false,
                    modelType = "whisper"
                ),
                decodingMethod = "greedy_search"
            )
            OfflineRecognizer(assetManager = null, config = config).also {
                whisperRecognizer = it
                lastWhisperUsedMs = System.currentTimeMillis()
                scheduleWhisperIdleUnload()
                OrbitEvalLogger.log(
                    appContext,
                    "LIVE_WHISPER_LAZY_READY | loadMs=${System.currentTimeMillis() - startMs}"
                )
            }
        } catch (t: Throwable) {
            OrbitEvalLogger.logError(appContext, "LIVE_WHISPER_INIT_FAIL | ${t.message}", t)
            null
        }
    }

    private fun scheduleWhisperIdleUnload() {
        whisperUnloadJob?.cancel()
        whisperUnloadJob = scope.launch {
            delay(TwoStageEndpointPolicy.WHISPER_IDLE_UNLOAD_MS + 1_000L)
            val idleMs = System.currentTimeMillis() - lastWhisperUsedMs
            if (idleMs >= TwoStageEndpointPolicy.WHISPER_IDLE_UNLOAD_MS) {
                releaseWhisper()
                OrbitEvalLogger.log(appContext, "LIVE_WHISPER_UNLOADED | idleMs=$idleMs")
            }
        }
    }

    private fun releaseWhisper() {
        whisperUnloadJob?.cancel()
        whisperUnloadJob = null
        val old = whisperRecognizer
        whisperRecognizer = null
        runCatching { old?.release() }
    }

    private fun createSileroVad(): Vad? {
        val dir = whisperDir()
        if (!SherpaAsrDownloader.hasSileroVad(dir)) return null
        return runCatching {
            val vadCfg = VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = SherpaAsrDownloader.sileroVadFile(dir).absolutePath,
                    threshold = 0.40f,
                    minSilenceDuration = 0.38f,
                    minSpeechDuration = 0.10f,
                    windowSize = FRAME_SAMPLES,
                    maxSpeechDuration = 22.0f
                ),
                sampleRate = SAMPLE_RATE,
                numThreads = 1,
                provider = "cpu",
                debug = false
            )
            Vad(assetManager = null, config = vadCfg)
        }.onFailure { err ->
            OrbitEvalLogger.logWarn(appContext, "LIVE_VAD_SKIPPED | ${err.message}")
        }.getOrNull()
    }

    private fun runAudioLoop(
        mySeq: Long,
        mode: LiveVoiceMode,
        onlineRec: OnlineRecognizer
    ) {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(FRAME_SAMPLES * 4)

        val inCallMode = mode == LiveVoiceMode.CALL || audioManager.mode == AudioManager.MODE_IN_COMMUNICATION
        val primarySource = if (inCallMode) {
            MediaRecorder.AudioSource.VOICE_COMMUNICATION
        } else {
            MediaRecorder.AudioSource.VOICE_RECOGNITION
        }

        fun openRec(source: Int): AudioRecord? {
            val r = try {
                AudioRecord(
                    source,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
            } catch (_: SecurityException) {
                null
            }
            if (r == null || r.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { r?.release() }
                return null
            }
            return r
        }

        var usedSource = primarySource
        var audioRecord = openRec(primarySource)
        if (audioRecord == null && primarySource != MediaRecorder.AudioSource.MIC) {
            usedSource = MediaRecorder.AudioSource.MIC
            audioRecord = openRec(usedSource)
        }
        if (audioRecord == null) {
            running.set(false)
            mainHandler.post { activeCallback?.invoke(VoiceEvent.OfflineUnavailable("AudioRecord unavailable.")) }
            return
        }
        var activeAudioRecord: AudioRecord = audioRecord

        val sessionId = audioRecord.audioSessionId
        // Only enable HW AEC/NS in Call Mode where VOICE_COMMUNICATION has a downlink reference;
        // on MediaTek/Xiaomi HALs outside Call Mode, AEC/NS can crush mic gain to zero.
        val aec = if (inCallMode && AcousticEchoCanceler.isAvailable()) {
            runCatching { AcousticEchoCanceler.create(sessionId)?.apply { enabled = true } }.getOrNull()
        } else null
        val ns = if (inCallMode && NoiseSuppressor.isAvailable()) {
            runCatching { NoiseSuppressor.create(sessionId)?.apply { enabled = true } }.getOrNull()
        } else null

        val sileroVad = createSileroVad()
        val shortBuf = ShortArray(FRAME_SAMPLES)
        val preRing = ArrayDeque<FloatArray>(PRE_SPEECH_FRAMES + 1)
        val utterancePcm = ArrayList<FloatArray>(700)

        var stream: OnlineStream? = onlineRec.createStream("")
        var userSpeaking = false
        var speechStartedAtMs = 0L
        var lastSpeechMs = 0L
        var idleSinceMs = System.currentTimeMillis()
        var bargeInRunMs = 0L
        var speechFrames = 0
        var lastPartialRaw = ""
        var lastPartialEmitMs = 0L
        var totalFrames = 0
        var vadHitFrames = 0
        var maxObservedRms = 0f
        var noiseFloor = 0.002f
        var ambientSum = 0f

        OrbitEvalLogger.log(
            appContext,
            "LIVE_MIC_OPEN | mode=$mode | src=$usedSource | aec=${aec != null} | ns=${ns != null} | vad=${sileroVad != null}"
        )

        try {
            activeAudioRecord.startRecording()
            mainHandler.post { activeCallback?.invoke(VoiceEvent.ListeningStarted) }

            while (running.get() && sessionSeq.get() == mySeq) {
                val read = activeAudioRecord.read(shortBuf, 0, shortBuf.size)
                if (read <= 0) continue
                totalFrames++

                val frame = FloatArray(read)
                var sumSq = 0.0
                var peak = 0f
                for (i in 0 until read) {
                    val v = shortBuf[i] / 32768.0f
                    frame[i] = v
                    sumSq += (v * v)
                    val av = abs(v)
                    if (av > peak) peak = av
                }
                val rms = sqrt(sumSq / read).toFloat()
                if (rms > maxObservedRms) maxObservedRms = rms

                // Ambient calibration over initial ~250 ms
                if (totalFrames in 2..8) {
                    ambientSum += rms
                    if (totalFrames == 8) {
                        noiseFloor = (ambientSum / 7f).coerceIn(0.0005f, 0.012f)
                    }
                }

                // Pure-zero HAL guard (~1.8 s = 56 frames)
                if (!userSpeaking && totalFrames == 56 && maxObservedRms < 0.0002f) {
                    OrbitEvalLogger.logWarn(appContext, "LIVE_ZERO_SIGNAL | mode=$mode | src=$usedSource")
                    if (usedSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION) {
                        // Retry with VOICE_RECOGNITION (no HW AEC/NS) on MediaTek/HyperOS HALs
                        runCatching { aec?.release() }
                        runCatching { ns?.release() }
                        runCatching { activeAudioRecord.stop() }
                        runCatching { activeAudioRecord.release() }
                        val fallbackRec = openRec(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                        if (fallbackRec != null) {
                            usedSource = MediaRecorder.AudioSource.VOICE_RECOGNITION
                            activeAudioRecord = fallbackRec
                            activeAudioRecord.startRecording()
                            totalFrames = 0
                            maxObservedRms = 0f
                            OrbitEvalLogger.log(appContext, "LIVE_MIC_RECOVERED | mode=$mode | src=$usedSource")
                            continue
                        }
                    }
                    running.set(false)
                    mainHandler.post {
                        activeCallback?.invoke(
                            VoiceEvent.OfflineUnavailable("Microphone returned pure silence.")
                        )
                    }
                    break
                }

                val nowMs = System.currentTimeMillis()
                val rmsBar = (rms * 85f).coerceIn(0.04f, 1f)
                if (!pausedForThinking.get() && totalFrames % 2 == 0) {
                    mainHandler.post { onRmsChangedListener?.invoke(rmsBar * 10f) }
                }

                // Run Silero VAD on exact 512-sample frame
                var vadSpeech = false
                if (sileroVad != null && read == FRAME_SAMPLES) {
                    sileroVad.acceptWaveform(frame)
                    vadSpeech = sileroVad.isSpeechDetected()
                    if (vadSpeech) vadHitFrames++
                }
                val energyActive = rms >= max(noiseFloor * 2.2f, 0.0045f) || peak >= 0.022f
                val speechNow = if (sileroVad != null) {
                    vadSpeech || (rms >= max(noiseFloor * 4.0f, 0.015f))
                } else {
                    energyActive
                }

                // Keep rolling 512 ms pre-speech buffer
                preRing.addLast(frame)
                if (preRing.size > PRE_SPEECH_FRAMES) preRing.removeFirst()

                // --- Full-Duplex Barge-In while Orbit is speaking ---
                if (orbitSpeaking.get()) {
                    idleSinceMs = nowMs
                    // Ring mode (src=6) has no hardware AEC, so gate mic input while TTS plays
                    // to prevent Orbit from transcribing its own voice.
                    if (mode == LiveVoiceMode.RING || !inCallMode) {
                        preRing.clear()
                        speechFrames = 0
                        bargeInRunMs = 0L
                        continue
                    }
                    val bargeHit = speechNow && rms >= TwoStageEndpointPolicy.BARGE_IN_MIN_RMS
                    if (bargeHit) {
                        bargeInRunMs += 32L
                        if (bargeInRunMs >= TwoStageEndpointPolicy.BARGE_IN_MIN_SPEECH_MS) {
                            OrbitEvalLogger.log(
                                appContext,
                                "LIVE_BARGE_IN | mode=$mode | rms=${"%.4f".format(Locale.US, rms)} | runMs=$bargeInRunMs"
                            )
                            bargeInRunMs = 0L
                            orbitSpeaking.set(false)
                            pausedForThinking.set(false)
                            mainHandler.post { onBargeInListener?.invoke() }
                            // Immediately transition to USER_SPEAKING with buffered onset frames
                            userSpeaking = true
                            speechStartedAtMs = nowMs
                            lastSpeechMs = nowMs
                            speechFrames = 1
                            utterancePcm.clear()
                            lastPartialRaw = ""
                            runCatching { stream?.release() }
                            stream = onlineRec.createStream("")
                            for (buffered in preRing) {
                                utterancePcm.add(buffered)
                                stream?.acceptWaveform(buffered, SAMPLE_RATE)
                            }
                            mainHandler.post { onBeginningOfSpeechListener?.invoke() }
                        }
                    } else {
                        bargeInRunMs = 0L
                    }
                    continue
                }

                // While Brain is thinking, keep preRing warm without triggering duplicate turns.
                // Auto-resume after 12s safety window so Ring/Call can never stall if TTS was skipped.
                if (pausedForThinking.get()) {
                    if (thinkingStartedAtMs > 0L && (nowMs - thinkingStartedAtMs) >= 12_000L && !orbitSpeaking.get()) {
                        pausedForThinking.set(false)
                    } else {
                        idleSinceMs = nowMs
                        continue
                    }
                }

                // --- Normal Listening / Speaking State Machine ---
                if (!userSpeaking) {
                    if (speechNow) {
                        speechFrames++
                        if (speechFrames >= 2) { // ~64 ms debounce
                            userSpeaking = true
                            speechStartedAtMs = nowMs
                            lastSpeechMs = nowMs
                            utterancePcm.clear()
                            lastPartialRaw = ""
                            runCatching { stream?.release() }
                            stream = onlineRec.createStream("")
                            for (buffered in preRing) {
                                utterancePcm.add(buffered)
                                stream?.acceptWaveform(buffered, SAMPLE_RATE)
                            }
                            mainHandler.post { onBeginningOfSpeechListener?.invoke() }
                        }
                    } else {
                        speechFrames = 0
                        if (mode == LiveVoiceMode.RING &&
                            (nowMs - idleSinceMs) >= TwoStageEndpointPolicy.RING_IDLE_CLOSE_MS
                        ) {
                            OrbitEvalLogger.log(appContext, "LIVE_RING_IDLE_CLOSE | ms=${nowMs - idleSinceMs}")
                            running.set(false)
                            mainHandler.post { activeCallback?.invoke(VoiceEvent.Stopped) }
                            break
                        }
                    }
                    continue
                }

                // --- USER_SPEAKING: stream frame into Zipformer + buffer PCM for optional Whisper ---
                val activeStream = stream
                if (activeStream != null) {
                    activeStream.acceptWaveform(frame, SAMPLE_RATE)
                    var totalSamples = utterancePcm.size * FRAME_SAMPLES
                    if (totalSamples < MAX_UTTERANCE_SAMPLES) {
                        utterancePcm.add(frame)
                    }
                    while (onlineRec.isReady(activeStream)) {
                        onlineRec.decode(activeStream)
                    }
                    val partialResult = onlineRec.getResult(activeStream)
                    val partialRaw = partialResult.text.trim()
                    if (partialRaw.isNotEmpty() &&
                        partialRaw != lastPartialRaw &&
                        (nowMs - lastPartialEmitMs) >= MIN_PARTIAL_EMIT_INTERVAL_MS
                    ) {
                        lastPartialRaw = partialRaw
                        lastPartialEmitMs = nowMs
                        val cleanedPartial = TwoStageEndpointPolicy.cleanZipformerText(partialRaw)
                        mainHandler.post {
                            activeCallback?.invoke(VoiceEvent.PartialTranscript(cleanedPartial))
                        }
                    }
                }

                if (speechNow) {
                    lastSpeechMs = nowMs
                }

                val speechDurMs = (nowMs - speechStartedAtMs).coerceAtLeast(0L)
                val silenceMs = (nowMs - lastSpeechMs).coerceAtLeast(0L)
                val cleanedCurrent = TwoStageEndpointPolicy.cleanZipformerText(lastPartialRaw)
                val targetPauseMs = TwoStageEndpointPolicy.requiredSilenceMs(cleanedCurrent, speechDurMs)
                val manualStop = forceEndRequested.getAndSet(false)

                if (manualStop || silenceMs >= targetPauseMs || speechDurMs >= TwoStageEndpointPolicy.MAX_UTTERANCE_MS) {
                    val stopReason = when {
                        manualStop -> "manual_eot"
                        speechDurMs >= TwoStageEndpointPolicy.MAX_UTTERANCE_MS -> "max_22s"
                        else -> "smart_eot_${targetPauseMs}ms"
                    }
                    userSpeaking = false
                    speechFrames = 0
                    idleSinceMs = nowMs
                    pausedForThinking.set(true)
                    thinkingStartedAtMs = nowMs
                    mainHandler.post { activeCallback?.invoke(VoiceEvent.Processing) }

                    val pcmSnapshot = utterancePcm.toList()
                    utterancePcm.clear()
                    val finalizeStream = stream
                    stream = onlineRec.createStream("")

                    finalizeUtterance(
                        onlineRec = onlineRec,
                        finalizeStream = finalizeStream,
                        pcmChunks = pcmSnapshot,
                        speechDurMs = speechDurMs,
                        stopReason = stopReason
                    )
                    lastPartialRaw = ""
                }
            }
        } catch (t: Throwable) {
            OrbitEvalLogger.logError(appContext, "LIVE_LOOP_ERROR | ${t.message}", t)
            running.set(false)
            mainHandler.post { activeCallback?.invoke(VoiceEvent.Error("Live voice capture error.")) }
        } finally {
            runCatching { stream?.release() }
            runCatching { sileroVad?.release() }
            runCatching { aec?.release() }
            runCatching { ns?.release() }
            runCatching { activeAudioRecord.stop() }
            runCatching { activeAudioRecord.release() }
            OrbitEvalLogger.log(
                appContext,
                "LIVE_MIC_CLOSED | mode=$mode | frames=$totalFrames | vadHits=$vadHitFrames | noise=${"%.4f".format(Locale.US, noiseFloor)} | peakRms=${"%.4f".format(Locale.US, maxObservedRms)}"
            )
        }
    }

    private fun finalizeUtterance(
        onlineRec: OnlineRecognizer,
        finalizeStream: OnlineStream?,
        pcmChunks: List<FloatArray>,
        speechDurMs: Long,
        stopReason: String
    ) {
        val zipStartNs = System.nanoTime()
        var zipRaw = ""
        var ysProbs: FloatArray? = null
        try {
            if (finalizeStream != null) {
                finalizeStream.inputFinished()
                while (onlineRec.isReady(finalizeStream)) {
                    onlineRec.decode(finalizeStream)
                }
                val res = onlineRec.getResult(finalizeStream)
                zipRaw = res.text.trim()
                ysProbs = res.ysProbs
            }
        } finally {
            runCatching { finalizeStream?.release() }
        }
        val zipMs = (System.nanoTime() - zipStartNs) / 1_000_000L
        val zipClean = TwoStageEndpointPolicy.cleanZipformerText(zipRaw)

        val decision = TwoStageEndpointPolicy.needsWhisperRescore(
            zipformerText = zipClean,
            speechDurationMs = speechDurMs,
            ysProbs = ysProbs,
            knownHotwordTokens = knownHotwordTokens,
            whisperReady = isWhisperReady()
        )

        var whisperClean = ""
        var whisperMs = 0L
        if (decision.shouldRescore && pcmChunks.isNotEmpty()) {
            val wRec = ensureWhisperLazy()
            if (wRec != null) {
                val wStartNs = System.nanoTime()
                whisperClean = runWhisperRescore(wRec, pcmChunks)
                whisperMs = (System.nanoTime() - wStartNs) / 1_000_000L
                // Unload Whisper immediately after rescore so Zipformer + Whisper + Gemma 4
                // never sit in RAM together and trigger HyperOS LOW_MEMORY kills.
                releaseWhisper()
            }
        }

        val candidates = listOf(whisperClean, zipClean)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

        if (candidates.isEmpty()) {
            pausedForThinking.set(false)
            OrbitEvalLogger.log(
                appContext,
                "LIVE_TURN | eot=$stopReason | speechMs=$speechDurMs | zipMs=$zipMs | whisper=false | final=\"\""
            )
            mainHandler.post { activeCallback?.invoke(VoiceEvent.Error("Didn't catch that — try speaking again.")) }
            return
        }

        val winner = if (candidates.size > 1) {
            VoiceTranscriptNormalizer.selectBestBeam(candidates)
        } else {
            candidates.first()
        }

        if (decision.shouldRescore && whisperClean.isNotEmpty()) {
            OrbitEvalLogger.log(
                appContext,
                "LIVE_RESCORE | reason=${decision.reason} | zip=\"$zipClean\" | whisper=\"$whisperClean\" | picked=\"$winner\" | whisperMs=${whisperMs}ms"
            )
        } else {
            OrbitEvalLogger.log(
                appContext,
                "LIVE_TURN | eot=$stopReason | speechMs=$speechDurMs | zipMs=${zipMs}ms | whisper=false | final=\"$winner\""
            )
        }

        mainHandler.post {
            activeCallback?.invoke(
                VoiceEvent.FinalTranscript(
                    text = winner,
                    alternatives = candidates,
                    confidence = null
                )
            )
        }
    }

    private fun runWhisperRescore(
        whisper: OfflineRecognizer,
        chunks: List<FloatArray>
    ): String {
        val total = chunks.sumOf { it.size }
        if (total < SAMPLE_RATE / 4) return ""
        val merged = FloatArray(total)
        var offset = 0
        var absMax = 0f
        for (c in chunks) {
            System.arraycopy(c, 0, merged, offset, c.size)
            for (s in c) {
                val a = abs(s)
                if (a > absMax) absMax = a
            }
            offset += c.size
        }
        // Normalize quiet mic capture up to ~0.45 peak for accurate Whisper decode
        if (absMax in 0.0006f..0.30f) {
            val gain = (0.45f / absMax).coerceAtMost(30.0f)
            for (i in merged.indices) {
                merged[i] = (merged[i] * gain).coerceIn(-0.98f, 0.98f)
            }
        }
        val stream = whisper.createStream()
        return try {
            stream.acceptWaveform(merged, SAMPLE_RATE)
            whisper.decode(stream)
            val raw = whisper.getResult(stream).text.trim()
            SherpaStreamingVoiceController.cleanWhisperArtifacts(raw)
        } catch (t: Throwable) {
            OrbitEvalLogger.logError(appContext, "LIVE_WHISPER_DECODE_FAIL | ${t.message}", t)
            ""
        } finally {
            runCatching { stream.release() }
        }
    }

    private fun buildHotwordTokenSet(file: File?): Set<String> {
        if (file == null || !file.exists()) return emptySet()
        return runCatching {
            file.readLines()
                .map { line -> line.substringBefore(':').trim().lowercase(Locale.ROOT) }
                .flatMap { phrase -> phrase.split(Regex("""\s+""")) }
                .filter { it.length >= 3 }
                .toSet()
        }.getOrDefault(emptySet())
    }
}
