package com.praxis.orbit.ui

import androidx.compose.ui.draw.drawWithContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.praxis.orbit.call.OrbitCallPhase
import com.praxis.orbit.call.OrbitCallState
import com.praxis.orbit.companion.UserMood
import java.util.Locale

private val CallBg = Color(0xFFF8F6F1)
private val CallSurface = Color(0xFFFFFFFF)
private val CallBorder = Color(0xFFE6E2D8)
private val CallText = Color(0xFF1A1917)
private val CallMuted = Color(0xFF78746B)
private val CallMint = Color(0xFF1F6F4A)
private val CallCyan = Color(0xFF2B6CB0)
private val CallIndigo = Color(0xFF4F46E5)
private val CallAmber = Color(0xFFB45309)
private val CallRed = Color(0xFFC83E3B)
private val CallGreen = Color(0xFF1F6F4A)

/**
 * Full-screen minimal dark "Orbit Calls Me" interface:
 * - Incoming Ringing view (Answer / Decline)
 * - Active Hands-Free Call view with animated Glowing Voice Orb + Live Captions + Barge-In tap
 * - Post-Call "What Orbit Remembered" summary card with 1-tap Undo
 */
@Composable
fun OrbitCallScreen(
    callState: OrbitCallState,
    onAnswerCall: () -> Unit,
    onDeclineCall: () -> Unit,
    onInterruptAndListen: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onToggleCaptions: () -> Unit,
    onSubmitTypedTurn: (String) -> Unit,
    onEndCall: () -> Unit,
    onUndoMemory: (String) -> Unit,
    onDoneSummary: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(CallBg)
            .imePadding()
    ) {
        when (callState.phase) {
            OrbitCallPhase.RINGING -> {
                IncomingRingContent(
                    callState = callState,
                    onAnswer = onAnswerCall,
                    onDecline = onDeclineCall
                )
            }

            OrbitCallPhase.CALL_ENDED -> {
                PostCallSummaryContent(
                    callState = callState,
                    onUndoMemory = onUndoMemory,
                    onDone = onDoneSummary
                )
            }

            else -> {
                ActiveHandsFreeCallContent(
                    callState = callState,
                    onInterruptAndListen = onInterruptAndListen,
                    onToggleMute = onToggleMute,
                    onToggleSpeaker = onToggleSpeaker,
                    onToggleCaptions = onToggleCaptions,
                    onSubmitTypedTurn = onSubmitTypedTurn,
                    onEndCall = onEndCall
                )
            }
        }
    }
}

@Composable
private fun IncomingRingContent(
    callState: OrbitCallState,
    onAnswer: () -> Unit,
    onDecline: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = CallMint.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, CallMint.copy(alpha = 0.35f))
            ) {
                Text(
                    text = "INCOMING OFFLINE CALL",
                    color = CallMint,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.2.sp,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                )
            }
            Spacer(modifier = Modifier.height(22.dp))
            Text(
                text = "Orbit",
                color = CallText,
                fontSize = 36.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = callState.callerSubtitle,
                color = CallMuted,
                fontSize = 16.sp,
                textAlign = TextAlign.Center
            )
        }

        GlowingVoiceOrb(
            phase = OrbitCallPhase.RINGING,
            amplitude = 0.45f,
            onClick = onAnswer
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Surface(
                    onClick = onDecline,
                    shape = CircleShape,
                    color = CallRed,
                    modifier = Modifier.size(72.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text("✕", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Text("Decline", color = CallMuted, fontSize = 13.sp)
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Surface(
                    onClick = onAnswer,
                    shape = CircleShape,
                    color = CallGreen,
                    modifier = Modifier.size(72.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text("📞", fontSize = 26.sp)
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Text("Answer", color = CallText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun ActiveHandsFreeCallContent(
    callState: OrbitCallState,
    onInterruptAndListen: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onToggleCaptions: () -> Unit,
    onSubmitTypedTurn: (String) -> Unit,
    onEndCall: () -> Unit
) {
    var fallbackTypedText by remember { mutableStateOf("") }
    val captionScroll = rememberScrollState()

    LaunchedEffect(callState.captions.size, callState.livePartialTranscript) {
        captionScroll.animateScrollTo(captionScroll.maxValue)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // Minimal top status line (zero "Orbit" branding, zero "100% On-Device" badge, zero mood pill)
        Text(
            text = if (callState.phase == OrbitCallPhase.LISTENING && !callState.isMuted &&
                callState.statusHint == "Starting microphone") "STARTING MICROPHONE"
            else if (!callState.isMuted && callState.phase == OrbitCallPhase.LISTENING &&
                callState.statusHint != null) callState.statusHint
            else phaseLabel(callState.phase, callState.isMuted).uppercase(Locale.ROOT),
            color = CallMint.copy(alpha = 0.85f),
            fontSize = 11.sp,
            letterSpacing = 2.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(top = 12.dp)
        )

        // Centered Breathing Night-Glass Voice Orb + SINGLE fading subtitle line (zero chat bubbles!)
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            GlowingVoiceOrb(
                phase = callState.phase,
                amplitude = callState.voiceAmplitude,
                onClick = onInterruptAndListen
            )

            ReadOnlyPreviews(callState.restrictedImages)
            Spacer(modifier = Modifier.height(if (callState.restrictedImages.isEmpty()) 34.dp else 10.dp))

            val streaming = callState.onReplyDrawn != null && callState.currentOrbitLine.isNotBlank() &&
                callState.phase in listOf(OrbitCallPhase.THINKING, OrbitCallPhase.ORBIT_SPEAKING)
            val latestSubtitle = when {
                streaming -> callState.currentOrbitLine
                callState.restrictedInput.isNotBlank() && callState.showCaptions ->
                    listOf(callState.restrictedInput, callState.currentOrbitLine).filter { it.isNotBlank() }.joinToString("\n")
                callState.restrictedInput.isNotBlank() -> callState.currentOrbitLine
                callState.phase == OrbitCallPhase.LISTENING &&
                    callState.statusHint in listOf("Listening - transcript only", "Captured") ->
                    callState.currentOrbitLine
                callState.phase == OrbitCallPhase.LISTENING && callState.statusHint == "Listening - voice test" ->
                    callState.currentOrbitLine.ifBlank { "Voice ready" }
                callState.livePartialTranscript.isNotBlank() -> callState.livePartialTranscript
                callState.showCaptions -> callState.captions.lastOrNull()?.text.orEmpty()
                else -> callState.captions.lastOrNull { it.role == "assistant" }?.text.orEmpty()
            }
            if (latestSubtitle.isNotBlank()) {
                Text(
                    text = latestSubtitle,
                    color = if (callState.livePartialTranscript.isNotBlank()) {
                        CallText.copy(alpha = 0.65f)
                    } else {
                        CallText.copy(alpha = 0.92f)
                    },
                    fontSize = 19.sp,
                    lineHeight = 27.sp,
                    fontWeight = FontWeight.Normal,
                    textAlign = TextAlign.Center,
                    maxLines = if (callState.showCaptions) 6 else 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 8.dp).drawWithContent {
                        drawContent()
                        if (streaming) callState.onReplyDrawn?.invoke()
                    }
                )
            }
        }

        // Live Action Pills (VisualMatches, ClockTimeline, Reminders) floating subtly above controls
        if (callState.actionPills.isNotEmpty()) {
            CallActionPillsBar(
                pills = callState.actionPills,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 14.dp)
            )
        }

        // Graceful typed fallback when offline ASR pack is missing on device
        if (callState.isOfflineSpeechUnavailable) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = fallbackTypedText,
                    onValueChange = { fallbackTypedText = it },
                    placeholder = { Text("Type here...", color = CallMuted, fontSize = 13.sp) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = CallText,
                        unfocusedTextColor = CallText,
                        focusedBorderColor = CallMint,
                        unfocusedBorderColor = CallBorder
                    ),
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = {
                        if (fallbackTypedText.isNotBlank()) {
                            onSubmitTypedTurn(fallbackTypedText)
                            fallbackTypedText = ""
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CallMint, contentColor = Color.White)
                ) {
                    Text("Send", fontWeight = FontWeight.Bold)
                }
            }
        }

        // Quiet Minimal Call Controls (zero emojis — pure text/glyph restraint)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 10.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            QuietCallCircleControl(
                symbol = if (callState.isMuted) "MUTE" else "MIC",
                active = callState.isMuted,
                onClick = onToggleMute
            )
            Surface(
                onClick = onEndCall,
                shape = CircleShape,
                color = CallRed,
                modifier = Modifier.size(62.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text("×", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Light)
                }
            }
            QuietCallCircleControl(
                symbol = if (callState.isSpeakerOn) "SPK" else "EAR",
                active = callState.isSpeakerOn,
                onClick = onToggleSpeaker
            )
            QuietCallCircleControl(
                symbol = "TXT",
                active = callState.showCaptions,
                onClick = onToggleCaptions
            )
        }
    }
}

@Composable
private fun QuietCallCircleControl(
    symbol: String,
    active: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (active) CallMint.copy(alpha = 0.22f) else CallSurface,
        border = BorderStroke(1.dp, if (active) CallMint.copy(alpha = 0.6f) else CallBorder),
        modifier = Modifier.size(48.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = symbol,
                color = if (active) CallMint else CallMuted,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.6.sp
            )
        }
    }
}

@Composable
private fun PostCallSummaryContent(
    callState: OrbitCallState,
    onUndoMemory: (String) -> Unit,
    onDone: () -> Unit
) {
    val summary = callState.postCallSummary

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "Call Ended • ${formatElapsed(callState.elapsedSeconds)}",
            color = CallMuted,
            fontSize = 13.sp
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "What Orbit Remembered",
            color = CallText,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(18.dp))

        if (summary == null) {
            CircularProgressIndicator(color = CallMint, modifier = Modifier.size(32.dp))
            Spacer(modifier = Modifier.height(12.dp))
            Text("Updating your private life graph...", color = CallMuted, fontSize = 13.sp)
        } else {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = CallSurface,
                border = BorderStroke(1.dp, CallBorder)
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Text(
                        text = "Continuity Note (for next talk)",
                        color = CallMint,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = summary.summaryText,
                        color = CallText,
                        fontSize = 14.sp,
                        lineHeight = 20.sp
                    )

                    if (summary.capturedItems.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "Saved to Private Graph (tap Undo to remove)",
                            color = CallMuted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        summary.capturedItems.forEach { item ->
                            val isUndone = item.nodeId != null && item.nodeId in callState.undoneNodeIds
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                shape = RoundedCornerShape(12.dp),
                                color = if (isUndone) Color(0xFFEFECE4) else Color(0xFFFFFFFF),
                                border = BorderStroke(1.dp, CallBorder)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.category.uppercase(Locale.ROOT),
                                            color = CallIndigo,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            text = if (isUndone) "${item.label} (Removed)" else item.label,
                                            color = if (isUndone) CallMuted else CallText,
                                            fontSize = 13.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (!isUndone && item.nodeId != null) {
                                        TextButton(onClick = { onUndoMemory(item.nodeId) }) {
                                            Text("Undo", color = CallRed, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (summary.recordedPostponements.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "Postponements noted: ${summary.recordedPostponements.joinToString(", ")}",
                            color = CallAmber,
                            fontSize = 12.sp
                        )
                    }
                    if (summary.createdEdgesCount > 0) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Graph links reinforced: ${summary.createdEdgesCount} connection(s)",
                            color = CallIndigo,
                            fontSize = 11.5.sp
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
        Button(
            onClick = onDone,
            colors = ButtonDefaults.buttonColors(
                containerColor = CallMint,
                contentColor = Color.White
            ),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
        ) {
            Text("Back to Orbit", fontWeight = FontWeight.Bold, fontSize = 15.sp)
        }
    }
}

@Composable
private fun GlowingVoiceOrb(
    phase: OrbitCallPhase,
    amplitude: Float,
    onClick: () -> Unit
) {
    val targetColor = when (phase) {
        OrbitCallPhase.RINGING -> CallMint
        OrbitCallPhase.LISTENING -> CallMint
        OrbitCallPhase.USER_SPEAKING -> CallCyan
        OrbitCallPhase.THINKING -> CallIndigo
        OrbitCallPhase.ORBIT_SPEAKING, OrbitCallPhase.GREETING -> CallAmber
        else -> CallMuted
    }
    val animatedColor by animateColorAsState(
        targetValue = targetColor,
        animationSpec = tween(durationMillis = 450),
        label = "orbColor"
    )
    val smoothAmp by animateFloatAsState(
        targetValue = amplitude.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 120),
        label = "orbAmp"
    )
    val infiniteTransition = rememberInfiniteTransition(label = "orbPulse")
    val pulse by infiniteTransition.animateFloat(
        initialValue = 0.90f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (phase == OrbitCallPhase.THINKING) 900 else 1600,
                easing = FastOutSlowInEasing
            ),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orbPulseScale"
    )

    Box(
        modifier = Modifier
            .size(210.dp)
            .clip(CircleShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val baseRadius = size.minDimension * 0.28f
            val dynamicBoost = smoothAmp * (size.minDimension * 0.14f)
            val outerRadius = (baseRadius + dynamicBoost) * pulse * 1.48f
            val midRadius = (baseRadius + dynamicBoost * 0.65f) * pulse * 1.18f
            val coreRadius = (baseRadius + dynamicBoost * 0.35f) * (0.96f + (pulse - 0.9f) * 0.4f)

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(animatedColor.copy(alpha = 0.28f), Color.Transparent),
                    center = center,
                    radius = outerRadius
                ),
                radius = outerRadius,
                center = center
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(animatedColor.copy(alpha = 0.55f), animatedColor.copy(alpha = 0.08f)),
                    center = center,
                    radius = midRadius
                ),
                radius = midRadius,
                center = center
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color.White.copy(alpha = 0.92f), animatedColor),
                    center = center - Offset(coreRadius * 0.22f, coreRadius * 0.22f),
                    radius = coreRadius * 1.2f
                ),
                radius = coreRadius,
                center = center
            )
        }
    }
}

@Composable
private fun CallControlButton(
    icon: String,
    label: String,
    active: Boolean,
    onClick: () -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
            onClick = onClick,
            shape = CircleShape,
            color = if (active) CallMint.copy(alpha = 0.22f) else CallSurface,
            border = BorderStroke(1.dp, if (active) CallMint else CallBorder),
            modifier = Modifier.size(56.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(icon, fontSize = 20.sp)
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(label, color = CallMuted, fontSize = 11.sp)
    }
}

@Composable
private fun CallActionPillsBar(
    pills: List<EphemeralPill>,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        pills.forEach { pill ->
            val (badge, headline, subline) = when (pill) {
                is EphemeralPill.Alarm -> Triple("⏰", pill.timeLabel, pill.label)
                is EphemeralPill.CalendarEvent -> Triple("📅", pill.title, pill.timeLabel)
                is EphemeralPill.NoteRecall -> Triple("📝", pill.title, pill.snippet)
                is EphemeralPill.DeviceAction -> Triple(pill.badge, pill.title, pill.subtitle)
                is EphemeralPill.VisualMatches -> Triple("🖼", pill.caption, "${pill.items.size} match(es)")
                is EphemeralPill.ClockTimeline -> Triple("◷", pill.caption, "${pill.rows.size} slot(s)")
            }
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = CallSurface,
                border = BorderStroke(1.dp, CallMint.copy(alpha = 0.35f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(badge, fontSize = 14.sp)
                    Column {
                        Text(
                            text = headline,
                            color = CallText,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (subline.isNotBlank()) {
                            Text(
                                text = subline,
                                color = CallMuted,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatElapsed(seconds: Int): String {
    val mins = seconds / 60
    val secs = seconds % 60
    return String.format(Locale.ROOT, "%02d:%02d", mins, secs)
}

private fun phaseLabel(phase: OrbitCallPhase, isMuted: Boolean): String {
    if (isMuted && (phase == OrbitCallPhase.LISTENING || phase == OrbitCallPhase.USER_SPEAKING)) {
        return "Muted"
    }
    return when (phase) {
        OrbitCallPhase.IDLE -> "Ready"
        OrbitCallPhase.RINGING -> "Ringing..."
        OrbitCallPhase.GREETING -> "Orbit is greeting you"
        OrbitCallPhase.LISTENING -> "Listening"
        OrbitCallPhase.USER_SPEAKING -> "Hearing you"
        OrbitCallPhase.THINKING -> "Thinking"
        OrbitCallPhase.ORBIT_SPEAKING -> "Orbit is speaking"
        OrbitCallPhase.CALL_ENDED -> "Call Ended"
    }
}

private fun moodDisplayLabel(mood: UserMood): String = when (mood) {
    UserMood.STRESSED -> "Feeling Stressed"
    UserMood.TIRED -> "Low Energy"
    UserMood.LOW -> "Heavy Mood"
    UserMood.EXCITED -> "Upbeat"
    UserMood.GRATEFUL -> "Warm & Grateful"
    UserMood.CALM -> "Calm & Focused"
    UserMood.NEUTRAL -> "Steady"
}
