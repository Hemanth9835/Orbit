package com.praxis.orbit.intelligence

import com.praxis.orbit.models.ExtractedTask
import com.praxis.orbit.models.TaskActionType
import com.praxis.orbit.models.TaskIntent
import com.praxis.orbit.models.TaskPriority
import com.praxis.orbit.models.TaskResponse
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

sealed interface OutputParseResult {
    data class Valid(val response: TaskResponse) : OutputParseResult
    data class Invalid(val reason: String, val rawSnippet: String) : OutputParseResult
}

/**
 * Strictly validates untrusted SLM text output against Orbit canonical v1 schema.
 * Never executes model text and always enforces requiresApproval = true.
 */
object OutputParser {

    private const val MAX_TASKS = 10
    private const val MAX_DURATION_MINUTES = 24 * 60
    private val TIME_24H_REGEX = Regex("""^([01]\d|2[0-3]):([0-5]\d)$""")

    fun parse(rawOutput: String, originalInput: String): OutputParseResult {
        val extracted = extractJsonObject(rawOutput)
            ?: return OutputParseResult.Invalid(
                reason = "No JSON object found in model output.",
                rawSnippet = rawOutput.take(160)
            )
        val cleanedJson = repairCommonSmallModelJson(extracted)

        val root = runCatching { JSONObject(cleanedJson) }.getOrElse { ex ->
            return OutputParseResult.Invalid(
                reason = "Malformed JSON: ${ex.message}",
                rawSnippet = cleanedJson.take(160)
            )
        }

        val intentRaw = root.optString("intent", "").trim().lowercase(Locale.ROOT)
        val intent = when (intentRaw) {
            "create_plan" -> TaskIntent.CREATE_PLAN
            "set_reminder" -> TaskIntent.SET_REMINDER
            "unknown" -> TaskIntent.UNKNOWN
            else -> return OutputParseResult.Invalid(
                reason = "Unsupported or missing intent: '$intentRaw'",
                rawSnippet = cleanedJson.take(160)
            )
        }

        val tasksJson = root.optJSONArray("tasks")
            ?: return OutputParseResult.Invalid(
                reason = "Missing 'tasks' array.",
                rawSnippet = cleanedJson.take(160)
            )

        if (tasksJson.length() > MAX_TASKS) {
            return OutputParseResult.Invalid(
                reason = "Too many tasks returned (${tasksJson.length()}).",
                rawSnippet = cleanedJson.take(160)
            )
        }

        val parsedTasks = parseTasks(tasksJson, originalInput) ?: return OutputParseResult.Invalid(
            reason = "Invalid task item fields in 'tasks' array.",
            rawSnippet = cleanedJson.take(160)
        )

        val missingInfo = computeMissingInformation(intent, parsedTasks)
        return OutputParseResult.Valid(
            TaskResponse(
                schemaVersion = PromptBuilder.SCHEMA_VERSION,
                intent = intent,
                tasks = parsedTasks,
                missingInformation = missingInfo,
                requiresClarification = missingInfo.isNotEmpty() || intent == TaskIntent.UNKNOWN,
                requiresApproval = true,
                rawInput = originalInput
            )
        )
    }

    fun extractJsonObject(rawOutput: String): String? {
        var text = rawOutput.trim()
        val thinkEnd = text.indexOf("</think>")
        if (text.contains("<think>") && thinkEnd != -1) {
            text = text.substring(thinkEnd + "</think>".length).trim()
        }
        if (text.startsWith("```")) {
            val lines = text.lines().drop(1).toMutableList()
            if (lines.lastOrNull()?.trim()?.startsWith("```") == true) {
                lines.removeAt(lines.lastIndex)
            }
            text = lines.joinToString("\n").trim()
        }

        val firstBrace = text.indexOf('{')
        val lastBrace = text.lastIndexOf('}')
        if (firstBrace == -1 || lastBrace <= firstBrace) return null
        return text.substring(firstBrace, lastBrace + 1)
    }

    private fun parseTasks(array: JSONArray, originalInput: String = ""): List<ExtractedTask>? {
        val result = mutableListOf<ExtractedTask>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: return null
            val title = obj.optString("title", "").trim().take(120)
            if (title.isBlank()) return null

            val rawDate = optNullableString(obj, "raw_date_text")?.take(60)
            val startTimeRaw = optNullableString(obj, "start_time")
            val startTime = if (startTimeRaw != null) {
                val base24 = normalizeTime(startTimeRaw) ?: return null
                val parsedLocal = runCatching { java.time.LocalTime.parse(base24) }.getOrNull()
                if (parsedLocal != null && originalInput.isNotBlank()) {
                    DateTimeResolver.reconcileAmPmWithHint(parsedLocal, originalInput)
                        .let { String.format(Locale.ROOT, "%02d:%02d", it.hour, it.minute) }
                } else {
                    base24
                }
            } else {
                null
            }

            val duration: Int? = if (!obj.isNull("duration_minutes")) {
                val mins = obj.optInt("duration_minutes", -1)
                if (mins !in 1..MAX_DURATION_MINUTES) return null
                mins
            } else {
                null
            }

            val priority = when (optNullableString(obj, "priority")?.lowercase(Locale.ROOT)) {
                null -> null
                "low" -> TaskPriority.LOW
                "medium" -> TaskPriority.MEDIUM
                "high" -> TaskPriority.HIGH
                else -> null
            }

            val actionType = when (optNullableString(obj, "action_type")?.lowercase(Locale.ROOT)) {
                "calendar_event", "calendar", "event" -> TaskActionType.CALENDAR_EVENT
                "alarm", "reminder", "set_alarm" -> TaskActionType.ALARM
                "task_only", "task", "todo", null -> TaskActionType.TASK_ONLY
                else -> TaskActionType.TASK_ONLY
            }

            result += ExtractedTask(
                title = title,
                rawDateText = rawDate,
                startTime = startTime,
                durationMinutes = duration,
                priority = priority,
                actionType = actionType
            )
        }
        return result
    }

    private fun normalizeTime(raw: String): String? {
        val cleaned = raw.trim().lowercase(Locale.ROOT).replace(".", "")
        if (TIME_24H_REGEX.matches(cleaned)) return cleaned
        val match = Regex("""^(\d{1,2})(?::(\d{2}))?\s*(am|pm)?$""").matchEntire(cleaned) ?: return null
        var hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: 0
        val meridiem = match.groupValues[3]
        if (hour !in 0..23 || minute !in 0..59) return null
        if (meridiem == "pm" && hour in 1..11) hour += 12
        if (meridiem == "am" && hour == 12) hour = 0
        return String.format(Locale.ROOT, "%02d:%02d", hour, minute)
    }

    private fun optNullableString(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val value = obj.optString(key, "").trim()
        return if (value.isEmpty() || value.equals("null", ignoreCase = true)) null else value
    }

    private fun repairCommonSmallModelJson(json: String): String {
        return json
            .replace(Regex("```json\\s*", RegexOption.IGNORE_CASE), "")
            .replace("```", "")
            .replace(Regex(",\\s*([}\\]])"), "$1")
            .trim()
    }

    private fun computeMissingInformation(
        intent: TaskIntent,
        tasks: List<ExtractedTask>
    ): List<String> {
        if (intent == TaskIntent.UNKNOWN || tasks.isEmpty()) {
            return listOf("Request is unsupported or lacks an actionable task.")
        }
        val missing = mutableListOf<String>()
        for (task in tasks) {
            if (task.startTime == null) {
                missing += "Start time for \"${task.title}\""
            }
            if (task.actionType == TaskActionType.CALENDAR_EVENT && task.durationMinutes == null) {
                missing += "Duration for \"${task.title}\""
            }
            if (task.rawDateText == null) {
                missing += "Date for \"${task.title}\" (if not today)"
            }
        }
        return missing.distinct()
    }
}
