package com.praxis.orbit.intelligence

import android.content.Context
import android.os.Build
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.tool
import com.praxis.orbit.models.TaskIntent
import com.praxis.orbit.models.TaskResponse
import com.praxis.orbit.telemetry.OrbitEvalLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class LiteRtBackendPreference(val label: String) {
    GPU("GPU (OpenCL)"),
    NPU_AUTO("NPU (Auto-Fallback)"),
    CPU("CPU")
}

enum class ConversationProfile {
    CHAT_NO_TOOLS,
    WITH_TOOLS
}

/**
 * Local Brain: Google LiteRT-LM running Apache-2.0 Gemma 4 E2B / E4B (.litertlm)
 * directly on the Android phone's GPU (OpenCL) or NPU delegate (when available)
 * with automatic GPU/CPU fallback.
 *
 * - Casual/chat turns route to a lightweight no-tool Conversation (zero @Tool schema overhead)
 * - Tool turns use compact @Tool schemas with sticky KV-cache reuse to avoid unnecessary rotations
 * - Zero API keys, 100% offline, streams tokens live straight into StreamingTtsBuffer.
 */
class LiteRtGpuSLMEngine(
    private val context: Context,
    private val modelFileProvider: () -> File?,
    private val backendPreferenceProvider: () -> LiteRtBackendPreference = { LiteRtBackendPreference.GPU },
    private val speculativeDecodingProvider: () -> Boolean = { false }
) : SLMEngine {

    override val engineName: String
        get() = "Gemma 4 $activeBackendLabel (LiteRT-LM Offline)"
    override val isMock: Boolean = false

    private val mutex = Mutex()
    private var engine: Engine? = null
    private var conversation: Conversation? = null
    private var loadedPath: String? = null
    private var loadedBackendPref: LiteRtBackendPreference? = null
    private var loadedSpeculativePref: Boolean? = null
    private var activeBackendLabel: String = "GPU"
    private var activeProfile: ConversationProfile? = null
    private var hasActiveTools: Boolean = false
    private var sessionTurnCount: Int = 0
    private var estimatedSessionTokens: Int = 0
    private var lastSyncedCommitmentsHash: Int = 0
    private var pinnedActiveDocumentLine: String = ""
    private val pendingExternalTurns = mutableListOf<String>()
    private val rollingSessionTurns = mutableListOf<String>()
    private val deviceToolSet = OrbitDeviceToolSet(context.applicationContext)

    fun consumeLastToolPills(): List<com.praxis.orbit.ui.EphemeralPill> =
        deviceToolSet.consumeTurnPills()

    fun noteExternalExchange(userText: String, assistantReply: String) {
        val u = userText.trim().take(120)
        val a = assistantReply.trim().take(140)
        if (u.isBlank() && a.isBlank()) return
        synchronized(pendingExternalTurns) {
            pendingExternalTurns.add("User: $u\nOrbit (completed): $a")
            while (pendingExternalTurns.size > 4) {
                pendingExternalTurns.removeAt(0)
            }
        }
        recordRollingTurn(u, a)
    }

    private fun recordRollingTurn(userText: String, assistantReply: String) {
        val u = userText.trim().take(90)
        val a = assistantReply.trim().take(100)
        if (u.isBlank() && a.isBlank()) return
        synchronized(rollingSessionTurns) {
            rollingSessionTurns.add("User: $u -> Orbit: $a")
            while (rollingSessionTurns.size > 8) {
                rollingSessionTurns.removeAt(0)
            }
        }
    }

    fun isModelAvailable(): Boolean {
        val f = modelFileProvider()
        return f != null && f.exists() && f.length() > 100_000_000L
    }

    override suspend fun initialize(): Boolean = mutex.withLock {
        initializeLocked()
    }

    @OptIn(ExperimentalApi::class)
    private fun applyExperimentalFlags(speculativeEnabled: Boolean) {
        runCatching {
            ExperimentalFlags.filterChannelContentFromKvCache = true
        }.onFailure {
            OrbitEvalLogger.logWarn(context, "GEMMA4_FLAG_FILTER_KV_UNSUPPORTED | ${it.message}")
        }
        runCatching {
            ExperimentalFlags.enableBenchmark = true
        }.onFailure {
            OrbitEvalLogger.logWarn(context, "GEMMA4_FLAG_BENCHMARK_UNSUPPORTED | ${it.message}")
        }
        runCatching {
            ExperimentalFlags.enableSpeculativeDecoding = if (speculativeEnabled) true else null
        }.onFailure {
            OrbitEvalLogger.logWarn(context, "GEMMA4_FLAG_SPEC_DECODE_UNSUPPORTED | ${it.message}")
        }
    }

    private fun initBackendEngine(modelPath: String, cacheDirPath: String, pref: LiteRtBackendPreference): Pair<Engine, String> {
        fun tryCreate(backend: Backend, label: String): Engine {
            val cfg = EngineConfig(
                modelPath = modelPath,
                backend = backend,
                maxNumTokens = MAX_ENGINE_TOKENS,
                cacheDir = cacheDirPath
            )
            return Engine(cfg).also { it.initialize() }.also {
                OrbitEvalLogger.log(context, "GEMMA4_BACKEND_OK | backend=$label")
            }
        }

        if (pref == LiteRtBackendPreference.CPU) {
            return tryCreate(Backend.CPU(), "CPU") to "CPU"
        }

        if (pref == LiteRtBackendPreference.NPU_AUTO) {
            val nativeLibDir = context.applicationInfo.nativeLibraryDir.orEmpty()
            val npuHint = isNpuDelegateLikelyAvailable(context)
            if (npuHint && nativeLibDir.isNotBlank()) {
                try {
                    return tryCreate(Backend.NPU(nativeLibDir), "NPU") to "NPU"
                } catch (npuEx: Throwable) {
                    OrbitEvalLogger.logWarn(context, "GEMMA4_NPU_FALLBACK_GPU | ${npuEx.message}")
                }
            } else {
                OrbitEvalLogger.log(context, "GEMMA4_NPU_UNAVAILABLE_FALLBACK_GPU | hw=${Build.HARDWARE}")
            }
        }

        return try {
            tryCreate(Backend.GPU(), "GPU") to "GPU"
        } catch (gpuEx: Throwable) {
            OrbitEvalLogger.logWarn(context, "GEMMA4_GPU_FALLBACK_CPU | ${gpuEx.message}")
            tryCreate(Backend.CPU(), "CPU") to "CPU"
        }
    }

    private suspend fun initializeLocked(): Boolean = withContext(Dispatchers.IO) {
        val modelFile = modelFileProvider() ?: return@withContext false
        if (!modelFile.exists() || modelFile.length() <= 0L) return@withContext false

        val desiredBackend = backendPreferenceProvider()
        val desiredSpec = speculativeDecodingProvider()

        if (engine != null &&
            loadedPath == modelFile.absolutePath &&
            loadedBackendPref == desiredBackend &&
            loadedSpeculativePref == desiredSpec
        ) {
            return@withContext true
        }

        closeInternal()

        return@withContext try {
            val cacheDirPath = File(context.cacheDir, "litert_gpu_cache").apply {
                mkdirs()
            }.absolutePath
            applyExperimentalFlags(desiredSpec)
            val (createdEngine, backendLabel) = initBackendEngine(modelFile.absolutePath, cacheDirPath, desiredBackend)
            activeBackendLabel = backendLabel
            engine = createdEngine
            loadedPath = modelFile.absolutePath
            loadedBackendPref = desiredBackend
            loadedSpeculativePref = desiredSpec
            preWarmGpuGraphLocked(createdEngine)
            // Default startup session is lightweight no-tool chat (zero @Tool schema prefill!)
            recreateConversationLocked("", profile = ConversationProfile.CHAT_NO_TOOLS)
            OrbitEvalLogger.log(
                context,
                "GEMMA4_INIT_OK | backend=$activeBackendLabel | pref=${desiredBackend.name} | specDecode=$desiredSpec | maxTok=$MAX_ENGINE_TOKENS | file=${modelFile.name} | cache=$cacheDirPath"
            )
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            OrbitEvalLogger.logError(context, "GEMMA4_INIT_FAILED | ${t.message}", t)
            closeInternal()
            false
        }
    }

    private fun recreateConversationLocked(
        extraContext: String,
        preserveRollingSummary: Boolean = false,
        profile: ConversationProfile = ConversationProfile.WITH_TOOLS
    ) {
        runCatching { conversation?.close() }
        synchronized(pendingExternalTurns) { pendingExternalTurns.clear() }
        val rollingBlock = if (preserveRollingSummary) {
            synchronized(rollingSessionTurns) {
                if (rollingSessionTurns.isEmpty()) "" else {
                    "Session Continuity So Far:\n" + rollingSessionTurns.joinToString("\n")
                }
            }
        } else {
            synchronized(rollingSessionTurns) { rollingSessionTurns.clear() }
            ""
        }
        val activeEngine = engine ?: return
        val systemText = buildString {
            appendLine("You are Orbit, the user's warm on-device Personal Assistant.")
            if (profile == ConversationProfile.WITH_TOOLS) {
                appendLine("Use tools for calls, messages, alarms, reminders, calendar, notes, lookups, vault docs, and saving facts.")
                appendLine("RULES: 1) Reminders: dayOffset=1 tomorrow; on 'not X, Y' pass replacesExisting='X'; clarify unclear times. 2) Vault/PDF/RC/insurance/screenshot: call searchConfidentialVault or read 'Recent Vault Docs'. 3) Ground strictly in context/tool outputs; if [FACTS]/[OPEN] already answers the question, reply directly without calling lookupPhoneInfo. 4) Silently infer minor voice-recognition typos from context; never parrot garbled words verbatim. 5) Reply in 1-2 short spoken sentences (<40 words).")
            } else {
                appendLine("Reply warmly and concisely in 1-2 short spoken sentences (<40 words). Ground strictly in provided context; never guess personal facts. Silently infer minor voice-recognition typos from context.")
            }
            if (rollingBlock.isNotBlank()) {
                appendLine()
                appendLine(if (profile == ConversationProfile.WITH_TOOLS) rollingBlock.take(220) else rollingBlock)
            }
            if (pinnedActiveDocumentLine.isNotBlank() && !extraContext.contains("Active Document:")) {
                appendLine()
                appendLine(pinnedActiveDocumentLine)
            }
            if (extraContext.isNotBlank()) {
                val extraLimit = if (profile == ConversationProfile.WITH_TOOLS) 760 else MAX_SYSTEM_EXTRA_CHARS
                appendLine()
                appendLine(extraContext.take(extraLimit))
            }
        }.trim()
        val created = if (profile == ConversationProfile.WITH_TOOLS) {
            val toolProvider = tool(deviceToolSet)
            runCatching {
                hasActiveTools = true
                activeProfile = ConversationProfile.WITH_TOOLS
                activeEngine.createConversation(
                    ConversationConfig(
                        systemInstruction = Contents.of(systemText),
                        tools = listOf(toolProvider),
                        samplerConfig = SamplerConfig(topK = 1, topP = 0.95, temperature = 0.0),
                        automaticToolCalling = true
                    )
                )
            }.getOrElse { err ->
                OrbitEvalLogger.logWarn(context, "GEMMA4_TOOLS_FALLBACK | ${err.message}")
                hasActiveTools = false
                activeProfile = ConversationProfile.CHAT_NO_TOOLS
                activeEngine.createConversation(
                    ConversationConfig(
                        systemInstruction = Contents.of(systemText),
                        samplerConfig = SamplerConfig(topK = 1, topP = 0.95, temperature = 0.0),
                        automaticToolCalling = false
                    )
                )
            }
        } else {
            hasActiveTools = false
            activeProfile = ConversationProfile.CHAT_NO_TOOLS
            activeEngine.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(systemText),
                    samplerConfig = SamplerConfig(topK = 1, topP = 0.95, temperature = 0.0),
                    automaticToolCalling = false
                )
            )
        }
        conversation = created
        sessionTurnCount = 0
        val toolOverhead = if (hasActiveTools) COMPACT_TOOL_SCHEMA_TOKEN_OVERHEAD else 0
        estimatedSessionTokens = TokenBudgeter.estimateTokens(systemText) + toolOverhead
        // Match the exact trimmed digest used on subsequent turns to avoid spurious Turn-1 delta injection!
        lastSyncedCommitmentsHash = trimCompactDigest(extractCommitmentsDigest(extraContext), MAX_DELTA_DIGEST_CHARS).hashCode()
    }

    private fun preWarmGpuGraphLocked(activeEngine: Engine) {
        // Lightweight 2-token OpenCL warmup without attaching all 9 @Tool schemas (~2s vs ~17.5s)
        val warmConv = runCatching {
            activeEngine.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of("Reply OK."),
                    samplerConfig = SamplerConfig(topK = 1, topP = 0.95, temperature = 0.0),
                    automaticToolCalling = false
                )
            )
        }.getOrNull() ?: return
        try {
            val t0 = System.nanoTime()
            // A blocking call on Dispatchers.IO keeps the native handle alive until return.
            OrbitEvalLogger.log(context, "GEMMA4_PREWARM_START | sync=true")
            warmConv.sendMessage(Message.of("ok"), emptyMap())
            val ms = (System.nanoTime() - t0) / 1_000_000L
            OrbitEvalLogger.log(context, "GEMMA4_PREWARM_OK | ms=$ms")
        } catch (t: Exception) {
            OrbitEvalLogger.logWarn(context, "GEMMA4_PREWARM_FAILED | type=${t.javaClass.simpleName}")
        } finally {
            runCatching { warmConv.close() }
        }
    }

    suspend fun resetConversationSession() = mutex.withLock {
        withContext(Dispatchers.IO) {
            recreateConversationLocked("", profile = ConversationProfile.CHAT_NO_TOOLS)
        }
    }

    /**
     * Multi-turn KV-cached streaming generation using LiteRT-LM's native Conversation Flow.
     * Routes casual/chat turns to a lightweight no-tool conversation when possible while
     * staying sticky on a warm tool session to avoid unnecessary KV rotations.
     */
    suspend fun converseStreaming(
        userInput: String,
        systemPersonaHint: String = "",
        onToken: (String) -> Unit
    ): String = mutex.withLock {
        val cleaned = userInput.trim()
        if (cleaned.isBlank()) return@withLock "I'm here — what's on your mind?"

        if (!initializeLocked()) {
            return@withLock "Gemma 4 brain isn't downloaded yet. Say a quick command or check Privacy & Calls."
        }
        deviceToolSet.resetTurnState()

        extractActiveDocumentLine(systemPersonaHint)?.let { pinnedActiveDocumentLine = it }

        val desiredProfile = classifyConversationProfile(cleaned, systemPersonaHint)
        val needsBudgetRotation = conversation == null ||
            sessionTurnCount >= MAX_SESSION_TURNS ||
            estimatedSessionTokens >= SOFT_ROTATE_TOKEN_THRESHOLD
        val targetProfile = resolveNextProfile(
            currentProfile = if (conversation == null) null else activeProfile,
            desiredProfile = desiredProfile,
            needsRotation = needsBudgetRotation
        )
        val needsProfileUpgrade = conversation != null && activeProfile != targetProfile

        if (needsBudgetRotation || needsProfileUpgrade) {
            val reason = when {
                conversation == null -> "init"
                sessionTurnCount >= MAX_SESSION_TURNS -> "max_turns"
                estimatedSessionTokens >= SOFT_ROTATE_TOKEN_THRESHOLD -> "token_budget"
                else -> "profile_${activeProfile?.name}_to_${targetProfile.name}"
            }
            if (sessionTurnCount > 0 || needsProfileUpgrade) {
                OrbitEvalLogger.log(
                    context,
                    "GEMMA4_ROTATE | reason=$reason | profile=${targetProfile.name} | prevTurns=$sessionTurnCount | prevTok=$estimatedSessionTokens | hasDoc=${pinnedActiveDocumentLine.isNotBlank()}"
                )
            }
            withContext(Dispatchers.IO) {
                recreateConversationLocked(
                    extraContext = systemPersonaHint,
                    preserveRollingSummary = sessionTurnCount > 0 || needsProfileUpgrade,
                    profile = targetProfile
                )
            }
        }

        val fastPathNote = synchronized(pendingExternalTurns) {
            if (pendingExternalTurns.isEmpty()) "" else {
                val joined = pendingExternalTurns.joinToString("\n")
                pendingExternalTurns.clear()
                "[Recent instant-mode turns already executed just moments ago:\n$joined]"
            }
        }

        // Always attach fresh [FACTS]/[OPEN] memory block on every turn (never hash-suppressed),
        // and inject compact commitments delta only when plans/alarms/contacts change.
        val kbMemoryLines = systemPersonaHint.lines()
            .map { it.trim() }
            .filter { it.startsWith("[FACTS]") || it.startsWith("[OPEN]") }
        val kbMemoryBlock = kbMemoryLines.joinToString("\n").take(640)
        val commitmentsDigest = trimCompactDigest(extractCommitmentsDigest(systemPersonaHint, includeKbLines = false), MAX_DELTA_DIGEST_CHARS)
        val commitmentsChanged = commitmentsDigest.isNotBlank() && commitmentsDigest.hashCode() != lastSyncedCommitmentsHash
        val prefixBlocks = buildList {
            if (kbMemoryBlock.isNotBlank()) {
                add("[Personal Memory (answer directly from these facts; match aliases/roles like roommate to the person named):\n$kbMemoryBlock]")
            }
            if (commitmentsChanged) {
                lastSyncedCommitmentsHash = commitmentsDigest.hashCode()
                add("[Active Plans/Contacts Update:\n$commitmentsDigest]")
            }
            if (fastPathNote.isNotBlank()) add(fastPathNote)
        }
        val messagePayload = if (prefixBlocks.isNotEmpty()) {
            "${prefixBlocks.joinToString("\n\n")}\n\n$cleaned"
        } else {
            cleaned
        }

        return@withLock withContext(Dispatchers.IO) {
            suspend fun runSingleAttempt(payload: String): String {
                val activeConv = conversation ?: error("Gemma 4 session unavailable.")
                val startNs = System.nanoTime()
                var firstTokenMs = -1L
                val full = StringBuilder()

                // Drain to the terminal callback even if the UI cancels. Never unlock
                // and close a conversation while native generation is in flight.
                val owner = currentCoroutineContext()
                owner.ensureActive()
                suspendCoroutine<Unit> { cont ->
                    activeConv.sendMessageAsync(
                        Message.of(payload),
                        object : MessageCallback {
                            override fun onMessage(message: Message) {
                                val token = message.toString()
                                if (token.isNotEmpty()) {
                                    if (firstTokenMs < 0L) {
                                        firstTokenMs = (System.nanoTime() - startNs) / 1_000_000L
                                    }
                                    full.append(token)
                                    if (owner.isActive) runCatching { onToken(token) }
                                }
                            }

                            @OptIn(ExperimentalApi::class)
                            override fun onDone() {
                                cont.resume(Unit)
                            }

                            override fun onError(throwable: Throwable) {
                                cont.resumeWithException(throwable)
                            }
                        }
                    )
                }
                // Query native counters outside the JNI callback, still under the mutex.
                sessionTurnCount++
                @OptIn(ExperimentalApi::class)
                val realTokenCount = runCatching { activeConv.getTokenCount() }.getOrDefault(-1)
                estimatedSessionTokens = if (realTokenCount > 0) {
                    realTokenCount
                } else {
                    estimatedSessionTokens +
                        TokenBudgeter.estimateTokens(payload) +
                        TokenBudgeter.estimateTokens(full.toString()) +
                        PER_TURN_HIDDEN_TOKEN_OVERHEAD
                }
                @OptIn(ExperimentalApi::class)
                val benchSuffix = runCatching {
                    val b = activeConv.getBenchmarkInfo()
                    " | prefillTok=${b.lastPrefillTokenCount} prefillTps=${"%.1f".format(b.lastPrefillTokensPerSecond)} decodeTok=${b.lastDecodeTokenCount} decodeTps=${"%.1f".format(b.lastDecodeTokensPerSecond)}"
                }.getOrDefault("")
                val totalMs = (System.nanoTime() - startNs) / 1_000_000L
                val reply = PromptTemplateManager.sanitizeSpokenCallOutput(full.toString(), maxSentences = 2)
                recordRollingTurn(cleaned.substringAfterLast("Primary User Utterance:", cleaned).take(90), reply)
                val msg = "GEMMA4_$activeBackendLabel | profile=${activeProfile?.name} | tools=$hasActiveTools | ttft=${firstTokenMs}ms | total=${totalMs}ms | turn=$sessionTurnCount | tok=$estimatedSessionTokens (real=${realTokenCount > 0})$benchSuffix | input=\"$cleaned\" | reply=\"$reply\""
                OrbitEvalLogger.log(context, msg)
                owner.ensureActive()
                return reply.ifBlank { "I'm with you - tell me a little more." }
            }

            try {
                runSingleAttempt(messagePayload)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                OrbitEvalLogger.logError(
                    context,
                    "GEMMA4_ROTATE_RETRY | turn=$sessionTurnCount | tok=$estimatedSessionTokens | profile=${activeProfile?.name}",
                    t
                )
                if (isEngineContextWedgedError(t.message)) {
                    // Full Engine teardown clears LiteRT-LM's locked ContextHandler (!HasProcessedContext / Status 11 / 3)
                    closeInternal()
                    if (initializeLocked()) {
                        recreateConversationLocked(systemPersonaHint, preserveRollingSummary = false, profile = targetProfile)
                    }
                } else {
                    recreateConversationLocked(systemPersonaHint, profile = targetProfile)
                }
                try {
                    runSingleAttempt(cleaned)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (retryErr: Throwable) {
                    OrbitEvalLogger.logError(
                        context,
                        "GEMMA4_GEN_FAILED | turn=$sessionTurnCount | tok=$estimatedSessionTokens",
                        retryErr
                    )
                    // Drop the broken Engine completely so the next turn starts with a clean ContextHandler
                    closeInternal()
                    "I hit a quick snag on the local GPU — say that one more time?"
                }
            }
        }
    }

    override suspend fun converse(
        userInput: String,
        memoryContext: String,
        conversationHistory: String
    ): String {
        val combinedContext = buildString {
            if (memoryContext.isNotBlank()) append(memoryContext).append("\n\n")
            if (conversationHistory.isNotBlank()) append("Recent Conversation:\n").append(conversationHistory)
        }.trim()
        return converseStreaming(userInput, combinedContext) {}
    }

    override suspend fun converseInCall(
        userName: String,
        userInput: String,
        lifeDossier: String,
        conversationHistory: String,
        moodToneHint: String
    ): String = converseInCallStreaming(
        userName = userName,
        userInput = userInput,
        lifeDossier = lifeDossier,
        conversationHistory = conversationHistory,
        moodToneHint = moodToneHint,
        onToken = {}
    )

    override suspend fun converseInCallStreaming(
        userName: String,
        userInput: String,
        lifeDossier: String,
        conversationHistory: String,
        moodToneHint: String,
        onToken: (String) -> Unit
    ): String = converseStreaming(
        userInput = userInput,
        systemPersonaHint = "User name: $userName. $moodToneHint\n" + callContext(userInput, lifeDossier),
        onToken = onToken
    )

    override suspend fun extractTasks(userInput: String): TaskResponse {
        FastIntentRouter.routeOrNull(userInput)?.let { return it }
        return DeterministicTaskParser.parseOrNull(userInput) ?: TaskResponse(
            intent = TaskIntent.UNKNOWN,
            tasks = emptyList(),
            missingInformation = emptyList(),
            requiresClarification = false,
            requiresApproval = true,
            rawInput = userInput
        )
    }

    /**
     * Native 2B audio-input turn (Content.AudioBytes + Content.Text) for audio-capable .litertlm models.
     * Returns null if the active model is text-only so callers can seamlessly fall back to Whisper + text.
     */
    suspend fun converseWithAudioStreaming(
        wavBytes: ByteArray,
        contextHint: String,
        onToken: (String) -> Unit
    ): String? = mutex.withLock {
        if (engine == null) return null
        val activeConv = conversation ?: return null
        return runCatching {
            val contentList = listOf(
                Content.AudioBytes(wavBytes),
                Content.Text(contextHint.take(MAX_SYSTEM_EXTRA_CHARS))
            )
            val sb = StringBuilder()
            val owner = currentCoroutineContext()
            suspendCoroutine<String> { cont ->
                activeConv.sendMessageAsync(
                    Message.of(contentList),
                    object : MessageCallback {
                        override fun onMessage(message: Message) {
                            val chunk = message.toString()
                            if (chunk.isNotEmpty()) {
                                sb.append(chunk)
                                if (owner.isActive) runCatching { onToken(chunk) }
                            }
                        }

                        override fun onDone() {
                            cont.resumeWith(Result.success(sb.toString().trim()))
                        }

                        override fun onError(throwable: Throwable) {
                            cont.resumeWith(Result.failure(throwable))
                        }
                    }
                )
            }
        }.onFailure { err ->
            OrbitEvalLogger.logWarn(context, "GEMMA4_AUDIO_FALLBACK_TEXT | ${err.message}")
        }.getOrNull()
    }

    override fun release() {
        // Queue behind any active send without blocking the main thread.
        CoroutineScope(Dispatchers.Default).launch(start = CoroutineStart.UNDISPATCHED) {
            mutex.withLock { withContext(Dispatchers.IO) { closeInternal() } }
        }
    }

    private fun closeInternal() {
        runCatching { conversation?.close() }
        runCatching { engine?.close() }
        conversation = null
        engine = null
        loadedPath = null
        loadedBackendPref = null
        loadedSpeculativePref = null
        activeProfile = null
        hasActiveTools = false
        sessionTurnCount = 0
        estimatedSessionTokens = 0
        lastSyncedCommitmentsHash = 0
    }

    companion object {
        private const val MAX_ENGINE_TOKENS = 2048
        internal const val COMPACT_TOOL_SCHEMA_TOKEN_OVERHEAD = 320
        private const val PER_TURN_HIDDEN_TOKEN_OVERHEAD = 96
        private const val SOFT_ROTATE_TOKEN_THRESHOLD = 1450
        internal const val MAX_SESSION_TURNS = 16
        private const val MAX_DELTA_DIGEST_CHARS = 700
        private const val MAX_SYSTEM_EXTRA_CHARS = 1400

        private val TOOL_INTENT_REGEX = Regex(
            """\b(?:call|dial|ring|whatsapp|sms|text|message|email|alarm|wake|timer|remind|reminder|reminders|cancel|delete|reschedule|postpone|briefing|check-in|checkin|calendar|meeting|event|schedule|book(?=\s+\w)|slot|note|notes|jot|grocery|list|launch|navigate|directions|maps|play|song|music|settings?|wifi|wi-fi|bluetooth|remember|save|store|goal|birthday|update|replace|change|missed|notification|notifications|expense|expenses|bill|bills|spend|spent|contact|contacts|number|phonebook|vault|doc|document|pdf|screenshot|image|photo|rc|insurance|policy|eway|e-way|nda|lease|pan|aadhaar|aadhar|passport|bank|lab|blood|medical|report|mask|redact|share|expiry|expires|valid)\b|^\s*open\b|\bopen\s+(?:the\s+)?(?:app|settings?|whatsapp|maps|chrome|camera|youtube|spotify|calendar|notes?|vault|pdf|doc|file|photo|image|screenshot|wifi|wi-fi|bluetooth)\b""",
            RegexOption.IGNORE_CASE
        )

        private val ACTIVE_DOC_FOLLOWUP_REGEX = Regex(
            """\b(?:it|this|that|document|doc|file|expiry|expires|valid|number|details?|read|explain|decode|share|mask)\b""",
            RegexOption.IGNORE_CASE
        )

        internal fun classifyConversationProfile(userInput: String, extraContext: String = ""): ConversationProfile {
            val cleaned = userInput.trim()
            if (cleaned.isEmpty()) return ConversationProfile.CHAT_NO_TOOLS
            if (TOOL_INTENT_REGEX.containsMatchIn(cleaned)) {
                return ConversationProfile.WITH_TOOLS
            }
            if (extraContext.contains("Active Document:") && ACTIVE_DOC_FOLLOWUP_REGEX.containsMatchIn(cleaned)) {
                return ConversationProfile.WITH_TOOLS
            }
            return ConversationProfile.CHAT_NO_TOOLS
        }

        /**
         * Avoids unnecessary KV rotations by keeping a warm WITH_TOOLS conversation alive
         * on casual follow-ups when still within token/turn budget.
         */
        internal fun resolveNextProfile(
            currentProfile: ConversationProfile?,
            desiredProfile: ConversationProfile,
            needsRotation: Boolean
        ): ConversationProfile {
            if (currentProfile == null || needsRotation) return desiredProfile
            if (currentProfile == ConversationProfile.WITH_TOOLS && desiredProfile == ConversationProfile.CHAT_NO_TOOLS) {
                return ConversationProfile.WITH_TOOLS
            }
            return desiredProfile
        }

        internal fun isNpuDelegateLikelyAvailable(context: Context): Boolean {
            val libDir = context.applicationInfo.nativeLibraryDir?.let { File(it) }
            val hasBundledDelegate = libDir?.listFiles()?.any { f ->
                val name = f.name.lowercase()
                name.contains("qnn") || name.contains("neuron") || name.contains("npu")
            } == true
            if (hasBundledDelegate) return true
            val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}".lowercase()
            } else {
                Build.HARDWARE.lowercase()
            }
            return soc.contains("qualcomm") || soc.contains("qcom") || soc.contains("sm8") ||
                soc.contains("mediatek") || soc.contains("mt6") || soc.contains("dimensity") ||
                soc.contains("tensor")
        }

        internal fun extractActiveDocumentLine(fullContext: String): String? {
            return fullContext.lines()
                .map { it.trim() }
                .firstOrNull { it.startsWith("Active Document:") && it.length > 18 }
                ?.take(420)
        }

        // Keep full context for requests, personal references and follow-ups. For
        // standalone statements, avoid prefilling unrelated plans and vault entries.
        private val contextCue = Regex(
            """(?i)\b(i|my|me|mine|we|us|our|you|your|it|this|that|those|them|he|she|his|her|they|what|why|when|how|who|where|which|can|could|would|should|tell|give|show|find|help|today|tomorrow|yesterday|next|last|again|more)\b"""
        )
        internal fun callContext(input: String, dossier: String): String {
            if (input.contains('?') || input.count { it == ' ' } < 3 ||
                contextCue.containsMatchIn(input) || TOOL_INTENT_REGEX.containsMatchIn(input) ||
                dossier.contains("Active Document:") || dossier.contains("Active Incoming Reminder Call Topic:")) {
                return dossier
            }
            val terms = input.lowercase().split(Regex("""[^\p{L}\p{N}]+"""))
                .filter { it.length >= 4 }.toSet()
            if (terms.isEmpty()) return dossier
            return dossier.lineSequence().filter { line ->
                terms.any { line.contains(it, ignoreCase = true) }
            }.distinct().joinToString("\n").take(320)
        }

        internal fun trimCompactDigest(digest: String, maxChars: Int = MAX_DELTA_DIGEST_CHARS): String {
            if (digest.length <= maxChars) return digest
            return digest.take(maxChars).substringBeforeLast('\n', digest.take(maxChars)).trimEnd()
        }

        internal fun isEngineContextWedgedError(message: String?): Boolean {
            val m = message?.lowercase() ?: return false
            return m.contains("hasprocessedcontext") ||
                m.contains("status code: 11") ||
                m.contains("status code: 13") ||
                m.contains("status code: 3") ||
                m.contains("rewind to time_step") ||
                m.contains("max tokens") ||
                m.contains("enqueue all requested tokens")
        }

        internal fun extractCommitmentsDigest(fullContext: String, includeKbLines: Boolean = true): String {
            if (fullContext.isBlank()) return ""
            val lines = fullContext.lines()
            val kept = mutableListOf<String>()
            var keepNextIndented = false
            for (line in lines) {
                val t = line.trim()
                val isKbLine = t.startsWith("[FACTS]") || t.startsWith("[OPEN]")
                val isKeyLine = t.startsWith("- Alarm:") ||
                    t.startsWith("- Reminder:") ||
                    t.startsWith("- Plan:") ||
                    t.startsWith("- Calendar:") ||
                    t.startsWith("Today's Real Calendar:") ||
                    t.startsWith("Tomorrow's Real Calendar:") ||
                    t.startsWith("Orbit Proactive Check-in Calls:") ||
                    t.startsWith("Matching Contacts:") ||
                    t.startsWith("Nearby Contacts in Phonebook:") ||
                    t.startsWith("Contacts Status:") ||
                    t.startsWith("Active Incoming Reminder Call Topic:") ||
                    t.startsWith("Last Talk (") ||
                    t.startsWith("Open Threads:") ||
                    t.startsWith("Active Goals:") ||
                    t.startsWith("Postponed Watchlist:") ||
                    t.startsWith("Open Decisions:") ||
                    t.startsWith("Routines:") ||
                    t.startsWith("Connected Memories:") ||
                    t.startsWith("Recent Vault Docs:") ||
                    t.startsWith("Active Document:") ||
                    t.startsWith("Life Connections:") ||
                    (includeKbLines && isKbLine) ||
                    t.startsWith("- ") && keepNextIndented ||
                    t.startsWith("Executed on User's Phone Just Now") ||
                    t.startsWith("User confirmed pending plans")
                if (isKeyLine) {
                    kept += line
                    keepNextIndented = t.startsWith("Executed on User's Phone Just Now") ||
                        t.startsWith("Recent Vault Docs:") ||
                        t.startsWith("Active Document:")
                } else if (keepNextIndented && t.isNotBlank() && !t.endsWith(":")) {
                    kept += line
                } else {
                    keepNextIndented = false
                }
            }
            return kept.joinToString("\n")
        }
    }
}
