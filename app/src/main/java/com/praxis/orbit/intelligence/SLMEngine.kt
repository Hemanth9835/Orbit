package com.praxis.orbit.intelligence

import com.praxis.orbit.models.TaskResponse

/**
 * Replaceable boundary for on-device Small Language Model implementations.
 * M1 uses [MockSLMEngine]; M4 plugs in the benchmark-selected local runtime.
 */
interface SLMEngine {
    val engineName: String
    val isMock: Boolean

    suspend fun initialize(): Boolean

    suspend fun extractTasks(userInput: String): TaskResponse

    suspend fun converse(
        userInput: String,
        memoryContext: String = "",
        conversationHistory: String = ""
    ): String {
        return if (memoryContext.isNotBlank()) {
            "Here is what I found in your private vault: $memoryContext"
        } else {
            "I'm here and ready. Ask me anything or tell me what to schedule."
        }
    }

    suspend fun converseInCall(
        userName: String,
        userInput: String,
        lifeDossier: String = "",
        conversationHistory: String = "",
        moodToneHint: String = "Keep a warm, natural best-friend tone."
    ): String {
        return converse(
            userInput = userInput,
            memoryContext = lifeDossier,
            conversationHistory = conversationHistory
        )
    }

    suspend fun converseInCallStreaming(
        userName: String,
        userInput: String,
        lifeDossier: String = "",
        conversationHistory: String = "",
        moodToneHint: String = "Keep a warm, natural best-friend tone.",
        onToken: (String) -> Unit
    ): String {
        val full = converseInCall(
            userName = userName,
            userInput = userInput,
            lifeDossier = lifeDossier,
            conversationHistory = conversationHistory,
            moodToneHint = moodToneHint
        )
        if (full.isNotEmpty()) onToken(full)
        return full
    }

    suspend fun proposeToolCall(
        userInput: String,
        currentDateTimeText: String = ""
    ): ToolCallProposal? = null

    fun release()
}
