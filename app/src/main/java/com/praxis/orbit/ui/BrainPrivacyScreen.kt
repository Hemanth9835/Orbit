package com.praxis.orbit.ui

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.praxis.orbit.ingestion.OrbitNotificationListenerService
import com.praxis.orbit.models.AppState
import com.praxis.orbit.ui.theme.LocalOrbitPalette

/**
 * Calm Quiet Paper Privacy & Call Settings sheet.
 * Shows honest background sync status and privacy controls with zero developer jargon.
 */
@Composable
fun BrainPrivacyScreen(
    appState: AppState,
    onBackHome: () -> Unit,
    onToggleStrictOffline: (Boolean) -> Unit,
    onToggleAllowCellularSync: (Boolean) -> Unit,
    onUpdateUserName: (String) -> Unit,
    onToggleScheduledCalls: (Boolean) -> Unit,
    onPrepareOfflineBrainAndVoice: () -> Unit,
    onSelectBackendPreference: (String) -> Unit = {},
    onToggleSpeculativeDecoding: (Boolean) -> Unit = {},
    onSelectModelTier: (String) -> Unit = {},
    onTestOrbitCallNow: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val p = LocalOrbitPalette.current
    var nameDraft by remember(appState.userName) { mutableStateOf(appState.userName) }
    var notifListenerEnabled by remember {
        mutableStateOf(OrbitNotificationListenerService.isNotificationAccessEnabled(context))
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, ev ->
            if (ev == Lifecycle.Event.ON_RESUME) {
                notifListenerEnabled = OrbitNotificationListenerService.isNotificationAccessEnabled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    val offlineBrainReady = appState.liteRtTaskReady && appState.sherpaAsrReady
    val syncPct = appState.brainSyncProgressPct
    val statusHeadline = when {
        offlineBrainReady -> "Private Brain Ready"
        syncPct != null && syncPct in 1..99 -> "Syncing Private Brain · $syncPct%"
        appState.sherpaAsrReady || appState.liteRtTaskReady -> "Finishing remaining local pack..."
        else -> "Fast Local Mode Active"
    }
    val statusDetail = when {
        !appState.brainSyncStatusText.isNullOrBlank() -> appState.brainSyncStatusText
        !appState.hybridStatusMessage.isNullOrBlank() -> appState.hybridStatusMessage
        appState.strictOfflineMode -> "Strict Offline Only is ON — voice and reasoning stay completely on this device."
        else -> "Your vault, PDFs, screenshots, and conversations never leave your phone."
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(p.bg)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(p.soft)
                    .clickable(onClick = onBackHome)
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Text("← Back", color = p.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
            Text("Privacy & Calls", color = p.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.padding(horizontal = 28.dp))
        }

        // Local Brain Status Card
        Surface(
            color = p.card,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, if (offlineBrainReady) p.trust.copy(alpha = 0.35f) else p.border, RoundedCornerShape(18.dp))
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = statusHeadline,
                    color = if (offlineBrainReady) p.trust else p.text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = statusDetail,
                    color = p.muted,
                    fontSize = 12.sp,
                    lineHeight = 18.sp
                )

                if (!appState.sherpaAsrReady || !appState.liteRtTaskReady) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Allow sync on mobile data",
                            color = p.text,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Switch(
                            checked = appState.allowBrainSyncOnCellular,
                            onCheckedChange = onToggleAllowCellularSync,
                            colors = SwitchDefaults.colors(checkedTrackColor = p.trust)
                        )
                    }
                    Button(
                        onClick = onPrepareOfflineBrainAndVoice,
                        colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.accentText),
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (syncPct != null && syncPct in 1..99) {
                                "Syncing in background ($syncPct%)"
                            } else {
                                "Sync Private Brain"
                            },
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }

        // Strict Offline Voice Toggle
        Surface(
            color = p.card,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, p.border, RoundedCornerShape(18.dp))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Strict Offline Voice", color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = if (appState.strictOfflineMode) {
                            "Airplane-safe local Whisper voice always on."
                        } else {
                            "Streaming speech primary with local Whisper fallback."
                        },
                        color = p.muted,
                        fontSize = 12.sp
                    )
                }
                Switch(
                    checked = appState.strictOfflineMode,
                    onCheckedChange = onToggleStrictOffline,
                    colors = SwitchDefaults.colors(checkedTrackColor = p.trust)
                )
            }
        }

        // Performance & Model Levers (E4B/E2B tier, GPU/NPU/CPU backend, experimental speculative decoding)
        Surface(
            color = p.card,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, p.border, RoundedCornerShape(18.dp))
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Performance & Model", color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)

                Text("Model Size", color = p.muted, fontSize = 12.sp)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    com.praxis.orbit.modelmanager.Gemma4GpuTier.entries.forEach { tier ->
                        val selected = appState.preferredModelTier.equals(tier.name, ignoreCase = true)
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (selected) p.accent else p.soft)
                                .clickable { onSelectModelTier(tier.name) }
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = tier.shortLabel,
                                color = if (selected) p.accentText else p.text,
                                fontSize = 11.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                            )
                        }
                    }
                }

                val selectedTier = com.praxis.orbit.modelmanager.Gemma4GpuTier.fromId(appState.preferredModelTier)
                val selectedTierInstalled = remember(appState.preferredModelTier, appState.liteRtTaskReady) {
                    com.praxis.orbit.modelmanager.LiteRtModelDownloader.hasTierInstalled(
                        java.io.File(context.filesDir, "litert_gpu"),
                        selectedTier
                    )
                }
                if (!selectedTierInstalled) {
                    Button(
                        onClick = onPrepareOfflineBrainAndVoice,
                        colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.accentText),
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Sync ${selectedTier.displayName}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                Text("Compute Backend", color = p.muted, fontSize = 12.sp)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    com.praxis.orbit.intelligence.LiteRtBackendPreference.entries.forEach { backend ->
                        val selected = appState.preferredBackend.equals(backend.name, ignoreCase = true)
                        val chipLabel = when (backend) {
                            com.praxis.orbit.intelligence.LiteRtBackendPreference.GPU -> "GPU"
                            com.praxis.orbit.intelligence.LiteRtBackendPreference.NPU_AUTO -> "NPU Auto"
                            com.praxis.orbit.intelligence.LiteRtBackendPreference.CPU -> "CPU"
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (selected) p.accent else p.soft)
                                .clickable { onSelectBackendPreference(backend.name) }
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = chipLabel,
                                color = if (selected) p.accentText else p.text,
                                fontSize = 11.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Speculative Decoding (Beta)", color = p.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text(
                            text = "Experimental LiteRT-LM flag; automatically skipped if unsupported on this device.",
                            color = p.muted,
                            fontSize = 11.sp,
                            lineHeight = 15.sp
                        )
                    }
                    Switch(
                        checked = appState.speculativeDecodingEnabled,
                        onCheckedChange = onToggleSpeculativeDecoding,
                        colors = SwitchDefaults.colors(checkedTrackColor = p.trust)
                    )
                }
            }
        }

        // Name & Check-In Settings
        Surface(
            color = p.card,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, p.border, RoundedCornerShape(18.dp))
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("How Orbit Addresses You", color = p.muted, fontSize = 12.sp)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(p.soft)
                            .padding(horizontal = 14.dp, vertical = 11.dp)
                    ) {
                        BasicTextField(
                            value = nameDraft,
                            onValueChange = { nameDraft = it.take(32) },
                            singleLine = true,
                            textStyle = TextStyle(color = p.text, fontSize = 14.sp),
                            cursorBrush = SolidColor(p.text),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Button(
                        onClick = { onUpdateUserName(nameDraft) },
                        colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.accentText),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Save", fontSize = 12.sp)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Daily Check-In Calls", color = p.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text(
                            text = if (appState.scheduledCallsEnabled) {
                                "Scheduled around ${appState.morningCallHour}:${appState.morningCallMinute.toString().padStart(2, '0')}"
                            } else "Paused — reminder calls only",
                            color = p.muted,
                            fontSize = 12.sp
                        )
                    }
                    Switch(
                        checked = appState.scheduledCallsEnabled,
                        onCheckedChange = onToggleScheduledCalls,
                        colors = SwitchDefaults.colors(checkedTrackColor = p.trust)
                    )
                }

                Button(
                    onClick = { OrbitNotificationListenerService.openNotificationAccessSettings(context) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (notifListenerEnabled) p.trustSoft else p.soft,
                        contentColor = if (notifListenerEnabled) p.trust else p.text
                    ),
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (notifListenerEnabled) "Private Notification Summary Connected" else "Enable Private Notification Summary",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                Button(
                    onClick = onTestOrbitCallNow,
                    colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.accentText),
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Test Proactive Orbit Call", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "Orbit · Personal & Confidential on this device",
                color = p.muted,
                fontSize = 11.sp
            )
        }
    }
}
