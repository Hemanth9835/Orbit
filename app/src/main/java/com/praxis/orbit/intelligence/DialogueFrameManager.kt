package com.praxis.orbit.intelligence

import com.praxis.orbit.models.ExtractedTask
import com.praxis.orbit.models.TaskActionType
import com.praxis.orbit.models.TaskIntent
import com.praxis.orbit.models.TaskResponse
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class DialogueFrame(
    val sessionId: String,
    val activeIntent: TaskIntent,
    val task: ExtractedTask,
    val originalInput: String,
    val updatedAtEpochMs: Long
)

/**
 * Stateful multi-turn Dialogue Frame Manager for ORBIT v2.
 * Replaces fragile string concatenation ("$old ($new)") with structured slot patching:
 * follow-ups like "make it 7 pm", "actually tomorrow", or "for 45 minutes" patch ONLY the
 * changed slot on the active frame while preserving untouched fields.
 */
class DialogueFrameManager(
    private val frameTtlMs: Long = 10 * 60_000L,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val activeFrames = ConcurrentHashMap<String, DialogueFrame>()

    private val tweakPrefixes = listOf(
        "make it", "change it", "set it", "move it", "move that", "update it",
        "actually", "instead", "rather", "no ", "not ", "push it", "shift it",
        "for ", "at ", "on ", "tomorrow", "today", "next "
    )

    private val renameRegex = Regex(
        """^(?:rename\s+(?:it|that)\s+to|change\s+(?:the\s+)?title\s+to|call\s+it)\s+(.+)$""",
        RegexOption.IGNORE_CASE
    )

    fun recordActionFrame(sessionId: String, response: TaskResponse) {
        val primary = response.tasks.firstOrNull() ?: return
        activeFrames[sessionId] = DialogueFrame(
            sessionId = sessionId,
            activeIntent = response.intent,
            task = primary,
            originalInput = response.rawInput,
            updatedAtEpochMs = clockMs()
        )
    }

    fun getActiveFrame(sessionId: String): DialogueFrame? {
        val frame = activeFrames[sessionId] ?: return null
        if ((clockMs() - frame.updatedAtEpochMs) > frameTtlMs) {
            activeFrames.remove(sessionId)
            return null
        }
        return frame
    }

    fun clearSession(sessionId: String) {
        activeFrames.remove(sessionId)
    }

    /**
     * Attempts to apply a short follow-up tweak to the active DialogueFrame.
     * Returns null if there is no active frame or if [userInput] is a new standalone command/question.
     */
    fun tryPatchFollowUp(sessionId: String, userInput: String): TaskResponse? {
        val frame = getActiveFrame(sessionId) ?: return null
        val cleaned = ChronosTemporalParser.normalizeInput(userInput)
        if (cleaned.isBlank() || cleaned.endsWith("?")) return null

        val lower = cleaned.lowercase(Locale.ROOT)
        val wordCount = lower.split(Regex("\\s+")).size
        if (wordCount > 8) return null

        // Do not hijack brand-new explicit commands ("set an alarm for 8 pm", "schedule dentist")
        val isBrandNewCommand = Regex(
            """^(?:set\s+an?\s+|create\s+an?\s+|schedule\s+|book\s+|remind\s+me\s+|paid\s+|spent\s+|call\s+)""",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(lower)
        if (isBrandNewCommand) return null

        val renameMatch = renameRegex.matchEntire(cleaned)
        val temporal = ChronosTemporalParser.extractAll(cleaned)
        val hasSlotUpdate = renameMatch != null ||
            temporal.startTime24h != null ||
            temporal.rawDateText != null ||
            temporal.durationMinutes != null

        if (!hasSlotUpdate) return null

        val looksLikeTweak = renameMatch != null ||
            tweakPrefixes.any { lower.startsWith(it) } ||
            wordCount <= 4

        if (!looksLikeTweak) return null

        val patchedTitle = renameMatch?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
            ?: frame.task.title

        val patchedTask = frame.task.copy(
            title = patchedTitle,
            rawDateText = temporal.rawDateText ?: frame.task.rawDateText,
            startTime = temporal.startTime24h ?: frame.task.startTime,
            durationMinutes = temporal.durationMinutes ?: frame.task.durationMinutes
        )

        val updatedResponse = TaskResponse(
            intent = frame.activeIntent,
            tasks = listOf(patchedTask),
            missingInformation = emptyList(),
            requiresClarification = patchedTask.actionType == TaskActionType.ALARM && patchedTask.startTime == null,
            requiresApproval = true,
            rawInput = "${frame.originalInput} -> $cleaned"
        )
        recordActionFrame(sessionId, updatedResponse)
        return updatedResponse
    }
}
