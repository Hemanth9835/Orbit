package com.praxis.orbit.personalization

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.orbitPreferencesDataStore by preferencesDataStore(name = "orbit_user_prefs")

data class OrbitUserPreferences(
    val preferredStudyHour: Int = 18,
    val defaultEventDurationMinutes: Int = 30,
    val voiceFeedbackEnabled: Boolean = true,
    val silentCalendarEnabled: Boolean = true,
    val hasCompletedOnboarding: Boolean = false,
    val strictOfflineMode: Boolean = false,
    val developerModeEnabled: Boolean = false,
    val biometricLockEnabled: Boolean = true,
    val userName: String = "Friend",
    val scheduledCallsEnabled: Boolean = false,
    val morningCallHour: Int = 8,
    val morningCallMinute: Int = 30,
    val nightCallHour: Int = 21,
    val nightCallMinute: Int = 30,
    val quietHoursStart: Int = 23,
    val quietHoursEnd: Int = 7,
    val preferredBackend: String = "GPU",
    val speculativeDecodingEnabled: Boolean = false,
    val preferredModelTier: String = "E2B_GPU"
)

/**
 * Local DataStore-backed personalization & companion call preferences store.
 */
class UserPreferencesStore(private val context: Context) {

    private object Keys {
        val PREFERRED_STUDY_HOUR = intPreferencesKey("preferred_study_hour")
        val DEFAULT_EVENT_DURATION = intPreferencesKey("default_event_duration_minutes")
        val VOICE_FEEDBACK_ENABLED = booleanPreferencesKey("voice_feedback_enabled")
        val SILENT_CALENDAR_ENABLED = booleanPreferencesKey("silent_calendar_enabled")
        val HAS_COMPLETED_ONBOARDING = booleanPreferencesKey("has_completed_onboarding")
        val STRICT_OFFLINE_MODE = booleanPreferencesKey("strict_offline_mode")
        val DEVELOPER_MODE_ENABLED = booleanPreferencesKey("developer_mode_enabled")
        val BIOMETRIC_LOCK_ENABLED = booleanPreferencesKey("biometric_lock_enabled")
        val USER_NAME = stringPreferencesKey("user_name")
        val SCHEDULED_CALLS_ENABLED = booleanPreferencesKey("scheduled_calls_enabled")
        val MORNING_CALL_HOUR = intPreferencesKey("morning_call_hour")
        val MORNING_CALL_MINUTE = intPreferencesKey("morning_call_minute")
        val NIGHT_CALL_HOUR = intPreferencesKey("night_call_hour")
        val NIGHT_CALL_MINUTE = intPreferencesKey("night_call_minute")
        val QUIET_HOURS_START = intPreferencesKey("quiet_hours_start")
        val QUIET_HOURS_END = intPreferencesKey("quiet_hours_end")
        val PREFERRED_BACKEND = stringPreferencesKey("preferred_litert_backend")
        val SPECULATIVE_DECODING_ENABLED = booleanPreferencesKey("speculative_decoding_enabled")
        val PREFERRED_MODEL_TIER = stringPreferencesKey("preferred_gemma_model_tier")
    }

    val preferencesFlow: Flow<OrbitUserPreferences> = context.orbitPreferencesDataStore.data.map { prefs ->
        OrbitUserPreferences(
            preferredStudyHour = (prefs[Keys.PREFERRED_STUDY_HOUR] ?: 18).coerceIn(0, 23),
            defaultEventDurationMinutes = (prefs[Keys.DEFAULT_EVENT_DURATION] ?: 30).coerceIn(5, 240),
            voiceFeedbackEnabled = prefs[Keys.VOICE_FEEDBACK_ENABLED] ?: true,
            silentCalendarEnabled = prefs[Keys.SILENT_CALENDAR_ENABLED] ?: true,
            hasCompletedOnboarding = prefs[Keys.HAS_COMPLETED_ONBOARDING] ?: false,
            strictOfflineMode = (prefs[Keys.STRICT_OFFLINE_MODE] ?: false).also { cachedStrictOffline = it },
            developerModeEnabled = prefs[Keys.DEVELOPER_MODE_ENABLED] ?: false,
            biometricLockEnabled = prefs[Keys.BIOMETRIC_LOCK_ENABLED] ?: true,
            userName = prefs[Keys.USER_NAME]?.trim()?.takeIf { it.isNotBlank() } ?: "Friend",
            scheduledCallsEnabled = prefs[Keys.SCHEDULED_CALLS_ENABLED] ?: false,
            morningCallHour = (prefs[Keys.MORNING_CALL_HOUR] ?: 8).coerceIn(0, 23),
            morningCallMinute = (prefs[Keys.MORNING_CALL_MINUTE] ?: 30).coerceIn(0, 59),
            nightCallHour = (prefs[Keys.NIGHT_CALL_HOUR] ?: 21).coerceIn(0, 23),
            nightCallMinute = (prefs[Keys.NIGHT_CALL_MINUTE] ?: 30).coerceIn(0, 59),
            quietHoursStart = (prefs[Keys.QUIET_HOURS_START] ?: 23).coerceIn(0, 23),
            quietHoursEnd = (prefs[Keys.QUIET_HOURS_END] ?: 7).coerceIn(0, 23),
            preferredBackend = prefs[Keys.PREFERRED_BACKEND] ?: "GPU",
            speculativeDecodingEnabled = prefs[Keys.SPECULATIVE_DECODING_ENABLED] ?: false,
            preferredModelTier = prefs[Keys.PREFERRED_MODEL_TIER] ?: "E2B_GPU"
        )
    }

    suspend fun setUserName(name: String) {
        val cleaned = name.trim().take(32)
        if (cleaned.isBlank()) return
        context.orbitPreferencesDataStore.edit { prefs ->
            prefs[Keys.USER_NAME] = cleaned
        }
    }

    suspend fun setScheduledCallsEnabled(enabled: Boolean) {
        context.orbitPreferencesDataStore.edit { prefs ->
            prefs[Keys.SCHEDULED_CALLS_ENABLED] = enabled
        }
    }

    suspend fun setMorningCallTime(hour: Int, minute: Int) {
        context.orbitPreferencesDataStore.edit { prefs ->
            prefs[Keys.MORNING_CALL_HOUR] = hour.coerceIn(0, 23)
            prefs[Keys.MORNING_CALL_MINUTE] = minute.coerceIn(0, 59)
        }
    }

    suspend fun setNightCallTime(hour: Int, minute: Int) {
        context.orbitPreferencesDataStore.edit { prefs ->
            prefs[Keys.NIGHT_CALL_HOUR] = hour.coerceIn(0, 23)
            prefs[Keys.NIGHT_CALL_MINUTE] = minute.coerceIn(0, 59)
        }
    }

    suspend fun updateStudyHour(hour: Int) {
        context.orbitPreferencesDataStore.edit { prefs ->
            prefs[Keys.PREFERRED_STUDY_HOUR] = hour.coerceIn(0, 23)
        }
    }

    suspend fun updateDefaultDuration(minutes: Int) {
        context.orbitPreferencesDataStore.edit { prefs ->
            prefs[Keys.DEFAULT_EVENT_DURATION] = minutes.coerceIn(5, 240)
        }
    }

    suspend fun setVoiceFeedbackEnabled(enabled: Boolean) {
        context.orbitPreferencesDataStore.edit { prefs ->
            prefs[Keys.VOICE_FEEDBACK_ENABLED] = enabled
        }
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        context.orbitPreferencesDataStore.edit { prefs ->
            prefs[Keys.HAS_COMPLETED_ONBOARDING] = completed
        }
    }

    suspend fun setStrictOfflineMode(enabled: Boolean) {
        cachedStrictOffline = enabled
        context.orbitPreferencesDataStore.edit { prefs ->
            prefs[Keys.STRICT_OFFLINE_MODE] = enabled
        }
    }

    suspend fun setDeveloperModeEnabled(enabled: Boolean) {
        context.orbitPreferencesDataStore.edit { prefs ->
            prefs[Keys.DEVELOPER_MODE_ENABLED] = enabled
        }
    }

    suspend fun setBiometricLockEnabled(enabled: Boolean) {
        context.orbitPreferencesDataStore.edit { prefs ->
            prefs[Keys.BIOMETRIC_LOCK_ENABLED] = enabled
        }
    }

    suspend fun setPreferredBackend(backend: String) {
        context.orbitPreferencesDataStore.edit { prefs ->
            prefs[Keys.PREFERRED_BACKEND] = backend
        }
    }

    suspend fun setSpeculativeDecodingEnabled(enabled: Boolean) {
        context.orbitPreferencesDataStore.edit { prefs ->
            prefs[Keys.SPECULATIVE_DECODING_ENABLED] = enabled
        }
    }

    suspend fun setPreferredModelTier(tier: String) {
        context.orbitPreferencesDataStore.edit { prefs ->
            prefs[Keys.PREFERRED_MODEL_TIER] = tier
        }
    }

    companion object {
        @Volatile
        var cachedStrictOffline: Boolean = false
    }
}
