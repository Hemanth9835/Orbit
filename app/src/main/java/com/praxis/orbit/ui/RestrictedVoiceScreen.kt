package com.praxis.orbit.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.praxis.orbit.call.OrbitCallPhase
import com.praxis.orbit.call.OrbitCallState

// Reuse the original screens, without LivingOrbHost's execution and indexing callbacks.
@Composable
internal fun RestrictedVoiceScreen(
    state: OrbitCallState,
    start: () -> Unit,
    quick: (String?) -> Unit,
    end: () -> Unit,
    interrupt: () -> Unit,
    mute: () -> Unit,
    speaker: () -> Unit,
    captions: () -> Unit,
    submit: (String) -> Unit
) {
    val idle = state.phase == OrbitCallPhase.IDLE
    if (idle || state.singleTurn) {
        val listening = state.phase == OrbitCallPhase.LISTENING || state.phase == OrbitCallPhase.USER_SPEAKING
        LivingOrbScreen(
            state = LivingOrbUiState(
                isListening = listening,
                voiceAmplitude = state.voiceAmplitude,
                userEcho = if (listening) state.statusHint ?: "Listening" else "",
                whisper = if (state.phase == OrbitCallPhase.THINKING) "Thinking…" else state.currentOrbitLine,
                restrictedPreviews = state.restrictedImages
            ),
            onTapOrb = { if (idle) quick(null) else end() },
            onCallOrbit = { if (!idle) end(); start() },
            onClearThread = end,
            onSendText = { if (idle) quick(it) },
            onTweakAlarmMinutes = { _, _ -> },
            onConfirmPill = {},
            lowPowerAnimation = true,
            modifier = Modifier.safeDrawingPadding()
        )
    } else {
        OrbitCallScreen(
            callState = state,
            onAnswerCall = {}, onDeclineCall = end,
            onInterruptAndListen = interrupt, onToggleMute = mute,
            onToggleSpeaker = speaker, onToggleCaptions = captions,
            onSubmitTypedTurn = submit, onEndCall = end,
            onUndoMemory = {}, onDoneSummary = end,
            modifier = Modifier.safeDrawingPadding()
        )
    }
}

@Composable
internal fun ReadOnlyPreviews(images: List<android.graphics.Bitmap>) {
    if (images.isEmpty()) return
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        images.forEach { bitmap ->
            Image(bitmap.asImageBitmap(), "Local photo preview",
                Modifier.weight(1f).heightIn(max = 150.dp).clip(RoundedCornerShape(12.dp)))
        }
    }
}
