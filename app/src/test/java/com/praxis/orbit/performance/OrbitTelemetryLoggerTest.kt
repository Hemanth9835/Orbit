package com.praxis.orbit.performance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrbitTelemetryLoggerTest {

    @Test
    fun `buildJson emits required fields and excludes raw prompt`() {
        val telemetry = OrbitTurnTelemetry(
            sessionId = "default-session",
            turnId = "turn_123",
            inputMode = "TEXT",
            modelName = "Qwen3-0.6B-Q4_K_M",
            inferenceMs = 240L,
            intent = "SET_ALARM",
            actionType = "ALARM",
            parseValid = true,
            missingFields = listOf("Date"),
            executionResult = "LAUNCHED"
        )

        val json = OrbitTelemetryLogger.buildJson(context = null, telemetry = telemetry)
        val raw = json.toString()

        assertEquals("default-session", json.getString("session_id"))
        assertEquals("turn_123", json.getString("turn_id"))
        assertEquals("TEXT", json.getString("input_mode"))
        assertEquals("Qwen3-0.6B-Q4_K_M", json.getString("model_name"))
        assertEquals(240L, json.getLong("inference_ms"))
        assertEquals("SET_ALARM", json.getString("intent"))
        assertEquals("ALARM", json.getString("action_type"))
        assertTrue(json.getBoolean("parse_valid"))
        assertEquals("LAUNCHED", json.getString("execution_result"))
        assertFalse(raw.contains("transcription"))
    }
}
