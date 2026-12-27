package com.praxis.orbit.call

import com.praxis.orbit.companion.CallTriggerReason
import com.praxis.orbit.companion.PostCallMemorySummary
import com.praxis.orbit.companion.UserMood
import com.praxis.orbit.ui.EphemeralPill

enum class OrbitCallPhase {
    IDLE,
    RINGING,
    GREETING,
    LISTENING,
    USER_SPEAKING,
    THINKING,
    ORBIT_SPEAKING,
    CALL_ENDED
}

data class CallCaptionLine(
    val role: String, // "user" or "assistant"
    val text: String,
    val timestampEpochMs: Long = System.currentTimeMillis()
)

data class OrbitCallState(
    val phase: OrbitCallPhase = OrbitCallPhase.IDLE,
    val sessionId: String = "",
    val triggerReason: CallTriggerReason = CallTriggerReason.MANUAL_USER_CALL,
    val callerSubtitle: String = "Orbit • Personal Companion",
    val userName: String = "Friend",
    val elapsedSeconds: Int = 0,
    val isMuted: Boolean = false,
    val isSpeakerOn: Boolean = true,
    val showCaptions: Boolean = true,
    val livePartialTranscript: String = "",
    val restrictedImages: List<android.graphics.Bitmap> = emptyList(),
    val restrictedInput: String = "",
    val singleTurn: Boolean = false,
    val onReplyDrawn: (() -> Unit)? = null,
    val currentOrbitLine: String = "",
    val captions: List<CallCaptionLine> = emptyList(),
    val detectedMood: UserMood = UserMood.NEUTRAL,
    val voiceAmplitude: Float = 0f,
    val statusHint: String? = null,
    val isOfflineSpeechUnavailable: Boolean = false,
    val postCallSummary: PostCallMemorySummary? = null,
    val undoneNodeIds: Set<String> = emptySet(),
    val actionPills: List<EphemeralPill> = emptyList()
)
