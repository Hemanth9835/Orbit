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
            return raw
                .replace(Regex("""\[(?:BLANK_AUDIO|SILENCE|MUSIC|NOISE|INAUDIBLE|BL\b)[^\]]*\]?""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\((?:silence|music|noise|coughing|laughter|applause|breathing|sigh|sighs|snort|snortings?|inhale|exhale|inaudible|background\s+noise)\)""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\s+"""), " ")
                .trim()
        }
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
                minSilenceDuration = 0.65f,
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

    override fun startListening(onEvent: (VoiceEvent) -> Unit) {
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
                mainHandler.post { fallback.startListening(onEvent) }
                return@launch
            }

            val rec = ensureRecognizer()
            if (rec == null) {
                mainHandler.post { fallback.startListening(onEvent) }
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
            val primarySource = if (inCallMode) {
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
                mainHandler.post { fallback.startListening(onEvent) }
                return@launch
            }

            val sessionId = audioRecord.audioSessionId
            // Only attach hardware AEC/NS when inCallMode (VOICE_COMMUNICATION has active downlink ref);
            // outside Call Mode on MTK/Xiaomi HALs, attaching AEC/NS crushes -70 dBFS mic input to 0.0000!
            val aec = if (inCallMode && AcousticEchoCanceler.isAvailable()) {
                runCatching { AcousticEchoCanceler.create(sessionId)?.apply { enabled = true } }.getOrNull()
            } else null
            val ns = if (inCallMode && NoiseSuppressor.isAvailable()) {
                runCatching { NoiseSuppressor.create(sessionId)?.apply { enabled = true } }.getOrNull()
            } else null

            val pcmBuffer = ShortArray(1536) // 96 ms = 3 x 512-sample Silero VAD windows at 16 kHz
            val capturedChunks = ArrayList<FloatArray>(300)
            val sileroVad = createSileroVad()
            var speechStarted = false
            var speechChunkCount = 0
            var trailingSilenceChunks = 0
            var totalChunks = 0
            var ambientSum = 0f
            var noiseFloor = 0.002f
            var maxObservedRms = 0f
            var stopReason = "unknown"

            try {
                audioRecord.startRecording()
                mainHandler.post { onEvent(VoiceEvent.ListeningStarted) }

                while (isActive && isRecording && sessionSeq.get() == mySessionId) {
                    val read = audioRecord.read(pcmBuffer, 0, pcmBuffer.size)
                    if (read <= 0) continue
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

                    // Feed 512-sample frames into Silero Neural VAD when available
                    if (sileroVad != null && read >= 512) {
                        var offset = 0
                        while (offset + 512 <= read) {
                            sileroVad.acceptWaveform(floatChunk.copyOfRange(offset, offset + 512))
                            offset += 512
                        }
                    }

                    // Calibrate ambient room noise over first 300 ms (skip chunk 1 hardware click)
                    if (totalChunks <= 3) {
                        if (totalChunks >= 2) ambientSum += rms
                        if (totalChunks == 3) {
                            noiseFloor = (ambientSum / 2f).coerceIn(0.0004f, 0.012f)
                        }
                        capturedChunks.add(floatChunk)
                        continue
                    }

                    // Fail fast if MediaTek HAL delivers pure zero signal for 1.8s instead of hanging 9.5s
                    if (!speechStarted && totalChunks >= 18 && maxObservedRms < 0.00025f) {
                        stopReason = "zero_signal_timeout"
                        isRecording = false
                        break
                    }

                    val startThreshold = max(noiseFloor * 2.0f, 0.0020f)
                    val continueThreshold = max(noiseFloor * 1.4f, 0.0014f)
                    val rmsActive = if (!speechStarted) {
                        rms >= startThreshold || chunkPeak >= 0.012f
                    } else {
                        rms >= continueThreshold || chunkPeak >= 0.008f
                    }
                    val activeNow = sileroVad?.isSpeechDetected() ?: rmsActive

                    if (activeNow) {
                        if (!speechStarted) {
                            speechStarted = true
                            mainHandler.post {
                                onBeginningOfSpeechListener?.invoke()
                                onEvent(VoiceEvent.PartialTranscript("Listening to you..."))
                            }
                        }
                        speechChunkCount++
                        trailingSilenceChunks = 0
                        capturedChunks.add(floatChunk)
                    } else if (speechStarted) {
                        trailingSilenceChunks++
                        capturedChunks.add(floatChunk)
                    } else {
                        // Rolling ~480 ms pre-speech buffer so first syllable is never clipped
                        capturedChunks.add(floatChunk)
                        if (capturedChunks.size > 5) capturedChunks.removeAt(0)
                    }

                    val pauseNeeded = if (speechChunkCount >= 3) 11 else 15 // ~1.05s once fluent speech detected
                    val userFinishedNaturally = speechStarted && speechChunkCount >= 2 && trailingSilenceChunks >= pauseNeeded
                    val maxUtteranceReached = speechStarted && capturedChunks.size >= 270 // ~26s max single turn
                    val initialSilenceTimeout = !speechStarted && totalChunks >= 88 // ~8.5s total silence

                    if (stopRequestedByUser) {
                        stopReason = "manual_stop"
                        isRecording = false
                        break
                    } else if (userFinishedNaturally) {
                        stopReason = if (sileroVad != null) "silero_vad_pause" else "natural_pause_1.1s"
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
                    mainHandler.post { onEvent(VoiceEvent.Error("Voice capture error.")) }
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
                "WHISPER_VAD | silero=${sileroVad != null} | src=$usedSource | inCall=$inCallMode | noise=${"%.4f".format(noiseFloor)} | peakRms=${"%.4f".format(maxObservedRms)} | speechChunks=$speechChunkCount | totalChunks=$totalChunks | stop=$stopReason"
            )

            if (sessionSeq.get() != mySessionId) return@launch

            if (stopReason == "zero_signal_timeout") {
                if (usedSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION) {
                    // Retry with VOICE_RECOGNITION (no HW AEC/NS) before giving up on MediaTek/HyperOS HALs
                    com.praxis.orbit.telemetry.OrbitEvalLogger.logWarn(
                        context,
                        "WHISPER_RETRY_VOICE_RECOGNITION | reason=zero_signal_on_voice_comm"
                    )
                    val retryRec = openAudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                    if (retryRec != null) {
                        runCatching { retryRec.release() }
                        mainHandler.post { startListening(onEvent) }
                        return@launch
                    }
                }
                mainHandler.post { fallback.startListening(onEvent) }
                return@launch
            }

            val shouldDecode = (speechStarted || (stopReason == "manual_stop" && capturedChunks.size >= 4 && maxObservedRms >= 0.0006f)) && capturedChunks.isNotEmpty()
            if (!shouldDecode) {
                if (stopReason == "no_speech_timeout") {
                    mainHandler.post { onEvent(VoiceEvent.Error("Didn't hear any speech — tap the orb and speak clearly.")) }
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

            // Normalize quiet smartphone mic capture up to ~0.45 peak so Whisper decodes accurately
            if (absMax in 0.0006f..0.30f) {
                val gain = (0.45f / absMax).coerceAtMost(30.0f)
                for (i in merged.indices) {
                    merged[i] = (merged[i] * gain).coerceIn(-0.98f, 0.98f)
                }
            }

            val stream = rec.createStream()
            try {
                stream.acceptWaveform(merged, sampleRate)
                rec.decode(stream)
                val rawText = rec.getResult(stream).text.trim()
                val cleaned = cleanWhisperArtifacts(rawText)
                val decodeMs = (System.nanoTime() - decodeStartNs) / 1_000_000L
                com.praxis.orbit.telemetry.OrbitEvalLogger.log(
                    context,
                    "WHISPER_FINAL | decode=${decodeMs}ms | audioSec=${"%.1f".format(totalSamples / 16000f)} | text=\"$cleaned\""
                )
                if (cleaned.isNotBlank()) {
                    mainHandler.post { onEvent(VoiceEvent.FinalTranscript(cleaned)) }
                } else {
                    mainHandler.post { onEvent(VoiceEvent.Error("Could not catch that.")) }
                }
            } catch (t: Throwable) {
                com.praxis.orbit.telemetry.OrbitEvalLogger.logError(context, "WHISPER_DECODE_ERROR | ${t.message}", t)
                mainHandler.post { onEvent(VoiceEvent.Error("Speech decode failed.")) }
            } finally {
                runCatching { stream.release() }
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
        runCatching { recognizer?.release() }
        recognizer = null
        activeCallback = null
    }
}
