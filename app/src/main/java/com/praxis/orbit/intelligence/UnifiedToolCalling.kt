package com.praxis.orbit.intelligence

import org.json.JSONObject
import java.util.Locale

enum class OrbitToolName {
    SCHEDULE_ACTION,
    LOG_FINANCE,
    SAVE_PERSON,
    SAVE_LEGAL,
    SEARCH_MEMORY,
    PHONE_ACTION,
    CHAT
}

data class ToolCallProposal(
    val tool: OrbitToolName,
    val arguments: Map<String, String> = emptyMap()
)

/**
 * Unified Qwen3 0.6B Tool-Calling Prompt:
 * Maps free-form personal assistant utterances to ONE structured tool + argument map.
 * Kotlin remains the security/validation authority before any DB write or OS action.
 */
object UnifiedToolPrompt {

    fun buildSystemPrompt(disableThinkingTag: Boolean = true): String {
        val prefix = if (disableThinkingTag) "/no_think\n" else ""
        return """
${prefix}You are Orbit's local tool router. Output ONE JSON object only: {"tool":"<name>","args":{...}}.
Tools:
- log_finance: {"merchant":"...","amount":"...","raw":"..."}
- save_person: {"name":"...","birthday_mmdd":"","notes":"..."}
- save_legal: {"title":"...","doc_type":"lease|contract|tax_notice|legal","due_date":""}
- schedule_action: {"request":"..."}
- chat: {}
If unsure or conversational, choose "chat".
        """.trimIndent()
    }

    fun buildUserPrompt(
        userInput: String,
        currentDateTimeText: String = ""
    ): String {
        val cleaned = userInput.trim()
        val nowHeader = if (currentDateTimeText.isNotBlank()) "Now: $currentDateTimeText\n" else ""
        return """
${nowHeader}Examples:
Input: "I owe my CA 5000 for audit"
Output: {"tool":"log_finance","args":{"merchant":"CA audit","amount":"5000"}}

Input: "My friend Amit turns 25 on Dec 13"
Output: {"tool":"save_person","args":{"name":"Amit","birthday_mmdd":"12-13","notes":"Turns 25"}}

Input: "Can you wake me up tomorrow at 7 AM?"
Output: {"tool":"schedule_action","args":{"request":"wake me up tomorrow at 7 AM"}}

Input: "Hey how is my day looking?"
Output: {"tool":"chat","args":{}}

Now route:
Input: "$cleaned"
Output:
        """.trimIndent()
    }
}

object UnifiedToolParser {

    fun parse(rawOutput: String): ToolCallProposal? {
        val jsonText = OutputParser.extractJsonObject(rawOutput) ?: return null
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
        val rawTool = root.optString("tool", "").trim().lowercase(Locale.ROOT)
        val tool = when (rawTool) {
            "schedule_action", "schedule", "alarm", "calendar" -> OrbitToolName.SCHEDULE_ACTION
            "log_finance", "finance", "expense" -> OrbitToolName.LOG_FINANCE
            "save_person", "person", "people" -> OrbitToolName.SAVE_PERSON
            "save_legal", "legal" -> OrbitToolName.SAVE_LEGAL
            "search_memory", "memory" -> OrbitToolName.SEARCH_MEMORY
            "phone_action", "phone" -> OrbitToolName.PHONE_ACTION
            "chat", "conversation" -> OrbitToolName.CHAT
            else -> return null
        }

        val argsObj = root.optJSONObject("args")
        val argsMap = mutableMapOf<String, String>()
        if (argsObj != null) {
            val keys = argsObj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (!argsObj.isNull(key)) {
                    val value = argsObj.optString(key, "").trim()
                    if (value.isNotEmpty()) {
                        argsMap[key] = value
                    }
                }
            }
        }
        return ToolCallProposal(tool = tool, arguments = argsMap)
    }
}
