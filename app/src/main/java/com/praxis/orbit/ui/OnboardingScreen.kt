package com.praxis.orbit.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.praxis.orbit.ingestion.OrbitNotificationListenerService
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.praxis.orbit.execution.NativeScheduleReader
import java.time.LocalDate

/**
 * Calm, 60-second consumer onboarding flow for Day-1 users.
 * Zero developer jargon (no model sizes, .pte files, or benchmarks).
 */
@Composable
fun OnboardingScreen(
    initialName: String,
    onFinishOnboarding: (
        name: String,
        scheduledCallsEnabled: Boolean,
        morningHour: Int,
        morningMinute: Int,
        launchDemoCall: Boolean
    ) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var step by remember { mutableIntStateOf(0) }
    var nameInput by remember {
        mutableStateOf(if (initialName.equals("Friend", ignoreCase = true)) "" else initialName)
    }
    var calendarGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
        )
    }
    var contactsGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        )
    }
    var notificationsGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        )
    }
    var listenerEnabled by remember {
        mutableStateOf(OrbitNotificationListenerService.isNotificationAccessEnabled(context))
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                listenerEnabled = OrbitNotificationListenerService.isNotificationAccessEnabled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var todayEventCount by remember(calendarGranted) {
        mutableIntStateOf(
            if (calendarGranted) NativeScheduleReader.readEventsForDate(context, LocalDate.now()).size else 0
        )
    }
    var selectedSlot by remember { mutableIntStateOf(1) } // 0=8:00, 1=8:30, 2=9:00, 3=Off

    val calendarLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        calendarGranted = grants[Manifest.permission.READ_CALENDAR] == true
        if (calendarGranted) {
            todayEventCount = NativeScheduleReader.readEventsForDate(context, LocalDate.now()).size
        }
    }
    val contactsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        contactsGranted = granted
    }
    val notificationsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        notificationsGranted = granted
    }

    val infinite = rememberInfiniteTransition(label = "onboarding_orb")
    val orbScale by infinite.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.07f,
        animationSpec = infiniteRepeatable(
            animation = tween(2600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "onboarding_scale"
    )

    val resolvedName = nameInput.trim().ifBlank { "Friend" }
    val (callsEnabled, morningHour, morningMin) = when (selectedSlot) {
        0 -> Triple(true, 8, 0)
        1 -> Triple(true, 8, 30)
        2 -> Triple(true, 9, 0)
        else -> Triple(false, 8, 30)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xFF07090F), Color(0xFF0D111C), Color(0xFF07090F))
                )
            )
            .imePadding()
            .padding(horizontal = 24.dp, vertical = 28.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Step Dots
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                repeat(3) { idx ->
                    Box(
                        modifier = Modifier
                            .size(width = if (step == idx) 24.dp else 8.dp, height = 6.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(
                                if (step == idx) Color(0xFF638CFF) else Color.White.copy(alpha = 0.16f)
                            )
                    )
                }
            }

            AnimatedContent(
                targetState = step,
                label = "onboarding_step",
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) { activeStep ->
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(84.dp)
                            .scale(orbScale)
                            .clip(CircleShape)
                            .background(
                                Brush.radialGradient(
                                    colors = listOf(Color(0xFF93B4FF), Color(0xFF4F7CFF), Color(0xFF15172B))
                                )
                            )
                    )
                    Spacer(modifier = Modifier.height(26.dp))

                    when (activeStep) {
                        0 -> {
                            Text(
                                text = "Hey. I'm Orbit.",
                                color = Color(0xFFF3F5FA),
                                fontSize = 26.sp,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "Your private personal assistant that lives on your phone, remembers what matters, and actually calls when it counts.",
                                color = Color(0xFF9BA5BA),
                                fontSize = 14.sp,
                                lineHeight = 20.sp,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(26.dp))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(Color.White.copy(alpha = 0.06f))
                                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(18.dp))
                                    .padding(horizontal = 18.dp, vertical = 16.dp)
                            ) {
                                if (nameInput.isEmpty()) {
                                    Text(
                                        text = "What should I call you?",
                                        color = Color(0xFF6B778F),
                                        fontSize = 16.sp
                                    )
                                }
                                BasicTextField(
                                    value = nameInput,
                                    onValueChange = { nameInput = it.take(32) },
                                    singleLine = true,
                                    textStyle = TextStyle(color = Color.White, fontSize = 16.sp),
                                    cursorBrush = SolidColor(Color(0xFF93B4FF)),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                                    keyboardActions = KeyboardActions(onNext = { step = 1 }),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }

                        1 -> {
                            Text(
                                text = "Private by default, $resolvedName.",
                                color = Color(0xFFF3F5FA),
                                fontSize = 23.sp,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Connect only what helps you. Zero personal data leaves your phone.",
                                color = Color(0xFF9BA5BA),
                                fontSize = 13.sp,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(20.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                OnboardingPermissionRow(
                                    title = "Calendar",
                                    subtitle = if (calendarGranted) {
                                        if (todayEventCount > 0) "Connected • $todayEventCount event${if (todayEventCount > 1) "s" else ""} today"
                                        else "Connected • Today is clear"
                                    } else {
                                        "Check your schedule & add meetings"
                                    },
                                    granted = calendarGranted,
                                    onClick = {
                                        calendarLauncher.launch(
                                            arrayOf(
                                                Manifest.permission.READ_CALENDAR,
                                                Manifest.permission.WRITE_CALENDAR
                                            )
                                        )
                                    }
                                )
                                OnboardingPermissionRow(
                                    title = "Contacts",
                                    subtitle = if (contactsGranted) "Connected • Ready to recognize friends" else "Call friends by name",
                                    granted = contactsGranted,
                                    onClick = { contactsLauncher.launch(Manifest.permission.READ_CONTACTS) }
                                )
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    OnboardingPermissionRow(
                                        title = "Incoming Call Alerts",
                                        subtitle = if (notificationsGranted) "Connected • Reminder calls enabled" else "Let Orbit ring you at reminder times",
                                        granted = notificationsGranted,
                                        onClick = { notificationsLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
                                    )
                                }
                                OnboardingPermissionRow(
                                    title = "Live WhatsApp & Gmail Summary",
                                    subtitle = if (listenerEnabled) "Connected • Unread alerts stay private on-device" else "Summarize unread pings without cloud upload",
                                    granted = listenerEnabled,
                                    onClick = { OrbitNotificationListenerService.openNotificationAccessSettings(context) }
                                )
                            }
                        }

                        else -> {
                            Text(
                                text = "When should Orbit check in?",
                                color = Color(0xFFF3F5FA),
                                fontSize = 23.sp,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Orbit can call you each morning for a 20-second briefing, plus ring whenever you schedule a reminder.",
                                color = Color(0xFF9BA5BA),
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(20.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                listOf("8:00 AM", "8:30 AM", "9:00 AM", "Off").forEachIndexed { idx, label ->
                                    val selected = selectedSlot == idx
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(
                                                if (selected) Color(0xFF4F7CFF).copy(alpha = 0.25f)
                                                else Color.White.copy(alpha = 0.05f)
                                            )
                                            .border(
                                                1.dp,
                                                if (selected) Color(0xFF638CFF) else Color.White.copy(alpha = 0.12f),
                                                RoundedCornerShape(14.dp)
                                            )
                                            .clickable { selectedSlot = idx }
                                            .padding(vertical = 12.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = label,
                                            color = if (selected) Color.White else Color(0xFF9BA5BA),
                                            fontSize = 12.sp,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Bottom Actions
            when (step) {
                0 -> {
                    Button(
                        onClick = { step = 1 },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4F7CFF)),
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                    ) {
                        Text("Continue", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                1 -> {
                    Button(
                        onClick = { step = 2 },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4F7CFF)),
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                    ) {
                        Text("Next", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                else -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                onFinishOnboarding(resolvedName, callsEnabled, morningHour, morningMin, true)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4F7CFF)),
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                        ) {
                            Text(
                                "📞  Try a 10-Second Orbit Call Now",
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        TextButton(
                            onClick = {
                                onFinishOnboarding(resolvedName, callsEnabled, morningHour, morningMin, false)
                            }
                        ) {
                            Text("Skip straight to Orbit →", color = Color(0xFF9BA5BA), fontSize = 13.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OnboardingPermissionRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    onClick: () -> Unit
) {
    Surface(
        color = if (granted) Color(0xFF34D399).copy(alpha = 0.08f) else Color(0xFF141824),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                if (granted) Color(0xFF34D399).copy(alpha = 0.4f) else Color.White.copy(alpha = 0.1f),
                RoundedCornerShape(16.dp)
            )
            .clickable(enabled = !granted, onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(text = subtitle, color = Color(0xFF9BA5BA), fontSize = 12.sp)
            }
            Text(
                text = if (granted) "Connected ✓" else "Allow",
                color = if (granted) Color(0xFF34D399) else Color(0xFF93B4FF),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}
