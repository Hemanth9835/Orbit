package com.praxis.orbit.voice

import com.praxis.orbit.models.ExtractedTask
import com.praxis.orbit.models.TaskActionType
import com.praxis.orbit.models.TaskIntent
import com.praxis.orbit.models.TaskResponse
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceResponseFormatterTest {

    @Test
    fun `formats alarm spoken confirmation`() {
        val response = TaskResponse(
            intent = TaskIntent.SET_REMINDER,
            tasks = listOf(
                ExtractedTask(
                    title = "Alarm",
                    rawDateText = "today",
                    startTime = "18:00",
                    durationMinutes = null,
                    priority = null,
                    actionType = TaskActionType.ALARM
                )
            ),
            missingInformation = emptyList(),
            requiresClarification = false,
            requiresApproval = true,
            rawInput = "set an alarm for 6 pm"
        )
        assertEquals("Ready to set alarm for 18:00. Please confirm.", VoiceResponseFormatter.formatSpokenSummary(response))
    }
}
