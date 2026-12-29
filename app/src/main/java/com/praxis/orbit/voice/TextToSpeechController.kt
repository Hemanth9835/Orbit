package com.praxis.orbit.voice

import android.content.Context
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * Offline-capable Android TextToSpeech wrapper held as a single lifecycle-managed instance.
 * Supports:
 * - Standard chat readback (`speak`)
 * - Sentence-streamed emotional prosody readback (`speakWithProsody`) for hands-free Call Mode
 *   where Sentence 1 starts playing immediately via QUEUE_FLUSH and Sentences 2..N chain via QUEUE_ADD,
 *   firing `onAllDone` strictly when the final sentence finishes (to auto-rearm hands-free listening).
 */
class TextToSpeechController(context: Context) : TextToSpeech.OnInitListener {

    private data class QueuedProsodyRequest(
        val text: String,
        val speechRate: Float,
        val pitch: Float,
        val onStart: (() -> Unit)?,
        val onAllDone: (() -> Unit)?
    )

    private val appContext = context.applicationContext
    private val neuralTts = SherpaNeuralTtsEngine(appContext)
    private var tts: TextToSpeech? = TextToSpeech(appContext, this)
    private var isReady = false
    private val pendingQueue = ArrayDeque<String>()
    private var pendingProsody: QueuedProsodyRequest? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val utteranceSeq = AtomicInteger(0)

    @Volatile
    private var activeStreamUsedNeural = false

    @Volatile
    private var inCallAudioRouting = false

    private val utteranceSentenceMap = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val spokenSentencesInTurn = java.util.Collections.synchronizedList(mutableListOf<String>())

    init {
        // Lazy-load VITS Neural TTS only if Android system TTS fails (saves ~100s MB Native Heap/SwapPss).
    }

    fun warmupNeuralTtsIfReady() {
        Thread({
            neuralTts.initializeIfAvailable()
        }, "orbit-neural-tts-init").apply { isDaemon = true }.start()
    }

    @Volatile
    private var activeFirstUtteranceId: String? = null

    @Volatile
    private var activeTerminalUtteranceId: String? = null

    @Volatile
    private var onStartCallback: (() -> Unit)? = null

    @Volatile
    private var onAllDoneCallback: (() -> Unit)? = null

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val engine = tts
            val sysLocale = Locale.getDefault()
            val tzId = java.util.TimeZone.getDefault().id
            val preferIndianEnglish = sysLocale.language.equals("en", ignoreCase = true) &&
                (sysLocale.country.equals("IN", ignoreCase = true) ||
                    tzId == "Asia/Kolkata" || tzId == "Asia/Calcutta")
            val chosenLocale = if (preferIndianEnglish) Locale.forLanguageTag("en-IN") else sysLocale
            var langResult = engine?.setLanguage(chosenLocale) ?: TextToSpeech.LANG_NOT_SUPPORTED
            if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                langResult = engine?.setLanguage(sysLocale) ?: TextToSpeech.LANG_NOT_SUPPORTED
            }
            if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine?.setLanguage(Locale.US)
            }
            attachProgressListener()
            applyAudioAttributes(inCallAudioRouting)
            isReady = true
            while (pendingQueue.isNotEmpty()) {
                val next = pendingQueue.removeFirst()
                tts?.speak(next, TextToSpeech.QUEUE_ADD, null, nextUtteranceId("chat"))
            }
            pendingProsody?.let { req ->
                pendingProsody = null
                speakWithProsody(
                    text = req.text,
                    speechRate = req.speechRate,
                    pitch = req.pitch,
                    onFirstSentenceStart = req.onStart,
                    onAllDone = req.onAllDone
                )
            }
        } else {
            // Android system TTS failed; lazily warm up offline VITS neural fallback.
            warmupNeuralTtsIfReady()
            // If TTS engine fails to initialize, never deadlock call-mode callbacks.
            val cb = pendingProsody?.onAllDone
            pendingProsody = null
            cb?.let { mainHandler.post(it) }
        }
    }

    private fun attachProgressListener() {
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                if (utteranceId != null) {
                    utteranceSentenceMap.remove(utteranceId)?.let { startedSentence ->
                        spokenSentencesInTurn.add(startedSentence)
                    }
                    if (utteranceId == activeFirstUtteranceId) {
                        val cb = onStartCallback
                        activeFirstUtteranceId = null
                        cb?.let { mainHandler.post(it) }
                    }
                }
            }

            override fun onDone(utteranceId: String?) {
                if (utteranceId != null && utteranceId == activeTerminalUtteranceId) {
                    val cb = onAllDoneCallback
                    activeTerminalUtteranceId = null
                    onAllDoneCallback = null
                    cb?.let { mainHandler.post(it) }
                }
            }

            @Deprecated("Deprecated in Android API")
            override fun onError(utteranceId: String?) {
                handleError(utteranceId)
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                handleError(utteranceId)
            }

            private fun handleError(utteranceId: String?) {
                if (utteranceId != null && utteranceId == activeTerminalUtteranceId) {
                    val cb = onAllDoneCallback
                    activeTerminalUtteranceId = null
                    onAllDoneCallback = null
                    cb?.let { mainHandler.post(it) }
                }
            }
        })
    }

    fun setCallAudioRouting(inCall: Boolean) {
        inCallAudioRouting = inCall
        if (isReady) {
            applyAudioAttributes(inCall)
        }
    }

    private fun applyAudioAttributes(inCall: Boolean) {
        val engine = tts ?: return
        val usage = if (inCall) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_ASSISTANT
        runCatching {
            engine.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
        }
    }

    fun speak(text: String) {
        val cleaned = text.trim()
        if (cleaned.isBlank()) return
        clearActiveCallbacks()
        // Keep one unified Android TTS voice across every turn so proper nouns never flip male/female;
        // use Sherpa Neural TTS only as emergency fallback when Android TTS isn't ready/available.
        if (!isReady && neuralTts.isInitialized() && neuralTts.canSynthesizeNaturally(cleaned)) {
            tts?.stop()
            neuralTts.speakSentences(listOf(cleaned))
            return
        }
        if (!isReady) {
            if (pendingQueue.size >= 4) pendingQueue.removeFirst()
            pendingQueue.addLast(cleaned)
            return
        }
        tts?.setSpeechRate(1.0f)
        tts?.setPitch(1.0f)
        tts?.speak(cleaned, TextToSpeech.QUEUE_FLUSH, null, nextUtteranceId("chat"))
    }

    /**
     * Sentence-streamed emotional speech synthesis for "Orbit Calls Me" hands-free mode.
     * Queues sentence 1 immediately via QUEUE_FLUSH and remaining sentences via QUEUE_ADD
     * so audio begins with minimal latency and auto-rearms listening strictly on completion.
     */
    fun speakWithProsody(
        text: String,
        speechRate: Float = 1.0f,
        pitch: Float = 1.0f,
        onFirstSentenceStart: (() -> Unit)? = null,
        onAllDone: (() -> Unit)? = null
    ) {
        val sentences = splitIntoSpokenSentences(text)
        if (sentences.isEmpty()) {
            onAllDone?.let { mainHandler.post(it) }
            return
        }
        if (!isReady && neuralTts.isInitialized() && sentences.all { neuralTts.canSynthesizeNaturally(it) }) {
            clearActiveCallbacks()
            tts?.stop()
            neuralTts.speakSentences(
                sentences = sentences,
                speechRate = speechRate,
                onFirstChunkStart = onFirstSentenceStart,
                onAllDone = onAllDone
            )
            return
        }
        if (!isReady) {
            pendingProsody = QueuedProsodyRequest(
                text = text,
                speechRate = speechRate,
                pitch = pitch,
                onStart = onFirstSentenceStart,
                onAllDone = onAllDone
            )
            return
        }

        val engine = tts
        if (engine == null) {
            onAllDone?.let { mainHandler.post(it) }
            return
        }

        clearActiveCallbacks()
        spokenSentencesInTurn.clear()
        utteranceSentenceMap.clear()
        engine.setSpeechRate(speechRate.coerceIn(0.75f, 1.35f))
        engine.setPitch(pitch.coerceIn(0.80f, 1.25f))

        val ids = sentences.map { nextUtteranceId("call") }
        activeFirstUtteranceId = ids.first()
        activeTerminalUtteranceId = ids.last()
        onStartCallback = onFirstSentenceStart
        onAllDoneCallback = onAllDone

        sentences.forEachIndexed { index, sentence ->
            utteranceSentenceMap[ids[index]] = sentence
            val mode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val res = engine.speak(sentence, mode, null, ids[index])
            if (res == TextToSpeech.ERROR) {
                utteranceSentenceMap.remove(ids[index])
                if (index == sentences.lastIndex) {
                    val cb = onAllDoneCallback
                    clearActiveCallbacks()
                    cb?.let { mainHandler.post(it) }
                }
            }
        }
    }

    fun enqueueStreamedSentence(
        sentence: String,
        flushFirst: Boolean,
        speechRate: Float = 1.0f,
        pitch: Float = 1.0f,
        onPlaybackStart: (() -> Unit)? = null
    ) {
        val cleaned = sentence
            .replace(Regex("""[*_`#]+"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (cleaned.isBlank()) return
        val useEmergencyNeural = (!isReady || tts == null) &&
            neuralTts.isInitialized() && neuralTts.canSynthesizeNaturally(cleaned)
        if (flushFirst) {
            spokenSentencesInTurn.clear()
            utteranceSentenceMap.clear()
            activeStreamUsedNeural = useEmergencyNeural
            if (useEmergencyNeural) tts?.stop() else neuralTts.stop()
        }
        if (activeStreamUsedNeural && useEmergencyNeural) {
            spokenSentencesInTurn.add(cleaned)
            neuralTts.enqueueStreamedSentence(cleaned, flushFirst = flushFirst, speechRate = speechRate, onPlaybackStart = onPlaybackStart)
            return
        }
        activeStreamUsedNeural = false
        if (!isReady) {
            pendingQueue.addLast(cleaned)
            return
        }
        tts?.setSpeechRate(speechRate.coerceIn(0.75f, 1.35f))
        tts?.setPitch(pitch.coerceIn(0.8f, 1.25f))
        val mode = if (flushFirst) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        val uttId = nextUtteranceId("stream")
        if (flushFirst) {
            onStartCallback = onPlaybackStart
            activeFirstUtteranceId = uttId
        }
        utteranceSentenceMap[uttId] = cleaned
        tts?.speak(cleaned, mode, null, uttId)
    }

    /**
     * Marks the end of a streamed TTS sequence so [onAllDone] fires strictly after the
     * final queued sentence finishes playing (never cutting off streamed speech).
     */
    fun notifyStreamCompleted(onAllDone: () -> Unit) {
        if (activeStreamUsedNeural) {
            activeStreamUsedNeural = false
            neuralTts.notifyStreamCompleted(onAllDone)
            return
        }
        if (!isReady || tts == null) {
            mainHandler.post(onAllDone)
            return
        }
        val terminalId = nextUtteranceId("stream_done")
        activeTerminalUtteranceId = terminalId
        onAllDoneCallback = onAllDone
        tts?.playSilentUtterance(120L, TextToSpeech.QUEUE_ADD, terminalId)
    }

    fun consumeSpokenPrefixOnInterrupt(): String {
        val spoken = synchronized(spokenSentencesInTurn) {
            spokenSentencesInTurn.joinToString(" ").trim()
        }
        stop()
        return spoken
    }

    fun stop() {
        pendingQueue.clear()
        pendingProsody = null
        activeStreamUsedNeural = false
        spokenSentencesInTurn.clear()
        utteranceSentenceMap.clear()
        clearActiveCallbacks()
        neuralTts.stop()
        tts?.stop()
    }

    fun release() {
        stop()
        neuralTts.release()
        tts?.shutdown()
        tts = null
        isReady = false
    }

    private fun clearActiveCallbacks() {
        activeFirstUtteranceId = null
        activeTerminalUtteranceId = null
        onStartCallback = null
        onAllDoneCallback = null
    }

    private fun nextUtteranceId(prefix: String): String =
        "orbit_${prefix}_${utteranceSeq.incrementAndGet()}_${System.nanoTime()}"

    companion object {
        /**
         * Splits spoken text into natural sentences for low-latency sentence-streamed TTS.
         * Strips markdown markers so Android Neural TTS never reads asterisks or bullet syntax.
         */
        val abbreviations = setOf("mr.", "mrs.", "ms.", "dr.", "a.m.", "p.m.", "rs.", "e.g.", "i.e.", "vs.")
        fun splitIntoSpokenSentences(raw: String): List<String> {
            val cleaned = raw
                .replace(Regex("""[*_`#]+"""), "")
                .replace(Regex("""^\s*[-•]\s+""", RegexOption.MULTILINE), "")
                .replace(Regex("""\s+"""), " ")
                .trim()
            if (cleaned.isBlank()) return emptyList()
            val out = mutableListOf<String>()
            var start = 0
            for (i in cleaned.indices) {
                val c = cleaned[i]
                if (c == '.' || c == '!' || c == '?') {
                    if (c == '.') {
                        val subLower = cleaned.substring(start, i + 1).lowercase(Locale.ROOT)
                        if (abbreviations.any { abbr -> subLower.endsWith(abbr) }) continue
                        if (i > 0 && cleaned[i - 1].isDigit() && i + 1 < cleaned.length && cleaned[i + 1].isDigit()) continue
                    }
                    val atEnd = i == cleaned.lastIndex
                    val nextSpace = !atEnd && cleaned[i + 1].isWhitespace()
                    if (atEnd || nextSpace) {
                        val seg = cleaned.substring(start, i + 1).trim()
                        if (seg.isNotBlank()) out += seg
                        start = i + 1
                    }
                }
            }
            if (start < cleaned.length) {
                val tail = cleaned.substring(start).trim()
                if (tail.isNotBlank()) out += tail
            }
            return out
        }
    }
}
