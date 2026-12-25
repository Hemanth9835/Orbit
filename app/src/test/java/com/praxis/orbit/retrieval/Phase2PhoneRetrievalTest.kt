package com.praxis.orbit.retrieval

import com.praxis.orbit.intelligence.AgentToolRouter
import com.praxis.orbit.intelligence.SpecialistRoute
import org.junit.Assert.assertEquals
import org.junit.Test

class Phase2PhoneRetrievalTest {

    @Test
    fun `extracts clean keywords by stripping retrieval stop words`() {
        assertEquals("goa", PhoneMediaFinder.extractSearchKeyword("Find my Goa photos"))
        assertEquals("resume", PhoneMediaFinder.extractSearchKeyword("Show my resume pdf document"))
        assertEquals("", PhoneMediaFinder.extractSearchKeyword("show photos"))
    }

    @Test
    fun `router dispatches photo, video, file, and contact lookups`() {
        assertEquals(SpecialistRoute.PHONE_FIND_PHOTO, AgentToolRouter.route("Find my Goa photos"))
        assertEquals(SpecialistRoute.PHONE_FIND_VIDEO, AgentToolRouter.route("Show recent videos"))
        assertEquals(SpecialistRoute.PHONE_FIND_FILE, AgentToolRouter.route("Find my Aadhaar pdf file"))
        assertEquals(SpecialistRoute.PHONE_FIND_CONTACT, AgentToolRouter.route("Find contact Rahul"))
    }
}
