package com.praxis.orbit.productivity

import com.praxis.orbit.models.TaskActionType
import com.praxis.orbit.models.TaskPriority
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class StudyPlannerAgentTest {

    private val agent = StudyPlannerAgent()

    @Test
    fun `generates bounded study blocks with priority escalation`() {
        val start = LocalDate.of(2026, 12, 1)
        val exam = LocalDate.of(2026, 12, 4)
        val blocks = agent.generateStudyBlocks(
            StudyPlanRequest(
                subject = "Operating Systems",
                examDate = exam,
                dailyMinutes = 90,
                startDate = start
            )
        )

        assertEquals(3, blocks.size)
        assertEquals(TaskActionType.CALENDAR_EVENT, blocks[0].actionType)
        assertEquals(90, blocks[0].durationMinutes)
        assertEquals(TaskPriority.MEDIUM, blocks[0].priority)
        assertEquals(TaskPriority.HIGH, blocks[2].priority)
    }
}
