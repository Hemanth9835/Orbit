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
import android.util.Log
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Human-Paced 100% Offline Voice Controller powered by:
 * - Mode-aware AudioRecord routing (VOICE_COMMUNICATION in Call Mode, MIC outside Call Mode) + HW AEC/AGC/NS
 * - Speech-sensitive hysteresis VAD with 1.6s natural pause endpointing + Peak Gain Normalization
 * - Whisper Base EN INT8 via Sherpa-ONNX (trained on 680k hrs of global/Indian English)
 * - Emits VoiceEvent.Processing immediately when speech finishes so UI transitions smoothly to Thinking.
 */
class SherpaStreamingVoiceController(
    private val context: Context
) : VoiceInputController {

    companion object {
        internal fun cleanWhisperArtifacts(raw: String): String {
            return WhisperNoiseLabels.strip(raw)
                .replace(Regex("""\[(?:BLANK_AUDIO|SILENCE|MUSIC|NOISE|INAUDIBLE|BL\b)[^\]]*\]?""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\((?:silence|music|noise|static|clicking|buzzing|coughing|laughter|applause|breathing|sigh|sighs|snort|snortings?|inhale|exhale|inaudible|background\s+noise)\)""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\s+"""), " ")
                .trim()
        }
    }

    private val speaker = CallSpeaker(context.applicationContext)
    val hasReference get() = speaker.ready
    internal fun startTranscriptTest(onEvent: (VoiceEvent) -> Unit) = capture(onEvent, null, true, true)
    fun startGuardedCall(onEvent: (VoiceEvent) -> Unit) = capture(onEvent, null, true)
    fun pauseGuardedCall() = cancelActiveRecording()
    fun endGuardedCall() {
        cancelActiveRecording()
        speaker.clear()
    }

    private val fallback = SpeechInputManager(context)
    private val audioManager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var recognizer: OfflineRecognizer? = null

    @Volatile
    private var activeJob: Job? = null

    private val sessionSeq = AtomicLong(0L)

    @Volatile
    private var isRecording: Boolean = false

    @Volatile
    private var stopRequestedByUser: Boolean = false

    @Volatile
    private var activeCallback: ((VoiceEvent) -> Unit)? = null

    var onRmsChangedListener: ((Float) -> Unit)? = null
        set(value) {
            field = value
            fallback.onRmsChangedListener = value
        }

    var onBeginningOfSpeechListener: (() -> Unit)? = null
        set(value) {
            field = value
            fallback.onBeginningOfSpeechListener = value
        }

    private fun asrDir(): File = SherpaAsrDownloader.asrDir(context.filesDir)

    fun isSherpaReady(): Boolean = SherpaAsrDownloader.isReady(asrDir())

    private fun createSileroVad(): Vad? {
        val dir = asrDir()
        if (!SherpaAsrDownloader.hasSileroVad(dir)) return null
        return runCatching {
            val sileroCfg = SileroVadModelConfig(
                model = SherpaAsrDownloader.sileroVadFile(dir).absolutePath,
                threshold = 0.45f,
                minSilenceDuration = 0.32f,
                minSpeechDuration = 0.18f,
                windowSize = 512,
                maxSpeechDuration = 26.0f
            )
            val vadCfg = VadModelConfig(
                sileroVadModelConfig = sileroCfg,
                sampleRate = 16000,
                numThreads = 1,
                provider = "cpu",
                debug = false
            )
            Vad(assetManager = null, config = vadCfg)
        }.onFailure { err ->
            com.praxis.orbit.telemetry.OrbitEvalLogger.logWarn(context, "SILERO_VAD_INIT_SKIPPED | ${err.message}")
        }.getOrNull()
    }

    private val nativeLock = Any()
    private var whisperMode = false

    private fun ensureRecognizer(): OfflineRecognizer? {
        recognizer?.let { return it }
        val dir = asrDir()
        val hotwordsFile = ContactHotwordsManager.syncHotwordsFile(context, dir)
        val transducerEnc = File(dir, "encoder.onnx")
        val transducerDec = File(dir, "decoder.onnx")
        val transducerJoin = File(dir, "joiner.onnx")
        val transducerTokens = File(dir, "tokens.txt")
        val hasTransducer = transducerEnc.exists() && transducerDec.exists() &&
            transducerJoin.exists() && transducerTokens.exists()

        if (!hasTransducer && !SherpaAsrDownloader.isReady(dir)) return null
        return try {
            val config = if (hasTransducer) {
                val transducer = OfflineTransducerModelConfig(
                    encoder = transducerEnc.absolutePath,
                    decoder = transducerDec.absolutePath,
                    joiner = transducerJoin.absolutePath
                )
                val modelConfig = OfflineModelConfig(
                    transducer = transducer,
                    tokens = transducerTokens.absolutePath,
                    numThreads = 4,
                    debug = false,
                    modelType = "transducer"
                )
                OfflineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
                    modelConfig = modelConfig,
                    decodingMethod = if (hotwordsFile != null) "modified_beam_search" else "greedy_search",
                    hotwordsFile = hotwordsFile?.absolutePath.orEmpty(),
                    hotwordsScore = 3.2f
                )
            } else {
                val whisper = OfflineWhisperModelConfig(
                    encoder = File(dir, SherpaAsrDownloader.ENCODER_FILE).absolutePath,
                    decoder = File(dir, SherpaAsrDownloader.DECODER_FILE).absolutePath,
                    language = "en",
                    task = "transcribe",
                    tailPaddings = -1
                )
                val modelConfig = OfflineModelConfig(
                    whisper = whisper,
                    tokens = File(dir, SherpaAsrDownloader.TOKENS_FILE).absolutePath,
                    numThreads = 4,
                    debug = false,
                    modelType = "whisper"
                )
                OfflineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
                    modelConfig = modelConfig,
                    decodingMethod = "greedy_search"
                )
            }
            OfflineRecognizer(assetManager = null, config = config).also {
                whisperMode = !hasTransducer
                recognizer = it
                com.praxis.orbit.telemetry.OrbitEvalLogger.log(
                    context,
                    "SHERPA_ASR_READY | mode=${if (hasTransducer) "transducer_hotwords" else "whisper_base_en"} | sileroVad=${SherpaAsrDownloader.hasSileroVad(dir)} | hotwords=${hotwordsFile != null}"
                )
            }
        } catch (t: Throwable) {
            com.praxis.orbit.telemetry.OrbitEvalLogger.logError(context, "WHISPER_ASR_INIT_FAILED | ${t.message}", t)
            null
        }
    }

    override fun startListening(onEvent: (VoiceEvent) -> Unit) = capture(onEvent, null)

    private fun capture(onEvent: (VoiceEvent) -> Unit, retrySource: Int?, guarded: Boolean = false, direct: Boolean = false) {
        val requestedAt = android.os.SystemClock.elapsedRealtime()
        val hasMic = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            onEvent(VoiceEvent.Error("Microphone permission is required."))
            return
        }

        val previousJob = activeJob
        isRecording = false
        stopRequestedByUser = false
        val mySessionId = sessionSeq.incrementAndGet()
        activeCallback = onEvent

        activeJob = scope.launch {
            // Wait cleanly for prior AudioRecord + HW effects to release before opening a new stream
            runCatching { previousJob?.cancelAndJoin() }
            if (!isActive || sessionSeq.get() != mySessionId) return@launch

            if (!isSherpaReady()) {
                mainHandler.post {
                    if (guarded) onEvent(VoiceEvent.OfflineUnavailable("Offline voice check unavailable"))
                    else fallback.startListening(onEvent)
                }
                return@launch
            }

            val rec = synchronized(nativeLock) {
                if (sessionSeq.get() != mySessionId) return@launch
                ensureRecognizer()
            }
            if (rec == null) {
                mainHandler.post {
                    if (guarded) onEvent(VoiceEvent.OfflineUnavailable("Offline voice check unavailable"))
                    else fallback.startListening(onEvent)
                }
                return@launch
            }

            stopRequestedByUser = false
            isRecording = true

            val sampleRate = 16000
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(3200)

            val inCallMode = audioManager.mode == AudioManager.MODE_IN_COMMUNICATION
            val primarySource = retrySource ?: if (inCallMode) {
                MediaRecorder.AudioSource.VOICE_COMMUNICATION
            } else {
                // VOICE_RECOGNITION bypasses MediaTek/MIUI low-gain camcorder/NS attenuation on Living Orb
                MediaRecorder.AudioSource.VOICE_RECOGNITION
            }

            fun openAudioRecord(source: Int): AudioRecord? {
                val recInst = try {
                    AudioRecord(
                        source,
                        sampleRate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        minBuf * 2
                    )
                } catch (_: SecurityException) {
                    null
                }
                if (recInst == null || recInst.state != AudioRecord.STATE_INITIALIZED) {
                    runCatching { recInst?.release() }
                    return null
                }
                return recInst
            }

            var usedSource = primarySource
            var audioRecord = openAudioRecord(primarySource)
            if (audioRecord == null && primarySource != MediaRecorder.AudioSource.MIC) {
                usedSource = MediaRecorder.AudioSource.MIC
                audioRecord = openAudioRecord(usedSource)
            }
            if (audioRecord == null) {
                isRecording = false
                mainHandler.post {
                    if (guarded) onEvent(VoiceEvent.OfflineUnavailable("Offline voice check unavailable"))
                    else fallback.startListening(onEvent)
                }
                return@launch
            }

            val sessionId = audioRecord.audioSessionId
            // Only attach hardware AEC/NS when inCallMode (VOICE_COMMUNICATION has active downlink ref);
            // outside Call Mode on MTK/Xiaomi HALs, attaching AEC/NS crushes -70 dBFS mic input to 0.0000!
            val aec = if (usedSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION && AcousticEchoCanceler.isAvailable()) {
                runCatching { AcousticEchoCanceler.create(sessionId)?.apply { enabled = true } }.getOrNull()
            } else null
            val ns = if (usedSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION && NoiseSuppressor.isAvailable()) {
                runCatching { NoiseSuppressor.create(sessionId)?.apply { enabled = true } }.getOrNull()
            } else null

            val pcmBuffer = ShortArray(1536) // 96 ms = 3 x 512-sample Silero VAD windows at 16 kHz
            val capturedChunks = ArrayList<FloatArray>(300)
            val sileroVad = createSileroVad()
            val gate = WhisperSpeechGate(guardedCall = guarded)
            var lastVoiceNs: Long? = null
            var totalChunks = 0
            var neuralHits = 0
            var maxGain = 1f
            var onsetBlock = 0
            var readyMs = 0L
            var maxObservedRms = 0f
            var stopReason = "unknown"

            try {
                audioRecord.startRecording()
                check(audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                readyMs = android.os.SystemClock.elapsedRealtime() - requestedAt
                mainHandler.post { onEvent(VoiceEvent.ListeningStarted) }

                while (isActive && isRecording && sessionSeq.get() == mySessionId) {
                    // A blocked native read cannot be cancelled by a coroutine. Poll in
                    // guarded mode and preserve exact 96 ms frames for Silero.
                    var read = 0
                    val deadline = android.os.SystemClock.elapsedRealtime() + 2500L
                    while (read < pcmBuffer.size) {
                        if (!isActive || sessionSeq.get() != mySessionId) return@launch
                        val n = audioRecord.read(pcmBuffer, read, pcmBuffer.size - read,
                            if (guarded) AudioRecord.READ_NON_BLOCKING else AudioRecord.READ_BLOCKING)
                        check(n >= 0) { "Microphone read failed ($n)" }
                        read += n
                        if (read < pcmBuffer.size) {
                            check(android.os.SystemClock.elapsedRealtime() < deadline) { "Microphone frame timeout" }
                            kotlinx.coroutines.delay(12)
                        }
                    }
                    totalChunks++

                    val floatChunk = FloatArray(read)
                    var sumSq = 0.0
                    var chunkPeak = 0f
                    for (i in 0 until read) {
                        val v = pcmBuffer[i] / 32768.0f
                        floatChunk[i] = v
                        sumSq += (v * v)
                        val av = abs(v)
                        if (av > chunkPeak) chunkPeak = av
                    }
                    val rms = sqrt(sumSq / read).toFloat()
                    if (rms > maxObservedRms) maxObservedRms = rms
                    val rmsDb = (rms * 100f).coerceIn(0f, 10f)
                    mainHandler.post { onRmsChangedListener?.invoke(rmsDb) }

                    // Lift quiet speech for Silero only. Keep the original PCM for Whisper.
                    val gain = gate.gain(chunkPeak)
                    maxGain = max(maxGain, gain)
                    val neural = sileroVad?.let { detector ->
                        var detected = false
                        var offset = 0
                        while (offset + 512 <= read) {
                            detector.acceptWaveform(FloatArray(512) { floatChunk[offset + it] * gain })
                            detected = detected || detector.isSpeechDetected()
                            offset += 512
                        }
                        detected
                    }
                    if (neural == true) neuralHits++
                    val wasStarted = gate.started
                    gate.observe(rms, neural)
                    if (gate.started && gate.quietBlocks == 0) lastVoiceNs = System.nanoTime()
                    capturedChunks.add(floatChunk)
                    if (!gate.started && capturedChunks.size > 8) capturedChunks.removeAt(0)
                    if (!wasStarted && gate.started) {
                        onsetBlock = totalChunks
                        mainHandler.post {
                            if (sessionSeq.get() == mySessionId) {
                                onBeginningOfSpeechListener?.invoke()
                                onEvent(VoiceEvent.PartialTranscript("Listening to you..."))
                            }
                        }
                    }
                    if (!gate.started && totalChunks >= 18 && maxObservedRms < 0.00025f) {
                        stopReason = "zero_signal_timeout"
                        isRecording = false
                        break
                    }
                    val userFinishedNaturally = gate.finished
                    val maxUtteranceReached = gate.started && capturedChunks.size >= 270
                    val initialSilenceTimeout = !gate.started && totalChunks >= 110

                    if (stopRequestedByUser) {
                        stopReason = "manual_stop"
                        isRecording = false
                        break
                    } else if (userFinishedNaturally) {
                        stopReason = if (sileroVad != null) "silero_vad_pause" else "energy_pause"
                        isRecording = false
                        break
                    } else if (maxUtteranceReached) {
                        stopReason = "max_26s"
                        isRecording = false
                        break
                    } else if (initialSilenceTimeout) {
                        stopReason = "no_speech_timeout"
                        isRecording = false
                        break
                    }
                }
            } catch (t: Throwable) {
                com.praxis.orbit.telemetry.OrbitEvalLogger.logError(context, "WHISPER_RECORD_ERROR | ${t.message}", t)
                if (sessionSeq.get() == mySessionId) {
                    mainHandler.post { if (sessionSeq.get() == mySessionId) onEvent(VoiceEvent.Error("Voice capture error.")) }
                }
                return@launch
            } finally {
                runCatching { sileroVad?.release() }
                runCatching { aec?.release() }
                runCatching { ns?.release() }
                runCatching { audioRecord.stop() }
                runCatching { audioRecord.release() }
            }

            com.praxis.orbit.telemetry.OrbitEvalLogger.log(
                context,
                "WHISPER_VAD | silero=${sileroVad != null} | src=$usedSource | inCall=$inCallMode | noise=${"%.4f".format(gate.noise)} | peakRms=${"%.4f".format(maxObservedRms)} | speechChunks=${gate.activeBlocks} | onset=${gate.onset} | onsetBlock=$onsetBlock | neuralHits=$neuralHits | gainMax=$maxGain | readyMs=$readyMs | totalChunks=$totalChunks | stop=$stopReason"
            )

            if (sessionSeq.get() != mySessionId) return@launch

            if (stopReason == "zero_signal_timeout") {
                mainHandler.post {
                    if (sessionSeq.get() != mySessionId) return@post
                    if (retrySource == null && usedSource != MediaRecorder.AudioSource.MIC) {
                        val next = if (usedSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                            MediaRecorder.AudioSource.VOICE_RECOGNITION else MediaRecorder.AudioSource.MIC
                        capture(onEvent, next, guarded, direct)
                    } else {
                        onEvent(VoiceEvent.Error("No microphone signal. Check the microphone and try again."))
                    }
                }
                return@launch
            }

            val shouldDecode = (gate.started || (stopReason == "manual_stop" && capturedChunks.size >= 4 && maxObservedRms >= 0.0006f)) && capturedChunks.isNotEmpty()
            if (!shouldDecode) {
                if (stopReason == "no_speech_timeout") {
                    mainHandler.post { onEvent(VoiceEvent.Error("Didn't hear any speech â€” tap the orb and speak clearly.")) }
                } else {
                    mainHandler.post { onEvent(VoiceEvent.Stopped) }
                }
                return@launch
            }

            mainHandler.post { onEvent(VoiceEvent.Processing) }

            val decodeStartNs = System.nanoTime()
            val totalSamples = capturedChunks.sumOf { it.size }
            val merged = FloatArray(totalSamples)
            var offset = 0
            var absMax = 0f
            for (c in capturedChunks) {
                System.arraycopy(c, 0, merged, offset, c.size)
                for (s in c) {
                    val a = abs(s)
                    if (a > absMax) absMax = a
                }
                offset += c.size
            }

            val filtered = if (direct) DirectSpeech.prepare(merged, gate.quietBlocks) else null
            // Normalize quiet smartphone mic capture up to ~0.45 peak so Whisper decodes accurately
            if (absMax in 0.0006f..0.30f) {
                val gain = (0.45f / absMax).coerceAtMost(30.0f)
                for (i in merged.indices) {
                    merged[i] = (merged[i] * gain).coerceIn(-0.98f, 0.98f)
                }
            }

            val padding = if (whisperMode) gate.decoderPaddingSamples(sampleRate) else 0
            val decoderInput = if (padding == 0) merged else merged.copyOf(totalSamples + padding)
            try {
                fun decodeClip(samples: FloatArray): String? = synchronized(nativeLock) {
                    if (sessionSeq.get() != mySessionId || recognizer !== rec) return@synchronized null
                    val stream = rec.createStream()
                    try {
                        stream.acceptWaveform(samples, sampleRate)
                        rec.decode(stream)
                        cleanWhisperArtifacts(rec.getResult(stream).text.trim())
                            .takeIf { it.any(Char::isLetterOrDigit) }.orEmpty()
                    } finally {
                        stream.release()
                    }
                }
                val primary = decodeClip(filtered ?: decoderInput) ?: return@launch
                val review = direct && DirectReview.review(primary)
                var reason = "skipped"
                var slowReason = "skipped"
                val selection = if (review) {
                    val alternate = decodeClip(decoderInput) ?: return@launch
                    val result = DirectReview.compare(primary, alternate)
                    reason = result.reason
                    if (result.text == primary && filtered != null && filtered.size <= sampleRate * 12 &&
                        DirectReview.retryName(primary) && sessionSeq.get() == mySessionId) {
                        val slow = decodeClip(DirectReview.slower(filtered)) ?: return@launch
                        val extra = DirectReview.compare(primary, slow)
                        slowReason = extra.reason
                        // A name retry cannot introduce numbers or override the numeric check.
                        extra.text ?: primary
                    } else result.text
                } else primary
                val disagreement = selection == null
                val cleaned = selection ?: primary
                if (sessionSeq.get() != mySessionId) return@launch
                val decodeMs = (System.nanoTime() - decodeStartNs) / 1_000_000L
                if (guarded) {
                    // Remove pre-roll and most trailing silence from the voice sample only.
                    val first = ((capturedChunks.size - (totalChunks - onsetBlock + 1) - 4) * pcmBuffer.size)
                        .coerceIn(0, totalSamples)
                    val last = (totalSamples - (gate.quietBlocks - 1).coerceAtLeast(0) * pcmBuffer.size)
                        .coerceIn(first, totalSamples)
                    val decision = when {
                        cleaned.isBlank() -> "noise" to -1.0
                        !isActive || sessionSeq.get() != mySessionId -> return@launch
                        direct && neuralHits < 4 -> "too_short" to -1.0
                        direct && DirectSpeech.fragment(cleaned, neuralHits) -> "fragment" to -1.0
                        direct && disagreement -> "uncertain" to -1.0
                        direct -> "accepted" to -1.0
                        else -> runCatching {
                            speaker.verify(merged.copyOfRange(first, last), cleaned, neuralHits)
                        }.getOrElse {
                            com.praxis.orbit.telemetry.OrbitEvalLogger.logWarn(context,
                                "VOICE_GATE_ERROR | type="+ it.javaClass.simpleName)
                            "unavailable" to -1.0
                        }
                    }
                    com.praxis.orbit.telemetry.OrbitEvalLogger.log(context,
                        "VOICE_GATE | decision=${decision.first} | reviewReason=$reason | slowReason=$slowReason | reviewed=$review | alternate=${cleaned != primary} | score=${decision.second} | hits=$neuralHits | decodeMs=$decodeMs")
                    if (decision.first != "accepted") {
                        mainHandler.post {
                            if (sessionSeq.get() == mySessionId) {
                                if (decision.first == "unavailable") onEvent(VoiceEvent.OfflineUnavailable("Voice check unavailable"))
                                else if (decision.first == "uncertain") onEvent(VoiceEvent.Error("direct_uncertain"))
                                else onEvent(VoiceEvent.Error("voice_gate"))
                            }
                        }
                        return@launch
                    }
                }
                com.praxis.orbit.telemetry.OrbitEvalLogger.log(
                    context,
                    "WHISPER_FINAL | tailSamples=$padding | decode=${decodeMs}ms | audioSec=${"%.1f".format(totalSamples / 16000f)} | text=\"$cleaned\""
                )
                if (cleaned.isNotBlank()) {
                    mainHandler.post { if (sessionSeq.get() == mySessionId) onEvent(VoiceEvent.FinalTranscript(cleaned, lastVoiceNs = lastVoiceNs)) }
                    // A/B probe only in the isolated test app. Never send the second
                    // transcript to the assistant or persist PCM. Skip obsolete sessions.
                    if (padding > 0 && context.packageName == "com.praxis.orbit.stt" &&
                        File(context.filesDir, "enable_tail_probe").isFile) {
                        scope.launch {
                            kotlinx.coroutines.delay(3200)
                            runCatching {
                                val baseline = synchronized(nativeLock) {
                                    if (sessionSeq.get() != mySessionId || recognizer !== rec) return@synchronized null
                                    val probe = rec.createStream()
                                    try {
                                        probe.acceptWaveform(merged, sampleRate)
                                        rec.decode(probe)
                                        cleanWhisperArtifacts(rec.getResult(probe).text.trim())
                                    } finally {
                                        probe.release()
                                    }
                                }
                                if (baseline != null) com.praxis.orbit.telemetry.OrbitEvalLogger.log(
                                    context, "WHISPER_AB | session=$mySessionId | original=$baseline | padded=$cleaned"
                                )
                            }.onFailure {
                                com.praxis.orbit.telemetry.OrbitEvalLogger.logWarn(context, "WHISPER_AB_ERROR | session=$mySessionId")
                            }
                        }
                    }
                } else {
                    com.praxis.orbit.telemetry.OrbitEvalLogger.log(context, "WHISPER_REJECT | reason=empty_or_noise")
                    mainHandler.post { if (sessionSeq.get() == mySessionId) onEvent(VoiceEvent.Error("Could not catch that.")) }
                }
            } catch (t: Throwable) {
                com.praxis.orbit.telemetry.OrbitEvalLogger.logError(context, "WHISPER_DECODE_ERROR | ${t.message}", t)
                mainHandler.post { onEvent(VoiceEvent.Error("Speech decode failed.")) }
            }
        }
    }

    override fun stopListening() {
        if (!isRecording) {
            fallback.stopListening()
            return
        }
        stopRequestedByUser = true
    }

    private fun cancelActiveRecording() {
        sessionSeq.incrementAndGet()
        isRecording = false
        stopRequestedByUser = false
        activeJob?.cancel()
        activeJob = null
    }

    override fun release() {
        cancelActiveRecording()
        fallback.release()
        speaker.release()
        val releasedSession = sessionSeq.get()
        scope.launch {
            synchronized(nativeLock) {
                if (sessionSeq.get() == releasedSession) {
                    runCatching { recognizer?.release() }
                    recognizer = null
                }
            }
        }
        activeCallback = null
    }
}
