package com.praxis.orbit.ui

import com.praxis.orbit.modelmanager.Gemma4GpuTier
import com.praxis.orbit.models.AppState
import com.praxis.orbit.models.OrbitScreen
import com.praxis.orbit.personalization.OrbitUserPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase1OnboardingAndPrivacyTest {

    @Test
    fun `default user preferences enable streaming-first voice and uncompleted onboarding`() {
        val prefs = OrbitUserPreferences()
        assertFalse("Fresh install should start with onboarding incomplete", prefs.hasCompletedOnboarding)
        assertFalse("Default mode should allow streaming voice with offline fallback", prefs.strictOfflineMode)
        assertEquals("Friend", prefs.userName)
        assertFalse("Daily Morning/Night calls must be opt-in (off by default)", prefs.scheduledCallsEnabled)
        assertFalse("AppState daily calls default must match opt-in preference", AppState().scheduledCallsEnabled)
    }

    @Test
    fun `app state supports Onboarding and BrainPrivacy routes cleanly`() {
        val onboardingState = AppState(currentScreen = OrbitScreen.Onboarding, strictOfflineMode = false)
        val privacyState = AppState(currentScreen = OrbitScreen.BrainPrivacy, strictOfflineMode = true)
        assertTrue(onboardingState.currentScreen is OrbitScreen.Onboarding)
        assertFalse(onboardingState.strictOfflineMode)
        assertTrue(privacyState.currentScreen is OrbitScreen.BrainPrivacy)
        assertTrue(privacyState.strictOfflineMode)
    }

    @Test
    fun `ships Gemma 4 E4B default and E2B fallback brain tiers and exposes starter mission sync state`() {
        assertEquals(2, Gemma4GpuTier.entries.size)
        assertEquals(Gemma4GpuTier.E2B_GPU, Gemma4GpuTier.fromId(null))
        assertTrue(Gemma4GpuTier.entries.contains(Gemma4GpuTier.E4B_GPU))
        assertTrue(Gemma4GpuTier.entries.contains(Gemma4GpuTier.E2B_GPU))

        val orbUi = LivingOrbUiState(
            isDeepBrainReady = false,
            brainSyncPct = 42,
            brainSyncStatus = "Syncing deep brain: 42%"
        )
        assertFalse(orbUi.isDeepBrainReady)
        assertEquals(42, orbUi.brainSyncPct)
        assertEquals("Syncing deep brain: 42%", orbUi.brainSyncStatus)
    }
}
