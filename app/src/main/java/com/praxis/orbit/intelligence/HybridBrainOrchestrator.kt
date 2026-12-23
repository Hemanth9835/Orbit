package com.praxis.orbit.intelligence

import com.praxis.orbit.models.TaskResponse

enum class HybridBrainMode {
    LOCAL_GPU_LITERT,
    SYNCING_IN_BACKGROUND
}

/**
 * Single-Brain Orchestrator:
 * Runs Google Gemma 4 E4B GPU (LiteRT-LM) 100% locally on-device with zero BYOK/GGUF/SpinQuant bloat.
 * When E4B is still syncing in the background on a fresh install, answers warmly while keeping
 * the user engaged with Orbit's <50ms actions, notifications, alarms, and quests.
 */
class HybridBrainOrchestrator(
    private val liteRtGpuEngine: LiteRtGpuSLMEngine,
    private val syncProgressProvider: () -> Int? = { null }
) : SLMEngine {

    fun activeMode(): HybridBrainMode =
        if (liteRtGpuEngine.isModelAvailable()) HybridBrainMode.LOCAL_GPU_LITERT
        else HybridBrainMode.SYNCING_IN_BACKGROUND

    override val engineName: String
        get() = when (activeMode()) {
            HybridBrainMode.LOCAL_GPU_LITERT -> liteRtGpuEngine.engineName
            HybridBrainMode.SYNCING_IN_BACKGROUND -> "Orbit Instant Actions (Brain Syncing)"
        }

    override val isMock: Boolean = false

    fun noteExternalExchange(userText: String, assistantReply: String) {
        liteRtGpuEngine.noteExternalExchange(userText, assistantReply)
    }

    fun consumeLastToolPills(): List<com.praxis.orbit.ui.EphemeralPill> =
        liteRtGpuEngine.consumeLastToolPills()

    suspend fun resetSession() {
        if (liteRtGpuEngine.isModelAvailable()) {
            liteRtGpuEngine.resetConversationSession()
        }
    }

    override suspend fun initialize(): Boolean =
        if (liteRtGpuEngine.isModelAvailable()) liteRtGpuEngine.initialize() else true

    suspend fun converseStreaming(
        userInput: String,
        memoryContext: String = "",
        conversationHistory: String = "",
        onToken: (String) -> Unit
    ): String {
        if (liteRtGpuEngine.isModelAvailable()) {
            return liteRtGpuEngine.converseStreaming(
                userInput = userInput,
                systemPersonaHint = memoryContext,
                onToken = onToken
            )
        }
        val pct = syncProgressProvider()
        val syncText = if (pct != null && pct in 0..99) "at $pct% syncing quietly" else "finishing background sync"
        val friendly = "My deep personal brain is $syncText right now — meanwhile, try asking me to set an alarm, schedule a call reminder, open an app, or check your missed calls!"
        onToken(friendly)
        return friendly
    }

    override suspend fun converse(
        userInput: String,
        memoryContext: String,
        conversationHistory: String
    ): String = converseStreaming(userInput, memoryContext, conversationHistory) {}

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
    ): String {
        if (liteRtGpuEngine.isModelAvailable()) {
            return liteRtGpuEngine.converseInCallStreaming(
                userName = userName,
                userInput = userInput,
                lifeDossier = lifeDossier,
                conversationHistory = conversationHistory,
                moodToneHint = moodToneHint,
                onToken = onToken
            )
        }
        val pct = syncProgressProvider()
        val syncText = if (pct != null && pct in 0..99) "at $pct% right now" else "still downloading in the background"
        val reply = "Hey $userName, my deep chat brain is $syncText. While it finishes, you can ask me to call or WhatsApp anyone, set a reminder call, or open any app!"
        onToken(reply)
        return reply
    }

    override suspend fun extractTasks(userInput: String): TaskResponse {
        FastIntentRouter.routeOrNull(userInput)?.let { return it }
        return MockSLMEngine().extractTasks(userInput)
    }

    override fun release() {
        liteRtGpuEngine.release()
    }
}
