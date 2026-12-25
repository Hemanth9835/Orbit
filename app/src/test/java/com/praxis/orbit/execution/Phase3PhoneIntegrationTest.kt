package com.praxis.orbit.execution

import com.praxis.orbit.intelligence.AgentToolRouter
import com.praxis.orbit.intelligence.SpecialistRoute
import org.junit.Assert.assertEquals
import org.junit.Test

class Phase3PhoneIntegrationTest {

    @Test
    fun `router dispatches navigation, calls, settings, apps, and media`() {
        assertEquals(SpecialistRoute.MAPS_NAVIGATION, AgentToolRouter.route("Navigate to Fortis Hospital"))
        assertEquals(SpecialistRoute.PHONE_DIAL_CONTACT, AgentToolRouter.route("Call Rahul"))
        assertEquals(SpecialistRoute.DEVICE_SETTINGS, AgentToolRouter.route("Open Wi-Fi settings"))
        assertEquals(SpecialistRoute.LAUNCH_APP, AgentToolRouter.route("Open Spotify"))
        assertEquals(SpecialistRoute.PLAY_MEDIA, AgentToolRouter.route("Play lo-fi chill beats"))
    }
}
