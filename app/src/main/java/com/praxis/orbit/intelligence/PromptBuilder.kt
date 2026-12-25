package com.praxis.orbit.intelligence

/**
 * Compact canonical v1 prompt optimized for Qwen3 0.6B (/no_think).
 * Enforces strict 24h AM/PM conversion and separates alarms, reminders (task_only), and calendar events.
 */
object PromptBuilder {

    const val SCHEMA_VERSION = "1.0"

    fun buildSystemPrompt(): String = ""

    fun buildUserPrompt(
        userInput: String,
        disableThinkingTag: Boolean = false
    ): String {
        val cleaned = userInput.trim()
        val prefix = if (disableThinkingTag) "/no_think\n" else ""
        return """
${prefix}You are Orbit, an on-device Android task parser. Convert the user's request into ONE valid JSON object. Reply ONLY with JSON.
Schema: {"schema_version":"1.0","intent":"create_plan|set_reminder|unknown","tasks":[{"title":"...","raw_date_text":null,"start_time":null,"duration_minutes":null,"priority":null,"action_type":"calendar_event|alarm|task_only"}]}
Rules:
1. Extract ONLY from the user's input. NEVER copy times, dates, or durations from the examples.
2. start_time MUST be 24-hour "HH:mm" (e.g. 3 PM -> "15:00", 6 PM -> "18:00", 8:30 AM -> "08:30") or null. NEVER drop PM.
3. action_type="alarm" ONLY for alarms/wake-ups; "calendar_event" for meetings/events/study blocks; "task_only" for reminders/todos/tasks.
4. If date, start_time, or duration_minutes is not stated, use null.

Examples:
Input: "Set an alarm for 6 PM today"
Output: {"schema_version":"1.0","intent":"set_reminder","tasks":[{"title":"Alarm","raw_date_text":"today","start_time":"18:00","duration_minutes":null,"priority":null,"action_type":"alarm"}]}

Input: "Meet Rahul tomorrow at 3 PM"
Output: {"schema_version":"1.0","intent":"create_plan","tasks":[{"title":"Meet Rahul","raw_date_text":"tomorrow","start_time":"15:00","duration_minutes":null,"priority":null,"action_type":"calendar_event"}]}

Input: "Remind me to call Advocate Verma at 11 AM"
Output: {"schema_version":"1.0","intent":"set_reminder","tasks":[{"title":"Call Advocate Verma","raw_date_text":null,"start_time":"11:00","duration_minutes":null,"priority":null,"action_type":"task_only"}]}

Input: "Hello how are you"
Output: {"schema_version":"1.0","intent":"unknown","tasks":[]}

Now extract:
Input: "$cleaned"
Output:
        """.trimIndent()
    }
}
