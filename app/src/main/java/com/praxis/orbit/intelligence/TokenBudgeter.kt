package com.praxis.orbit.intelligence

import kotlin.math.ceil

/**
 * Deterministic token budget manager for small-context on-device SLMs (768–4096 tokens).
 * Prevents silent KV-cache overflow by reserving output tokens and trimming lower-priority
 * sections (conversation history -> memory context -> user input) in strict priority order.
 */
object TokenBudgeter {

    private const val CHARS_PER_TOKEN_CONSERVATIVE = 3.5

    data class BudgetedPromptParts(
        val systemPrompt: String,
        val memoryContext: String,
        val conversationHistory: String,
        val userInput: String,
        val estimatedInputTokens: Int,
        val wasTruncated: Boolean
    )

    fun estimateTokens(text: String): Int {
        if (text.isBlank()) return 0
        return ceil(text.length / CHARS_PER_TOKEN_CONSERVATIVE).toInt().coerceAtLeast(1)
    }

    fun fitToContextWindow(
        contextSize: Int,
        maxOutputTokens: Int,
        systemPrompt: String,
        memoryContext: String,
        conversationHistory: String,
        userInput: String,
        safetyMarginTokens: Int = 32
    ): BudgetedPromptParts {
        val maxInputTokens = (contextSize - maxOutputTokens - safetyMarginTokens).coerceAtLeast(128)
        val systemTokens = estimateTokens(systemPrompt)
        var remaining = (maxInputTokens - systemTokens).coerceAtLeast(64)

        var truncated = false

        // Priority 1: User input (always gets up to 50% of remaining budget, minimum 48 tokens)
        val userBudget = maxOf(48, remaining / 2)
        val fittedUser = trimToTokenBudget(userInput.trim(), userBudget)
        if (fittedUser.length < userInput.trim().length) truncated = true
        remaining = (remaining - estimateTokens(fittedUser)).coerceAtLeast(0)

        // Priority 2: Grounded vault/LifeGraph memory context (gets up to 65% of remaining)
        val memoryBudget = if (conversationHistory.isBlank()) remaining else (remaining * 65) / 100
        val fittedMemory = trimToTokenBudget(memoryContext.trim(), memoryBudget)
        if (fittedMemory.length < memoryContext.trim().length) truncated = true
        remaining = (remaining - estimateTokens(fittedMemory)).coerceAtLeast(0)

        // Priority 3: Recent conversation history (keep tail / most recent turns)
        val fittedHistory = trimHistoryTailToTokenBudget(conversationHistory.trim(), remaining)
        if (fittedHistory.length < conversationHistory.trim().length) truncated = true

        val totalEst = systemTokens +
            estimateTokens(fittedUser) +
            estimateTokens(fittedMemory) +
            estimateTokens(fittedHistory)

        return BudgetedPromptParts(
            systemPrompt = systemPrompt,
            memoryContext = fittedMemory,
            conversationHistory = fittedHistory,
            userInput = fittedUser,
            estimatedInputTokens = totalEst,
            wasTruncated = truncated
        )
    }

    private fun trimToTokenBudget(text: String, maxTokens: Int): String {
        if (text.isBlank() || maxTokens <= 0) return ""
        val maxChars = (maxTokens * CHARS_PER_TOKEN_CONSERVATIVE).toInt()
        if (text.length <= maxChars) return text
        return text.take(maxChars).trimEnd()
    }

    private fun trimHistoryTailToTokenBudget(history: String, maxTokens: Int): String {
        if (history.isBlank() || maxTokens <= 0) return ""
        val maxChars = (maxTokens * CHARS_PER_TOKEN_CONSERVATIVE).toInt()
        if (history.length <= maxChars) return history
        val lines = history.lines()
        val kept = ArrayDeque<String>()
        var chars = 0
        for (line in lines.asReversed()) {
            val needed = line.length + if (kept.isEmpty()) 0 else 1
            if (chars + needed > maxChars) break
            kept.addFirst(line)
            chars += needed
        }
        return kept.joinToString("\n")
    }
}
