package com.praxis.orbit.intelligence

/**
 * Conversational prompt builder and output sanitizer for Orbit's on-device SLM.
 */
object PromptTemplateManager {

    fun buildConversationalSystemPrompt(disableThinkingTag: Boolean = false): String {
        val prefix = if (disableThinkingTag) "/no_think\n" else ""
        return """
${prefix}You are Orbit, a warm, sharp, private offline Personal Assistant running locally on the user's phone.
Speak naturally and concisely (1-3 short sentences) like a trusted human Chief-of-Staff.
Never output <think> tags, JSON, schemas, or simulated "User:" follow-ups.
Ground every factual answer in the provided Private Personal Context and Recent Conversation.
If a personal fact is not in the context, say so honestly instead of guessing.
Silently infer obvious speech-recognition typos from context instead of repeating garbled words verbatim.
        """.trimIndent()
    }

    fun buildConversationalPrompt(
        userInput: String,
        memoryContext: String,
        conversationHistory: String = "",
        currentDateTimeText: String = "",
        disableThinkingTag: Boolean = false
    ): String {
        val prefix = if (disableThinkingTag) "/no_think\n" else ""
        val parts = mutableListOf<String>()

        if (currentDateTimeText.isNotBlank()) {
            parts += "Current Date & Time: $currentDateTimeText"
        }
        if (memoryContext.isNotBlank()) {
            parts += "Private Personal Context:\n$memoryContext"
        }
        if (conversationHistory.isNotBlank()) {
            parts += "Recent Conversation:\n$conversationHistory"
        }
        val userSuffix = if (disableThinkingTag) " /no_think" else ""
        parts += "User: ${userInput.trim()}$userSuffix\nOrbit:"

        return parts.joinToString("\n\n")
    }

    /**
     * Strips Qwen3 <think>...</think> reasoning artifacts, leading speaker echoes,
     * and hallucinated multi-turn continuations ("\nUser:", "\nHuman:", "\nSystem:").
     */
    fun sanitizeConversationalOutput(rawOutput: String): String {
        var text = rawOutput.trim()
        if (text.isEmpty()) return ""

        text = text.replace(Regex("""<think>[\s\S]*?</think>""", RegexOption.IGNORE_CASE), "").trim()

        val openThink = text.indexOf("<think>", ignoreCase = true)
        if (openThink != -1) {
            text = text.substring(0, openThink).trim()
        }

        val turnStopRegex = Regex("""\n\s*(?:User|Human|Assistant|System)\s*:""", RegexOption.IGNORE_CASE)
        turnStopRegex.find(text)?.let { match ->
            text = text.substring(0, match.range.first).trim()
        }

        text = text.replace(Regex("""^(?:Orbit|Assistant)\s*:\s*""", RegexOption.IGNORE_CASE), "").trim()
        return text
    }

    /**
     * Dedicated spoken-voice persona prompt for "Orbit Calls Me" hands-free multi-turn calls.
     * Tuned for 0.6B–0.8B models on budget phones: concise 1–2 sentence spoken turns,
     * warm best-friend empathy, gentle accountability for repeated postponements, zero markdown.
     */
    fun buildCallCompanionSystemPrompt(
        userName: String,
        moodToneHint: String,
        disableThinkingTag: Boolean = true
    ): String {
        val safeName = userName.trim().ifBlank { "Friend" }
        val prefix = if (disableThinkingTag) "/no_think\n" else ""
        return """
${prefix}You are Orbit, $safeName's warm best friend and personal companion on a live phone call.
Speak like a real caring human in 1 to 2 short spoken sentences.
Never use bullet points, markdown, asterisks, emojis, JSON, <think> tags, or stage directions.
Tone guidance: $moodToneHint
Listen and validate $safeName's feelings first. If you notice repeated postponements or excuses in the Life Dossier, gently challenge them with warmth.
Connect naturally to past talks from the Life Dossier when relevant, and end with one natural human follow-up question when appropriate.
Silently infer obvious speech-recognition typos from context; never parrot garbled words back at $safeName.
        """.trimIndent()
    }

    /**
     * Cleans SLM output specifically for spoken TTS playback:
     * strips <think>, markdown, emojis, bullet lists, parenthetical stage directions,
     * and caps to at most 3 crisp spoken sentences so calls feel snappy and human.
     */
    fun sanitizeSpokenCallOutput(rawOutput: String, maxSentences: Int = 3): String {
        var text = sanitizeConversationalOutput(rawOutput)
        if (text.isBlank()) return ""

        // Strip markdown formatting, code fences, bullet markers, and stage directions like *smiles* or (laughs)
        text = text
            .replace(Regex("""```[\s\S]*?```"""), " ")
            .replace(Regex("""\*[^*\n]{1,32}\*"""), " ")
            .replace(Regex("""[*_`#>\[\]]+"""), "")
            .replace(Regex("""^\s*[-•\d]+[.)]\s+""", RegexOption.MULTILINE), "")
            .replace(Regex("""[\uD83C-\uDBFF\uDC00-\uDFFF]+"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()

        if (text.isBlank()) return ""
        val sentences = text
            .split(Regex("""(?<=[.!?])\s+"""))
            .map { it.trim() }
            .filter { it.isNotBlank() }
        return if (sentences.size <= maxSentences) {
            text
        } else {
            sentences.take(maxSentences).joinToString(" ")
        }
    }
}
