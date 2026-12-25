package com.praxis.orbit.execution

import com.praxis.orbit.intelligence.AgentToolRouter
import com.praxis.orbit.intelligence.SpecialistRoute
import org.junit.Assert.assertEquals
import org.junit.Test

class Phase5ExternalIntegrationsTest {

    @Test
    fun `router dispatches email compose commands to Email handoff`() {
        assertEquals(SpecialistRoute.EMAIL_COMPOSE, AgentToolRouter.route("Send email to CA about invoice"))
        assertEquals(SpecialistRoute.EMAIL_COMPOSE, AgentToolRouter.route("Draft email lease renewal"))
    }
}
