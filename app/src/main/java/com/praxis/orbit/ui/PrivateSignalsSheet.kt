package com.praxis.orbit.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.praxis.orbit.call.OrbitCallScheduler
import com.praxis.orbit.ingestion.OrbitNotificationListenerService
import com.praxis.orbit.ingestion.PrivateSignalsHelper
import com.praxis.orbit.ui.theme.LocalOrbitPalette
import com.praxis.orbit.vault.GalleryDocumentIndexer

/**
 * Calm Multi-OEM Private Signals Setup & App Allowlist Sheet (Quiet Paper style).
 * Refreshes every permission live on ON_RESUME so testers see immediate green feedback
 * as they return from Android Settings — including sideload "Allow restricted settings" guidance.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PrivateSignalsSheetContent(
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val p = LocalOrbitPalette.current

    var status by remember { mutableStateOf(PrivateSignalsHelper.captureStatus(context)) }
    var disabledApps by remember { mutableStateOf(PrivateSignalsHelper.getDisabledAppKeys(context)) }
    var ahaInsights by remember { mutableStateOf<List<String>>(emptyList()) }
    var vaultSizeLine by remember { mutableStateOf("") }
    val oemGuidance = remember { PrivateSignalsHelper.getOemGuidance() }

    val pdfTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            GalleryDocumentIndexer.savePdfTreeUri(context, treeUri)
            GalleryDocumentIndexer.runOnce(context)
            status = PrivateSignalsHelper.captureStatus(context)
        }
    }

    val galleryPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        status = PrivateSignalsHelper.captureStatus(context)
        if (status.galleryAccessGranted) {
            GalleryDocumentIndexer.runOnce(context)
        }
    }

    val smsPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        status = PrivateSignalsHelper.captureStatus(context)
    }

    val callLogPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        status = PrivateSignalsHelper.captureStatus(context)
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                status = PrivateSignalsHelper.captureStatus(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(status.notificationAccessEnabled, status.galleryAccessGranted, status.pdfFolderConnected) {
        ahaInsights = PrivateSignalsHelper.buildAhaInsights(context)
        val stats = com.praxis.orbit.vault.ConfidentialVaultService.estimateIndexStats(context)
        vaultSizeLine = "${stats.docCount} docs · ${stats.formattedSizeLabel} index · 0 file copies"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 520.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Connect Private Signals",
                    color = p.text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = if (vaultSizeLine.isNotBlank()) vaultSizeLine else "100% on-device · 0 personal bytes sent to cloud",
                    color = p.muted,
                    fontSize = 11.sp
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (status.coreReadyCount == 5) p.trustSoft else p.soft)
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "${status.coreReadyCount}/5 ready",
                    color = if (status.coreReadyCount == 5) p.trust else p.text,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        // Core 4 signals (all needed for best experience on every phone)
        SignalToggleRow(
            title = "Notification Radar",
            subtitle = "WhatsApp, Gmail, SMS, bills, PNRs & missed calls",
            ready = status.notificationAccessEnabled,
            actionLabel = if (status.notificationAccessEnabled) "Connected" else "Enable",
            onClick = { OrbitNotificationListenerService.openNotificationAccessSettings(context) }
        )
        SignalToggleRow(
            title = "Exact Alarms & Calls",
            subtitle = "Wakes locked phone on time (no 2-hour delay)",
            ready = status.exactAlarmsReady,
            actionLabel = if (status.exactAlarmsReady) "On time" else "Allow",
            onClick = { OrbitCallScheduler.openExactAlarmSettings(context) }
        )
        SignalToggleRow(
            title = "Battery Unrestricted",
            subtitle = "Stops OS sleep from holding reminders",
            ready = status.batteryUnrestricted,
            actionLabel = if (status.batteryUnrestricted) "Active" else "Set",
            onClick = { OrbitCallScheduler.openBatteryOptimizationSettings(context) }
        )
        SignalToggleRow(
            title = "Gallery OCR Index",
            subtitle = "Find RC, insurance & screenshots (zero copies)",
            ready = status.galleryAccessGranted,
            actionLabel = if (status.galleryAccessGranted) "Active" else "Allow",
            onClick = {
                val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    Manifest.permission.READ_MEDIA_IMAGES
                } else {
                    Manifest.permission.READ_EXTERNAL_STORAGE
                }
                galleryPermLauncher.launch(perm)
            }
        )
        SignalToggleRow(
            title = "PDFs & Downloads Folder",
            subtitle = "Pick once — auto-syncs & cleans deleted PDFs",
            ready = status.pdfFolderConnected,
            actionLabel = if (status.pdfFolderConnected) "Synced" else "Pick",
            onClick = { pdfTreeLauncher.launch(null) }
        )

        // Optional sideload-APK backfill signals
        Text(
            text = "Optional · Manual APK backfill",
            color = p.muted,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(top = 4.dp)
        )
        SignalToggleRow(
            title = "SMS Bills & Expenses",
            subtitle = "Scan past bank/bill SMS locally (skips OTPs)",
            ready = status.smsAccessGranted,
            actionLabel = if (status.smsAccessGranted) "Active" else "Allow",
            onClick = { smsPermLauncher.launch(Manifest.permission.READ_SMS) }
        )
        val audioPermLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { status = PrivateSignalsHelper.captureStatus(context) }
        val allFilesReady = remember(status) { com.praxis.orbit.retrieval.PhoneMediaFinder.hasAllFilesAccess() }
        val audioReady = remember(status) {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                androidx.core.content.ContextCompat.checkSelfPermission(
                    context, Manifest.permission.READ_MEDIA_AUDIO
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            } else {
                status.galleryAccessGranted
            }
        }
        SignalToggleRow(
            title = "All Files & Documents",
            subtitle = "Fetch PDFs, Docs, WhatsApp & Downloads beyond Vault",
            ready = allFilesReady,
            actionLabel = if (allFilesReady) "Active" else "Allow",
            onClick = { com.praxis.orbit.retrieval.PhoneMediaFinder.openAllFilesAccessSettings(context) }
        )
        SignalToggleRow(
            title = "Audio & Voice Recordings",
            subtitle = "Find local recordings, songs & sound files",
            ready = audioReady,
            actionLabel = if (audioReady) "Active" else "Allow",
            onClick = {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                    audioPermLauncher.launch(Manifest.permission.READ_MEDIA_AUDIO)
                } else {
                    audioPermLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
                }
            }
        )
        val gpsMediaReady = remember(status) {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                androidx.core.content.ContextCompat.checkSelfPermission(
                    context, Manifest.permission.ACCESS_MEDIA_LOCATION
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            } else true
        }
        val gpsMediaLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { status = PrivateSignalsHelper.captureStatus(context) }
        var clipStatus by remember(status) { mutableStateOf(com.praxis.orbit.vault.VisualClipEngine.status(context)) }
        var clipProgressLabel by remember { mutableStateOf<String?>(null) }
        var clipDownloading by remember { mutableStateOf(false) }
        val clipScope = rememberCoroutineScope()
        SignalToggleRow(
            title = "Photo Places (GPS EXIF)",
            subtitle = "Matches trips like McLeodganj offline (0 network)",
            ready = gpsMediaReady,
            actionLabel = if (gpsMediaReady) "Active" else "Allow",
            onClick = {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    gpsMediaLauncher.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)
                }
            }
        )
        SignalToggleRow(
            title = "Visual Search Pack",
            subtitle = clipProgressLabel ?: "${clipStatus.packName} · ${clipStatus.approxSizeLabel} (0 MB APK bloat)",
            ready = clipStatus.installed,
            actionLabel = when {
                clipStatus.installed -> "Ready"
                clipDownloading -> "Syncing..."
                else -> "Download"
            },
            onClick = {
                if (!clipStatus.installed && !clipDownloading) {
                    clipDownloading = true
                    clipProgressLabel = "Starting Wi-Fi download..."
                    clipScope.launch {
                        val res = com.praxis.orbit.vault.VisualClipEngine.downloadPack(
                            context = context,
                            requireWifi = true,
                            onProgress = { _, lbl ->
                                withContext(Dispatchers.Main) { clipProgressLabel = lbl }
                            }
                        )
                        clipDownloading = false
                        res.onSuccess {
                            clipStatus = it
                            clipProgressLabel = "Downloaded & ready on device"
                        }.onFailure { err ->
                            clipProgressLabel = err.message ?: "Download failed"
                        }
                    }
                }
            }
        )
        SignalToggleRow(
            title = "Call Log Cadence",
            subtitle = "Inner-circle frequency & follow-up nudges",
            ready = status.callLogAccessGranted,
            actionLabel = if (status.callLogAccessGranted) "Active" else "Allow",
            onClick = { callLogPermLauncher.launch(Manifest.permission.READ_CALL_LOG) }
        )

        // OEM-specific sideload guidance card (Xiaomi/HyperOS, Samsung, OnePlus, Vivo, Pixel)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(p.soft)
                .border(1.dp, p.border, RoundedCornerShape(14.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${oemGuidance.brandLabel} setup tip",
                    color = p.text,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Open App info ›",
                    color = p.trust,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.clickable { PrivateSignalsHelper.openAppDetailsSettings(context) }
                )
            }
            oemGuidance.steps.forEachIndexed { idx, step ->
                Text(
                    text = "${idx + 1}. $step",
                    color = p.muted,
                    fontSize = 11.sp,
                    lineHeight = 16.sp
                )
            }
        }

        // Per-app notification allowlist chips (user stays in control!)
        Text(
            text = "Apps Orbit may read locally",
            color = p.muted,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            PrivateSignalsHelper.APP_OPTIONS.forEach { opt ->
                val enabled = opt.key !in disabledApps
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (enabled) p.trustSoft else p.card)
                        .border(1.dp, if (enabled) p.trust else p.border, RoundedCornerShape(999.dp))
                        .clickable {
                            PrivateSignalsHelper.setAppEnabled(context, opt.key, !enabled)
                            disabledApps = PrivateSignalsHelper.getDisabledAppKeys(context)
                        }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = if (enabled) "✓ ${opt.label}" else opt.label,
                        color = if (enabled) p.trust else p.muted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // Instant "Aha!" preview of real local discoveries
        if (ahaInsights.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(p.card)
                    .border(1.dp, p.border, RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "Already noticed locally",
                    color = p.trust,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
                ahaInsights.forEach { line ->
                    Text(text = "• $line", color = p.text, fontSize = 11.sp, lineHeight = 16.sp)
                }
            }
        }

        Spacer(modifier = Modifier.height(2.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onClose) {
                Text("Done", color = p.text, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun SignalToggleRow(
    title: String,
    subtitle: String,
    ready: Boolean,
    actionLabel: String,
    onClick: () -> Unit
) {
    val p = LocalOrbitPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(p.soft)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(text = title, color = p.text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text(text = subtitle, color = p.muted, fontSize = 10.sp)
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(if (ready) p.trustSoft else p.card)
                .border(1.dp, if (ready) p.trust else p.border, RoundedCornerShape(999.dp))
                .padding(horizontal = 10.dp, vertical = 4.dp)
        ) {
            Text(
                text = if (ready) "✓ $actionLabel" else actionLabel,
                color = if (ready) p.trust else p.text,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}
