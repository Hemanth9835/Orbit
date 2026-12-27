package com.praxis.orbit.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.util.Size
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.praxis.orbit.ui.theme.LocalOrbitPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class OrbMood { CALM, WARM, FIRE }

data class VisualMatchCardItem(
    val entityId: String,
    val displayTitle: String,
    val subtitle: String,
    val sourceUri: String? = null,
    val mimeType: String = "*/*",
    val fullText: String = "",
    val highlights: List<Pair<String, String>> = emptyList(),
    val category: String = "Document"
)

data class TimelineSlotItem(
    val timeLabel: String,
    val title: String,
    val isDone: Boolean = false,
    val isFreeWindow: Boolean = false
)

enum class LivingMomentKind {
    PA_LOOP,
    NEXT_COMMITMENT,
    EXPIRING_DOC,
    DOC_RETURN,
    FLASHBACK,
    OTP_CLEANUP
}

data class LivingMoment(
    val id: String,
    val kind: LivingMomentKind,
    val headline: String,
    val subtitle: String,
    val primaryLabel: String,
    val secondaryLabel: String? = "Later",
    val laterSlots: List<String> = listOf("In 1 hour", "Tomorrow 10 AM", "Say a time"),
    val paLoopId: String? = null,
    val url: String? = null,
    val visualItem: VisualMatchCardItem? = null,
    val hour24: Int = 19,
    val minute: Int = 0
)

sealed class EphemeralPill {
    data class Alarm(
        val id: String,
        val timeLabel: String,
        val label: String,
        val confirmed: Boolean = false
    ) : EphemeralPill()

    data class CalendarEvent(
        val id: String,
        val title: String,
        val timeLabel: String,
        val subtitle: String = "Conflict-free",
        val confirmed: Boolean = false
    ) : EphemeralPill()

    data class NoteRecall(
        val id: String,
        val title: String,
        val snippet: String,
        val confirmed: Boolean = false
    ) : EphemeralPill()

    data class DeviceAction(
        val id: String,
        val badge: String,
        val title: String,
        val subtitle: String,
        val actionLabel: String = "Open",
        val confirmed: Boolean = false
    ) : EphemeralPill()

    data class VisualMatches(
        val id: String,
        val caption: String,
        val items: List<VisualMatchCardItem>
    ) : EphemeralPill()

    data class ClockTimeline(
        val id: String,
        val caption: String,
        val rows: List<TimelineSlotItem>
    ) : EphemeralPill()
}

data class LivingOrbUiState(
    val userName: String = "Friend",
    val dayAnchorLine: String = "",
    val dayAnchorActionLabel: String? = null,
    val whisper: String = "",
    val userEcho: String = "",
    val mood: OrbMood = OrbMood.CALM,
    val isListening: Boolean = false,
    val voiceAmplitude: Float = 0f,
    val ephemeralPills: List<EphemeralPill> = emptyList(),
    val recentTurns: List<Pair<String, String>> = emptyList(),
    val isDeepBrainReady: Boolean = true,
    val brainSyncPct: Int? = null,
    val restrictedPreviews: List<android.graphics.Bitmap> = emptyList(),
    val brainSyncStatus: String? = null
)

/**
 * One Living Surface (Zero Chrome. Zero Chatbox. Zero Mode Tabs.):
 * - NO app title, NO date header, NO permanent "Local" badge, NO "RECENT PAPERS" dump
 * - NO "Mask" badge on thumbnails, NO "0 copies" bragging, NO echo of user query
 * - Center Living Ring: Tap = speak immediately, Hold = hands-free Call Mode
 * - Single Focal Moment: Swipe left/right to flip, flick up to clear, "Later" asks when works
 * - Morphing Stage: Visual Polaroids OR vertical hairline Clock Arc (never chat bubbles)
 * - Pull-Up Instant Lens: 1-letter live visual grid + Camera Snap icon
 * - Pull-Down Hidden Drawer: Trust proof & setup (invisible the other 99.9% of the time)
 */
@Composable
fun LivingOrbScreen(
    state: LivingOrbUiState,
    onTapOrb: () -> Unit,
    onLongPressOrb: () -> Unit = {},
    onSendText: (String) -> Unit,
    onCallOrbit: () -> Unit,
    onTweakAlarmMinutes: (String, Int) -> Unit,
    onConfirmPill: (EphemeralPill) -> Unit,
    onOpenPlusSheet: () -> Unit = {},
    onOpenProofSheet: () -> Unit = onLongPressOrb,
    onTapDayAnchor: () -> Unit = {},
    onClearThread: () -> Unit = {},
    spotlightMatches: List<com.praxis.orbit.vault.VaultSearchHit> = emptyList(),
    onQueryChanged: (String) -> Unit = {},
    onOpenSpotlightDoc: (com.praxis.orbit.vault.VaultSearchHit) -> Unit = {},
    onMaskSpotlightDoc: (com.praxis.orbit.vault.VaultSearchHit) -> Unit = {},
    onOpenVisualItem: (VisualMatchCardItem) -> Unit = {},
    onMaskVisualItem: (VisualMatchCardItem) -> Unit = {},
    paWhisperLine: String = "",
    paTopLoops: List<com.praxis.orbit.companion.PaOpenLoopItem> = emptyList(),
    onPaPrimaryAction: (com.praxis.orbit.companion.PaOpenLoopItem) -> Unit = {},
    onPaSkipLoop: (com.praxis.orbit.companion.PaOpenLoopItem) -> Unit = {},
    livingMoments: List<LivingMoment> = emptyList(),
    onMomentPrimary: (LivingMoment) -> Unit = {},
    onMomentDone: (LivingMoment) -> Unit = {},
    onMomentScheduleSlot: (LivingMoment, String) -> Unit = { _, _ -> },
    onMomentSayTime: (LivingMoment) -> Unit = {},
    onSnapPhoto: () -> Unit = onOpenPlusSheet,
    onOpenSignalsSheet: () -> Unit = onOpenProofSheet,
    lowPowerAnimation: Boolean = false,
    modifier: Modifier = Modifier
) {
    val p = LocalOrbitPalette.current
    val haptic = LocalHapticFeedback.current
    val amberAccent = Color(0xFFC97A2B)
    val sageAccent = p.trust

    var lensOpen by remember { mutableStateOf(false) }
    var trustOpen by remember { mutableStateOf(false) }
    var lensQuery by remember { mutableStateOf("") }
    var currentMomentIdx by remember { mutableIntStateOf(0) }
    var pickingLaterForId by remember { mutableStateOf<String?>(null) }
    var dragOffsetX by remember { mutableFloatStateOf(0f) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    var isHoldingRing by remember { mutableStateOf(false) }

    val visualStrip = state.ephemeralPills.filterIsInstance<EphemeralPill.VisualMatches>().firstOrNull()
    val clockStrip = state.ephemeralPills.filterIsInstance<EphemeralPill.ClockTimeline>().firstOrNull()
    val actionPill = state.ephemeralPills.firstOrNull {
        it !is EphemeralPill.VisualMatches && it !is EphemeralPill.ClockTimeline
    }
    val hasMorphContent = visualStrip != null || clockStrip != null || actionPill != null
    val hasStageReply = hasMorphContent || (state.whisper.isNotBlank() && !state.isListening)
    val isCalm = livingMoments.isEmpty() && !hasStageReply

    LaunchedEffect(livingMoments.size) {
        if (currentMomentIdx >= livingMoments.size) {
            currentMomentIdx = (livingMoments.size - 1).coerceAtLeast(0)
        }
    }

    val activeMoment = livingMoments.getOrNull(currentMomentIdx)

    // Smooth infinite motion for Living Ring
    val infinite = rememberInfiniteTransition(label = "living_ring")
    val breatheScale by infinite.animateFloat(
        initialValue = 1f,
        targetValue = if (state.isListening) 1.07f else 1.032f,
        animationSpec = infiniteRepeatable(
            animation = tween(if (state.isListening) 900 else 5200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "breathe"
    )
    val animatedArcRotation by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(if (isCalm) 22000 else 13000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "drift"
    )
    // Keep the original orb geometry and colors while avoiding a full-time
    // rotation/recomposition loop in restricted conversational mode.
    val arcRotation = if (lowPowerAnimation && isCalm && !state.isListening) 0f else animatedArcRotation

    val orbScale by animateFloatAsState(
        targetValue = when {
            hasStageReply && !state.isListening -> 0.56f
            isHoldingRing -> 0.94f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 260f),
        label = "orbScale"
    )

    val activeGlow = if (state.isListening || isCalm) sageAccent else amberAccent

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(activeGlow.copy(alpha = if (isCalm) 0.08f else 0.13f), p.bg),
                    center = Offset(540f, 760f),
                    radius = 900f
                )
            )
            .imePadding()
    ) {
        // ---- Main Zero-Chrome Living Canvas ----
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            val latestOnTapOrb by rememberUpdatedState(onTapOrb)
            val latestOnCallOrbit by rememberUpdatedState(onCallOrbit)
            val latestOnClearThread by rememberUpdatedState(onClearThread)
            val latestHasStageReply by rememberUpdatedState(hasStageReply)
            val latestIsListening by rememberUpdatedState(state.isListening)

            // The Living Ring (Tap = speak / stop, Hold = call, Tap when morphed = return to stillness)
            Box(
                modifier = Modifier
                    .size(238.dp)
                    .scale(orbScale)
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                if (latestHasStageReply && !latestIsListening) {
                                    pickingLaterForId = null
                                    latestOnClearThread()
                                } else {
                                    latestOnTapOrb()
                                }
                            },
                            onLongPress = {
                                isHoldingRing = false
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                latestOnCallOrbit()
                            },
                            onPress = {
                                isHoldingRing = true
                                tryAwaitRelease()
                                isHoldingRing = false
                            }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .scale(breatheScale)
                ) {
                    val strokeOuter = 1.6.dp.toPx()
                    val strokeArc = 3.dp.toPx()
                    val r = size.minDimension / 2f - 4.dp.toPx()
                    val center = Offset(size.width / 2f, size.height / 2f)

                    drawCircle(
                        color = if (state.isListening) sageAccent.copy(alpha = 0.55f) else p.border,
                        radius = r,
                        center = center,
                        style = Stroke(width = strokeOuter)
                    )
                    if (!state.isListening) {
                        drawArc(
                            color = activeGlow.copy(alpha = if (isCalm) 0.42f else 0.90f),
                            startAngle = arcRotation - 60f,
                            sweepAngle = if (isCalm) 50f else 84f,
                            useCenter = false,
                            topLeft = Offset(center.x - r, center.y - r),
                            size = androidx.compose.ui.geometry.Size(r * 2f, r * 2f),
                            style = Stroke(width = strokeArc, cap = StrokeCap.Round)
                        )
                    } else {
                        drawCircle(
                            color = sageAccent.copy(alpha = 0.14f),
                            radius = r + 14.dp.toPx() * (0.4f + state.voiceAmplitude.coerceIn(0f, 1f)),
                            center = center
                        )
                    }
                }

                // Soft frosted inner glass disc
                Box(
                    modifier = Modifier
                        .size(182.dp)
                        .clip(CircleShape)
                        .background(p.card)
                        .border(1.dp, p.border, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    if (state.isListening) {
                        LiveVoiceBars(amplitude = state.voiceAmplitude, color = sageAccent)
                    } else {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(activeGlow.copy(alpha = if (isCalm) 0.55f else 1f))
                        )
                    }
                }
            }

            // Live listening echo right beneath the ring (only while speaking!)
            if (state.isListening && state.userEcho.isNotBlank()) {
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = state.userEcho,
                    color = p.muted,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            } else if (hasStageReply) {
                // ---- MORPHED STAGE (Polaroids / Clock Arc / 1-line Answer — ZERO chat log!) ----
                Spacer(modifier = Modifier.height(8.dp))
                when {
                    visualStrip != null -> {
                        PolaroidStrip(
                            items = visualStrip.items,
                            onOpenItem = onOpenVisualItem
                        )
                    }
                    clockStrip != null -> {
                        HairlineClockArc(rows = clockStrip.rows)
                    }
                    actionPill != null -> {
                        QuietActionPillCard(
                            pill = actionPill,
                            onTweakAlarmMinutes = onTweakAlarmMinutes,
                            onConfirm = { onConfirmPill(actionPill) }
                        )
                    }
                    state.whisper.isNotBlank() -> {
                        ReadOnlyPreviews(state.restrictedPreviews)
                        Text(
                            text = state.whisper,
                            color = p.text,
                            fontSize = 18.sp,
                            lineHeight = 25.sp,
                            fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.Center,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                    }
                }
            } else if (activeMoment != null) {
                // ---- SINGLE FOCAL MOMENT (swipe left/right, flick up to clear, "Later" asks when) ----
                Spacer(modifier = Modifier.height(34.dp))
                val isPickingLater = pickingLaterForId == activeMoment.id

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            translationX = dragOffsetX * 0.45f
                            translationY = dragOffsetY.coerceAtMost(24f) * 0.55f
                            alpha = (1f - (kotlin.math.abs(dragOffsetX) / 420f) - ((-dragOffsetY).coerceAtLeast(0f) / 260f))
                                .coerceIn(0.25f, 1f)
                        }
                        .pointerInput(activeMoment.id, isPickingLater) {
                            detectHorizontalDragGestures(
                                onDragEnd = {
                                    if (dragOffsetX < -90f && livingMoments.size > 1) {
                                        currentMomentIdx = (currentMomentIdx + 1) % livingMoments.size
                                        pickingLaterForId = null
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    } else if (dragOffsetX > 90f && livingMoments.size > 1) {
                                        currentMomentIdx = (currentMomentIdx - 1 + livingMoments.size) % livingMoments.size
                                        pickingLaterForId = null
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                    dragOffsetX = 0f
                                },
                                onDragCancel = { dragOffsetX = 0f },
                                onHorizontalDrag = { _, delta -> dragOffsetX += delta }
                            )
                        }
                        .pointerInput(activeMoment.id, isPickingLater) {
                            detectVerticalDragGestures(
                                onDragEnd = {
                                    if (dragOffsetY < -110f) {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        pickingLaterForId = null
                                        onMomentDone(activeMoment)
                                    }
                                    dragOffsetY = 0f
                                },
                                onDragCancel = { dragOffsetY = 0f },
                                onVerticalDrag = { _, delta -> dragOffsetY += delta }
                            )
                        },
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    if (isPickingLater) {
                        Text(
                            text = "When works best?",
                            color = p.text,
                            fontSize = 23.sp,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = (-0.4).sp,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = activeMoment.headline,
                            color = p.muted,
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center,
                            maxLines = 1
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            activeMoment.laterSlots.forEachIndexed { idx, slot ->
                                val isPrimary = idx == 0
                                val isSay = slot.equals("Say a time", ignoreCase = true)
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = when {
                                        isPrimary -> p.accent
                                        isSay -> Color.Transparent
                                        else -> p.card
                                    },
                                    modifier = Modifier
                                        .then(
                                            if (!isPrimary && !isSay) Modifier.border(1.dp, p.border, RoundedCornerShape(999.dp))
                                            else Modifier
                                        )
                                        .clickable {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            pickingLaterForId = null
                                            if (isSay) {
                                                onMomentSayTime(activeMoment)
                                            } else {
                                                onMomentScheduleSlot(activeMoment, slot)
                                            }
                                        }
                                ) {
                                    Text(
                                        text = slot,
                                        color = when {
                                            isPrimary -> p.accentText
                                            isSay -> p.muted
                                            else -> p.text
                                        },
                                        fontSize = 12.5.sp,
                                        fontWeight = if (isPrimary) FontWeight.SemiBold else FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp)
                                    )
                                }
                            }
                        }
                    } else {
                        Text(
                            text = activeMoment.headline,
                            color = p.text,
                            fontSize = 24.sp,
                            lineHeight = 30.sp,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = (-0.5).sp,
                            textAlign = TextAlign.Center,
                            maxLines = 2
                        )
                        if (activeMoment.subtitle.isNotBlank()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = activeMoment.subtitle,
                                color = p.muted,
                                fontSize = 13.sp,
                                textAlign = TextAlign.Center,
                                maxLines = 2
                            )
                        }
                        Spacer(modifier = Modifier.height(18.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = p.accent,
                                modifier = Modifier.clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onMomentPrimary(activeMoment)
                                }
                            ) {
                                Text(
                                    text = activeMoment.primaryLabel,
                                    color = p.accentText,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 9.dp)
                                )
                            }
                            activeMoment.secondaryLabel?.let { sec ->
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = p.card,
                                    modifier = Modifier
                                        .border(1.dp, p.border, RoundedCornerShape(999.dp))
                                        .clickable {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            if (sec.equals("Later", ignoreCase = true)) {
                                                pickingLaterForId = activeMoment.id
                                            } else {
                                                onMomentDone(activeMoment)
                                            }
                                        }
                                ) {
                                    Text(
                                        text = sec,
                                        color = p.text,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp)
                                    )
                                }
                            }
                            Text(
                                text = "Done",
                                color = p.muted,
                                fontSize = 12.5.sp,
                                modifier = Modifier
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onMomentDone(activeMoment)
                                    }
                                    .padding(horizontal = 8.dp, vertical = 9.dp)
                            )
                        }
                    }

                    // Minimal pagination dots only when >1 real moment exists
                    if (livingMoments.size > 1 && !isPickingLater) {
                        Spacer(modifier = Modifier.height(18.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            livingMoments.forEachIndexed { idx, _ ->
                                val on = idx == currentMomentIdx
                                Box(
                                    modifier = Modifier
                                        .height(5.dp)
                                        .width(if (on) 16.dp else 5.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(p.text.copy(alpha = if (on) 0.72f else 0.16f))
                                        .clickable {
                                            currentMomentIdx = idx
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                )
                            }
                        }
                    }
                }
            }
        }

        // ---- Subtle Top Edge Grabber (Hidden Trust & Setup Drawer) ----
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 12.dp)
                .width(76.dp)
                .height(26.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { trustOpen = true }
                .pointerInput(Unit) {
                    detectVerticalDragGestures { _, drag ->
                        if (drag > 16f) trustOpen = true
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .width(28.dp)
                    .height(3.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(p.text.copy(alpha = 0.12f))
            )
        }

        // ---- Subtle Bottom Edge Grabber (Pull-Up Instant Lens + Camera Snap) ----
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 12.dp)
                .width(140.dp)
                .height(36.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { lensOpen = true }
                .pointerInput(Unit) {
                    detectVerticalDragGestures { _, drag ->
                        if (drag < -16f) lensOpen = true
                    }
                },
            contentAlignment = Alignment.BottomCenter
        ) {
            Box(
                modifier = Modifier
                    .width(88.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(p.text.copy(alpha = 0.22f))
            )
        }

        // ---- Scrim + Hidden Trust & Setup Drawer (Pull Down) ----
        if (trustOpen) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.18f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { trustOpen = false }
            )
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp))
                    .background(p.card)
                    .border(1.dp, p.border, RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp))
                    .padding(horizontal = 22.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .width(34.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(p.text.copy(alpha = 0.18f))
                        .clickable { trustOpen = false }
                )
                Spacer(modifier = Modifier.height(2.dp))
                TrustSheetRow(
                    label = "Privacy Proof & Network",
                    value = "Inspect",
                    onClick = {
                        trustOpen = false
                        onOpenProofSheet()
                    }
                )
                TrustSheetRow(
                    label = "Connected Signals",
                    value = "Manage",
                    onClick = {
                        trustOpen = false
                        onOpenSignalsSheet()
                    }
                )
                TrustSheetRow(
                    label = "Model & Settings",
                    value = if (state.isDeepBrainReady) "Ready" else "Setup",
                    onClick = {
                        trustOpen = false
                        onLongPressOrb()
                    }
                )
            }
        }

        // ---- Scrim + Pull-Up Instant Lens (1-Letter Visual Grid + Vector Camera Snap) ----
        if (lensOpen) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.20f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { lensOpen = false }
            )
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .fillMaxHeight(0.60f)
                    .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                    .background(p.card)
                    .border(1.dp, p.border, RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .width(34.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(p.text.copy(alpha = 0.18f))
                        .clickable { lensOpen = false }
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(p.bg)
                            .border(1.dp, p.border, RoundedCornerShape(999.dp))
                            .padding(horizontal = 16.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (lensQuery.isBlank()) {
                            Text(
                                text = "Find a paper or ask...",
                                color = p.muted,
                                fontSize = 13.5.sp
                            )
                        }
                        BasicTextField(
                            value = lensQuery,
                            onValueChange = {
                                lensQuery = it
                                onQueryChanged(it)
                            },
                            singleLine = true,
                            textStyle = TextStyle(color = p.text, fontSize = 13.5.sp),
                            cursorBrush = SolidColor(p.text),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(
                                onSend = {
                                    val trimmed = lensQuery.trim()
                                    if (trimmed.isNotBlank()) {
                                        lensOpen = false
                                        lensQuery = ""
                                        onQueryChanged("")
                                        onSendText(trimmed)
                                    }
                                }
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    // Vector Camera Snap Button (zero emoji!)
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .background(p.accent)
                            .clickable {
                                lensOpen = false
                                onSnapPhoto()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        CameraVectorIcon(color = p.accentText, modifier = Modifier.size(20.dp))
                    }
                }

                if (spotlightMatches.isNotEmpty()) {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        items(spotlightMatches, key = { it.entityId }) { hit ->
                            LensThumbnailTile(
                                title = hit.displayTitle,
                                subtitle = hit.category,
                                sourceUri = hit.sourceUri,
                                mimeType = hit.mimeType,
                                onClick = {
                                    lensOpen = false
                                    lensQuery = ""
                                    onQueryChanged("")
                                    onOpenSpotlightDoc(hit)
                                }
                            )
                        }
                    }
                } else if (lensQuery.trim().length >= 2) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "No match yet — press Enter to ask.",
                            color = p.muted,
                            fontSize = 12.5.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveVoiceBars(amplitude: Float, color: Color) {
    val infinite = rememberInfiniteTransition(label = "voice_bars")
    Row(
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.height(38.dp)
    ) {
        val phases = listOf(0, 140, 260, 90, 210)
        val baseHeights = listOf(0.45f, 0.78f, 1.0f, 0.70f, 0.42f)
        phases.forEachIndexed { i, delay ->
            val anim by infinite.animateFloat(
                initialValue = 0.25f,
                targetValue = (baseHeights[i] + amplitude * 0.4f).coerceAtMost(1f),
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 520 + delay, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "bar_$i"
            )
            Box(
                modifier = Modifier
                    .width(3.5.dp)
                    .height((34f * anim).dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(color)
            )
        }
    }
}

@Composable
private fun PolaroidStrip(
    items: List<VisualMatchCardItem>,
    onOpenItem: (VisualMatchCardItem) -> Unit
) {
    val p = LocalOrbitPalette.current
    val context = LocalContext.current
    val tilts = listOf(-1.6f, 1.4f, -0.9f, 1.1f, -0.6f)
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        itemsIndexed(items.take(5), key = { _, it -> it.entityId }) { index, item ->
            var thumb by remember(item.sourceUri) { mutableStateOf<Bitmap?>(null) }
            LaunchedEffect(item.sourceUri, item.mimeType) {
                val uriStr = item.sourceUri
                if (!uriStr.isNullOrBlank() && item.mimeType.startsWith("image/")) {
                    thumb = withContext(Dispatchers.IO) {
                        loadSafeThumbnail(context, Uri.parse(uriStr), targetPx = 280)
                    }
                }
            }
            Column(
                modifier = Modifier
                    .width(152.dp)
                    .rotate(tilts[index % tilts.size])
                    .clip(RoundedCornerShape(18.dp))
                    .background(p.card)
                    .border(1.dp, p.border, RoundedCornerShape(18.dp))
                    .clickable { onOpenItem(item) }
                    .padding(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(116.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(p.soft),
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = thumb
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = item.displayTitle,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Text(
                            text = if (item.mimeType.contains("pdf")) "PDF" else "DOC",
                            color = p.muted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = item.displayTitle,
                    color = p.text,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = item.subtitle,
                    color = p.muted,
                    fontSize = 10.5.sp,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun LensThumbnailTile(
    title: String,
    subtitle: String,
    sourceUri: String?,
    mimeType: String,
    onClick: () -> Unit
) {
    val p = LocalOrbitPalette.current
    val context = LocalContext.current
    var thumb by remember(sourceUri) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(sourceUri, mimeType) {
        if (!sourceUri.isNullOrBlank() && mimeType.startsWith("image/")) {
            thumb = withContext(Dispatchers.IO) {
                loadSafeThumbnail(context, Uri.parse(sourceUri), targetPx = 220)
            }
        }
    }
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(p.bg)
            .border(1.dp, p.border, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(7.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(88.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(p.soft),
            contentAlignment = Alignment.Center
        ) {
            val bmp = thumb
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Text(
                    text = if (mimeType.contains("pdf")) "PDF" else "DOC",
                    color = p.muted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(text = title, color = p.text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(text = subtitle, color = p.muted, fontSize = 10.sp, maxLines = 1)
    }
}

@Composable
private fun HairlineClockArc(rows: List<TimelineSlotItem>) {
    val p = LocalOrbitPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        rows.take(6).forEach { row ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = row.timeLabel,
                    color = p.muted,
                    fontSize = 12.sp,
                    textAlign = TextAlign.End,
                    modifier = Modifier.width(58.dp)
                )
                Box(
                    modifier = Modifier
                        .width(28.dp)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .fillMaxHeight()
                            .background(p.border)
                    )
                    Box(
                        modifier = Modifier
                            .size(if (row.isFreeWindow) 7.dp else 9.dp)
                            .clip(CircleShape)
                            .background(if (row.isFreeWindow) p.bg else p.text.copy(alpha = if (row.isDone) 0.25f else 1f))
                            .then(
                                if (row.isFreeWindow) Modifier.border(1.5.dp, p.trust, CircleShape)
                                else Modifier
                            )
                    )
                }
                Text(
                    text = row.title,
                    color = if (row.isFreeWindow) p.trust else p.text,
                    fontSize = if (row.isFreeWindow) 12.5.sp else 14.sp,
                    fontWeight = FontWeight.Medium,
                    textDecoration = if (row.isDone) TextDecoration.LineThrough else TextDecoration.None,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .alpha(if (row.isDone) 0.38f else 1f)
                )
            }
        }
    }
}

@Composable
private fun TrustSheetRow(label: String, value: String, onClick: () -> Unit) {
    val p = LocalOrbitPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(p.bg)
            .border(1.dp, p.border, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, color = p.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        Text(text = value, color = p.trust, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun CameraVectorIcon(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = 1.9.dp.toPx(), cap = StrokeCap.Round)
        val body = Path().apply {
            moveTo(w * 0.14f, h * 0.30f)
            lineTo(w * 0.30f, h * 0.30f)
            lineTo(w * 0.38f, h * 0.18f)
            lineTo(w * 0.62f, h * 0.18f)
            lineTo(w * 0.70f, h * 0.30f)
            lineTo(w * 0.86f, h * 0.30f)
            arcTo(Rect(w * 0.78f, h * 0.30f, w * 0.94f, h * 0.46f), -90f, 90f, false)
            lineTo(w * 0.94f, h * 0.76f)
            arcTo(Rect(w * 0.78f, h * 0.68f, w * 0.94f, h * 0.84f), 0f, 90f, false)
            lineTo(w * 0.14f, h * 0.84f)
            arcTo(Rect(w * 0.06f, h * 0.68f, w * 0.22f, h * 0.84f), 90f, 90f, false)
            lineTo(w * 0.06f, h * 0.38f)
            arcTo(Rect(w * 0.06f, h * 0.30f, w * 0.22f, h * 0.46f), 180f, 90f, false)
            close()
        }
        drawPath(body, color = color, style = stroke)
        drawCircle(
            color = color,
            radius = w * 0.16f,
            center = Offset(w * 0.50f, h * 0.56f),
            style = stroke
        )
    }
}

@Composable
private fun QuietActionPillCard(
    pill: EphemeralPill,
    onTweakAlarmMinutes: (String, Int) -> Unit,
    onConfirm: () -> Unit
) {
    val p = LocalOrbitPalette.current
    val isConfirmed = when (pill) {
        is EphemeralPill.Alarm -> pill.confirmed
        is EphemeralPill.CalendarEvent -> pill.confirmed
        is EphemeralPill.NoteRecall -> pill.confirmed
        is EphemeralPill.DeviceAction -> pill.confirmed
        is EphemeralPill.VisualMatches -> true
        is EphemeralPill.ClockTimeline -> true
    }
    val (tag, title, sub) = when (pill) {
        is EphemeralPill.Alarm -> Triple("ALARM", pill.timeLabel, pill.label)
        is EphemeralPill.CalendarEvent -> Triple("REMINDER", pill.title, "${pill.timeLabel} · ${pill.subtitle}")
        is EphemeralPill.NoteRecall -> Triple("SAVED", pill.title, pill.snippet)
        is EphemeralPill.DeviceAction -> Triple(pill.badge, pill.title, pill.subtitle)
        is EphemeralPill.VisualMatches -> Triple("PHOTOS", pill.caption, "")
        is EphemeralPill.ClockTimeline -> Triple("DAY", pill.caption, "")
    }

    Surface(
        color = p.card,
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = if (isConfirmed) p.trust.copy(alpha = 0.4f) else p.border,
                shape = RoundedCornerShape(18.dp)
            )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = tag,
                    color = if (isConfirmed) p.trust else p.muted,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.6.sp
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(text = title, color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                if (sub.isNotBlank()) {
                    Text(text = sub, color = p.muted, fontSize = 11.5.sp, maxLines = 2)
                }
            }

            if (pill is EphemeralPill.Alarm && !pill.confirmed) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(horizontal = 6.dp)
                ) {
                    Text(
                        text = "-15m",
                        color = p.muted,
                        fontSize = 11.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(p.soft)
                            .clickable { onTweakAlarmMinutes(pill.id, -15) }
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                    )
                    Text(
                        text = "+15m",
                        color = p.muted,
                        fontSize = 11.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(p.soft)
                            .clickable { onTweakAlarmMinutes(pill.id, 15) }
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                    )
                }
            }

            val actionLabel = when (pill) {
                is EphemeralPill.Alarm -> "Set"
                is EphemeralPill.CalendarEvent -> if (isConfirmed) "Saved" else "Add"
                is EphemeralPill.NoteRecall -> if (isConfirmed) "Saved" else "Save"
                is EphemeralPill.DeviceAction -> if (isConfirmed) "Done" else pill.actionLabel
                is EphemeralPill.VisualMatches -> "Open"
                is EphemeralPill.ClockTimeline -> "Done"
            }
            if (!isConfirmed || pill !is EphemeralPill.NoteRecall) {
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = onConfirm,
                    enabled = !isConfirmed,
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isConfirmed) p.trustSoft else p.accent,
                        contentColor = if (isConfirmed) p.trust else p.accentText,
                        disabledContainerColor = p.trustSoft,
                        disabledContentColor = p.trust
                    )
                ) {
                    Text(actionLabel, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

private fun loadSafeThumbnail(
    context: Context,
    uri: Uri,
    targetPx: Int
): Bitmap? = runCatching {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        runCatching {
            context.contentResolver.loadThumbnail(uri, Size(targetPx, targetPx), null)
        }.getOrNull()?.let { return@runCatching it }
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, bounds)
    }
    val maxSide = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
    var sample = 1
    while (maxSide / (sample * 2) >= targetPx) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, opts)
    }
}.getOrNull()
