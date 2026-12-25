package com.praxis.orbit.personalization

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UserPreferencesTest {

    @Test
    fun `default user preferences have safe bounds`() {
        val defaults = OrbitUserPreferences()
        assertEquals(18, defaults.preferredStudyHour)
        assertEquals(30, defaults.defaultEventDurationMinutes)
        assertTrue(defaults.voiceFeedbackEnabled)
        assertTrue(defaults.silentCalendarEnabled)
    }
}
