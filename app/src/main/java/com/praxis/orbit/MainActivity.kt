package com.praxis.orbit

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.activity.viewModels
import androidx.core.app.ActivityCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.praxis.orbit.call.OrbitIncomingCallReceiver
import com.praxis.orbit.companion.CallTriggerReason
import com.praxis.orbit.models.OrbitScreen
import com.praxis.orbit.permissions.PermissionManager
import com.praxis.orbit.security.VaultSecurityManager
import com.praxis.orbit.ui.HomeScreen
import com.praxis.orbit.ui.LivingOrbHost
import com.praxis.orbit.ui.OrbitCallScreen
import com.praxis.orbit.ui.OrbitViewModel
import com.praxis.orbit.ui.TaskPreviewScreen
import com.praxis.orbit.ui.theme.OrbitTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Main entry activity for Orbit.
 * Coordinates Compose screens, Biometric Vault Gate, FLAG_SECURE protection,
 * runtime microphone permission on demand, and Hilt-injected OrbitViewModel.
 */
@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    @Inject
    lateinit var permissionManager: PermissionManager

    private val orbitViewModel: OrbitViewModel by viewModels()

    private var pendingSharedText by mutableStateOf<String?>(null)
    private var pendingSharedUri by mutableStateOf<android.net.Uri?>(null)
    private var pendingSharedMime by mutableStateOf("")
    private var pendingVaultResult by mutableStateOf<com.praxis.orbit.vault.VaultIngestResult?>(null)
    private var pendingVaultTextForShield by mutableStateOf<String?>(null)
    private var paRefreshTick by androidx.compose.runtime.mutableIntStateOf(0)
    private var paImportNotice by mutableStateOf<String?>(null)
    private var pendingWidgetAction by mutableStateOf<String?>(null)
    private var pendingIncomingCallReason by mutableStateOf<CallTriggerReason?>(null)
    private var pendingIncomingAutoAnswer by mutableStateOf(false)
    private var pendingReminderTitle by mutableStateOf<String?>(null)
    private var pendingReminderTimeLabel by mutableStateOf<String?>(null)
    private var pendingContactName by mutableStateOf<String?>(null)
    private var pendingContactNumber by mutableStateOf<String?>(null)

    private val restrictedVoice by lazy { com.praxis.orbit.call.RestrictedSession.enabled(this) }

    private fun handleIncomingIntent(incoming: Intent?) {
        if (restrictedVoice) return
        if (incoming == null) return
        val callReasonName = incoming.getStringExtra(OrbitIncomingCallReceiver.EXTRA_CALL_REASON)
        if (!callReasonName.isNullOrBlank()) {
            com.praxis.orbit.call.OrbitCallRingService.stopRinging(this)
            pendingIncomingCallReason = runCatching { CallTriggerReason.valueOf(callReasonName) }
                .getOrDefault(CallTriggerReason.MORNING_CHECK_IN)
            pendingIncomingAutoAnswer = incoming.getBooleanExtra(OrbitIncomingCallReceiver.EXTRA_AUTO_ANSWER, false)
            pendingReminderTitle = incoming.getStringExtra(OrbitIncomingCallReceiver.EXTRA_REMINDER_TITLE)
            pendingReminderTimeLabel = incoming.getStringExtra(OrbitIncomingCallReceiver.EXTRA_REMINDER_TIME_LABEL)
            pendingContactName = incoming.getStringExtra(OrbitIncomingCallReceiver.EXTRA_CONTACT_NAME)
            pendingContactNumber = incoming.getStringExtra(OrbitIncomingCallReceiver.EXTRA_CONTACT_NUMBER)
        }
        val widgetAction = incoming.getStringExtra(com.praxis.orbit.ui.OrbitOmniboxWidgetProvider.EXTRA_WIDGET_ACTION)
        if (!widgetAction.isNullOrBlank()) {
            pendingWidgetAction = widgetAction
        }
        if (incoming.action == Intent.ACTION_SEND && incoming.type == "text/plain") {
            pendingSharedText = incoming.getStringExtra(Intent.EXTRA_TEXT)?.trim()
        }
        if (incoming.action == Intent.ACTION_SEND &&
            (incoming.type?.startsWith("image/") == true ||
                incoming.type == "application/pdf" ||
                incoming.type == "application/zip" ||
                incoming.type == "application/x-zip-compressed")
        ) {
            @Suppress("DEPRECATION")
            pendingSharedUri = incoming.getParcelableExtra(Intent.EXTRA_STREAM)
            pendingSharedMime = incoming.type.orEmpty()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Wake & display over lock screen when an Orbit reminder/check-in call arrives!
        if (restrictedVoice) {
            // Never display private previews over the device lock screen.
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
            if (Build.VERSION.SDK_INT >= 27) setShowWhenLocked(false)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        enableEdgeToEdge()
        // Always enforce FLAG_SECURE so unlocked vault screens & Recents thumbnails cannot be captured.
        VaultSecurityManager.setScreenCaptureProtected(this, protected = true)
        handleIncomingIntent(intent)

        setContent {
            OrbitTheme {
                val uiState by orbitViewModel.uiState.collectAsStateWithLifecycle()
                val callState by orbitViewModel.callState.collectAsStateWithLifecycle()
                var pendingCallAfterMicGrant by remember { mutableStateOf<Pair<CallTriggerReason, Boolean>?>(null) }

                DisposableEffect(Unit) {
                    val processLifecycle = ProcessLifecycleOwner.get().lifecycle
                    val observer = LifecycleEventObserver { _, event ->
                        when (event) {
                            Lifecycle.Event.ON_STOP -> {
                                if (restrictedVoice) orbitViewModel.onEndCall()
                                orbitViewModel.onAppBackgrounded()
                            }
                            Lifecycle.Event.ON_START -> orbitViewModel.onAppForegrounded()
                            else -> Unit
                        }
                    }
                    processLifecycle.addObserver(observer)
                    onDispose {
                        processLifecycle.removeObserver(observer)
                    }
                }

                LaunchedEffect(pendingSharedText, uiState.isVaultLocked) {
                    val text = pendingSharedText
                    if (!uiState.isVaultLocked && !text.isNullOrBlank()) {
                        if (com.praxis.orbit.ingestion.WhatsAppChatExportParser.looksLikeWhatsAppExport(text)) {
                            val imported = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                val parsed = com.praxis.orbit.ingestion.WhatsAppChatExportParser.parseText(text)
                                val dao = com.praxis.orbit.data.TaskDatabase.getInstance(this@MainActivity).brainDao()
                                parsed.signals.forEach { sig ->
                                    runCatching { com.praxis.orbit.ingestion.CrossAppSignalExtractor.persistAndLink(sig, dao) }
                                    com.praxis.orbit.companion.PaOpenLoopEngine.ingestSignal(this@MainActivity, sig)
                                }
                                parsed
                            }
                            paRefreshTick++
                            paImportNotice = if (imported.signals.isNotEmpty()) {
                                "Saved ${imported.signals.size} item(s) from ${imported.chatLabel}."
                            } else {
                                "No links or action items found in that chat."
                            }
                        } else {
                            val sanitized = com.praxis.orbit.security.IngestionTrustBoundary.sanitizeExternalContent(
                                text,
                                com.praxis.orbit.data.TrustOrigin.EXTERNAL_UNTRUSTED
                            )
                            pendingVaultTextForShield = sanitized
                        }
                        orbitViewModel.onNavigateHome()
                        pendingSharedText = null
                    }
                }

                LaunchedEffect(pendingSharedUri, uiState.isVaultLocked) {
                    val uri = pendingSharedUri
                    val mime = pendingSharedMime
                    if (!uiState.isVaultLocked && uri != null) {
                        if (mime == "application/zip" || mime == "application/x-zip-compressed") {
                            val imported = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                val parsed = runCatching {
                                    contentResolver.openInputStream(uri)?.use { stream ->
                                        com.praxis.orbit.ingestion.WhatsAppChatExportParser.parseZipStream(stream)
                                    }
                                }.getOrNull()
                                if (parsed != null) {
                                    val dao = com.praxis.orbit.data.TaskDatabase.getInstance(this@MainActivity).brainDao()
                                    parsed.signals.forEach { sig ->
                                        runCatching { com.praxis.orbit.ingestion.CrossAppSignalExtractor.persistAndLink(sig, dao) }
                                        com.praxis.orbit.companion.PaOpenLoopEngine.ingestSignal(this@MainActivity, sig)
                                    }
                                }
                                parsed
                            }
                            paRefreshTick++
                            paImportNotice = when {
                                imported == null -> "Couldn't read that WhatsApp zip."
                                imported.signals.isNotEmpty() -> "Saved ${imported.signals.size} item(s) from ${imported.chatLabel}."
                                else -> "No links or action items found in ${imported.chatLabel}."
                            }
                            orbitViewModel.onNavigateHome()
                        } else {
                            val ingested = com.praxis.orbit.vault.ConfidentialVaultService.ingestSharedUri(
                                context = this@MainActivity,
                                uri = uri,
                                mimeType = mime
                            )
                            if (ingested != null) {
                                pendingVaultResult = ingested
                                orbitViewModel.onNavigateHome()
                            }
                        }
                        pendingSharedUri = null
                    }
                }

                val triggerBiometricUnlock = remember(orbitViewModel) {
                    {
                        VaultSecurityManager.authenticateWithBiometrics(
                            activity = this@MainActivity,
                            onSuccess = orbitViewModel::onUnlockVaultSucceeded,
                            onError = orbitViewModel::onUnlockVaultFailed
                        )
                    }
                }

                LaunchedEffect(uiState.isVaultLocked) {
                    if (uiState.isVaultLocked) {
                        triggerBiometricUnlock()
                    }
                }

                val oneTimePermissionsLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions()
                ) { _ ->
                    getSharedPreferences("orbit_runtime_perm_prefs", MODE_PRIVATE)
                        .edit().putBoolean("prompted_v1", true).apply()
                }

                LaunchedEffect(uiState.isVaultLocked) {
                    if (!restrictedVoice && !uiState.isVaultLocked) {
                        val prefs = getSharedPreferences("orbit_runtime_perm_prefs", MODE_PRIVATE)
                        if (!prefs.getBoolean("prompted_v1", false)) {
                            val requested = buildList {
                                add(Manifest.permission.RECORD_AUDIO)
                                add(Manifest.permission.READ_CONTACTS)
                                add(Manifest.permission.READ_CALENDAR)
                                add(Manifest.permission.WRITE_CALENDAR)
                                add(Manifest.permission.READ_SMS)
                                add(Manifest.permission.READ_CALL_LOG)
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    add(Manifest.permission.POST_NOTIFICATIONS)
                                    add(Manifest.permission.READ_MEDIA_IMAGES)
                                    add(Manifest.permission.READ_MEDIA_VIDEO)
                                    add(Manifest.permission.READ_MEDIA_AUDIO)
                                    add(Manifest.permission.ACCESS_MEDIA_LOCATION)
                                } else {
                                    add(Manifest.permission.READ_EXTERNAL_STORAGE)
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                        add(Manifest.permission.ACCESS_MEDIA_LOCATION)
                                    }
                                }
                            }.filter { perm ->
                                ContextCompat.checkSelfPermission(this@MainActivity, perm) != PackageManager.PERMISSION_GRANTED
                            }
                            if (requested.isNotEmpty()) {
                                oneTimePermissionsLauncher.launch(requested.toTypedArray())
                            } else {
                                prefs.edit().putBoolean("prompted_v1", true).apply()
                            }
                        }
                    }
                }

                val micPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) { granted ->
                    val shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(
                        this@MainActivity,
                        Manifest.permission.RECORD_AUDIO
                    )
                    val queuedCall = pendingCallAfterMicGrant
                    pendingCallAfterMicGrant = null
                    if (queuedCall != null) {
                        val (reason, ringFirst) = queuedCall
                        val rTitle = pendingReminderTitle
                        val rTime = pendingReminderTimeLabel
                        val cName = pendingContactName
                        val cNum = pendingContactNumber
                        pendingReminderTitle = null
                        pendingReminderTimeLabel = null
                        pendingContactName = null
                        pendingContactNumber = null
                        if (ringFirst) {
                            orbitViewModel.onIncomingOrbitCall(reason, autoAnswer = false, rTitle, rTime, cName, cNum)
                        } else {
                            orbitViewModel.onStartDirectCall(reason, rTitle, rTime, cName, cNum)
                        }
                    } else {
                        orbitViewModel.onMicPermissionResult(
                            granted = granted,
                            shouldShowRationale = shouldShowRationale
                        )
                    }
                }

                val launchCallWithMicCheck = remember(orbitViewModel, permissionManager) {
                    { reason: CallTriggerReason, ringFirst: Boolean ->
                        if (permissionManager.isMicrophonePermissionGranted()) {
                            if (ringFirst) {
                                orbitViewModel.onIncomingOrbitCall(reason, autoAnswer = false)
                            } else {
                                orbitViewModel.onStartDirectCall(reason)
                            }
                        } else {
                            pendingCallAfterMicGrant = reason to ringFirst
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    }
                }

                if (restrictedVoice && !uiState.isVaultLocked) {
                    androidx.activity.compose.BackHandler(enabled = callState.phase != com.praxis.orbit.call.OrbitCallPhase.IDLE) {
                        orbitViewModel.onEndCall()
                    }
                    DisposableEffect(callState.sessionId) {
                        if (callState.sessionId.isNotEmpty()) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        onDispose { window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
                    }
                    com.praxis.orbit.ui.RestrictedVoiceScreen(callState,
                        start = { launchCallWithMicCheck(CallTriggerReason.MANUAL_USER_CALL, false) },
                        end = orbitViewModel::onEndCall,
                        interrupt = orbitViewModel::onInterruptAndListen,
                        quick = { text ->
                            if (text != null || permissionManager.isMicrophonePermissionGranted()) {
                                orbitViewModel.onRestrictedOrbTurn(text)
                            } else micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        },
                        mute = orbitViewModel::onToggleCallMute,
                        speaker = orbitViewModel::onToggleCallSpeaker,
                        captions = orbitViewModel::onToggleCallCaptions,
                        submit = orbitViewModel::onSubmitTypedCallTurn)
                    return@OrbitTheme
                }

                LaunchedEffect(pendingIncomingCallReason, uiState.isVaultLocked) {
                    val reason = pendingIncomingCallReason
                    if (!uiState.isVaultLocked && reason != null) {
                        val autoAnswer = pendingIncomingAutoAnswer
                        pendingIncomingCallReason = null
                        pendingIncomingAutoAnswer = false
                        if (permissionManager.isMicrophonePermissionGranted()) {
                            val rTitle = pendingReminderTitle
                            val rTime = pendingReminderTimeLabel
                            val cName = pendingContactName
                            val cNum = pendingContactNumber
                            pendingReminderTitle = null
                            pendingReminderTimeLabel = null
                            pendingContactName = null
                            pendingContactNumber = null
                            orbitViewModel.onIncomingOrbitCall(
                                reason = reason,
                                autoAnswer = autoAnswer,
                                reminderTitle = rTitle,
                                reminderTimeLabel = rTime,
                                contactName = cName,
                                contactNumber = cNum
                            )
                        } else {
                            pendingCallAfterMicGrant = reason to !autoAnswer
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    }
                }

                val onVoiceClick = remember(orbitViewModel, permissionManager) {
                    {
                        if (permissionManager.isMicrophonePermissionGranted()) {
                            orbitViewModel.startVoiceCapture()
                        } else {
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    }
                }

                LaunchedEffect(pendingWidgetAction, uiState.isVaultLocked) {
                    val action = pendingWidgetAction
                    if (!uiState.isVaultLocked && !action.isNullOrBlank()) {
                        orbitViewModel.onNavigateHome()
                        when (action) {
                            "voice" -> onVoiceClick()
                            "ask" -> orbitViewModel.onSelectTextMode()
                            "camera" -> orbitViewModel.onSelectTextMode()
                        }
                        pendingWidgetAction = null
                    }
                }

                BackHandler(
                    enabled = !uiState.isVaultLocked &&
                        uiState.currentScreen != OrbitScreen.Home &&
                        uiState.currentScreen != OrbitScreen.Onboarding
                ) {
                    when (uiState.currentScreen) {
                        OrbitScreen.Call -> {
                            orbitViewModel.onEndCall()
                            orbitViewModel.onDismissCallSummary()
                        }
                        else -> orbitViewModel.onNavigateHome()
                    }
                }

                LaunchedEffect(pendingIncomingCallReason, uiState.currentScreen) {
                    if (pendingIncomingCallReason != null || uiState.currentScreen == OrbitScreen.Call) {
                        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                }

                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    if (uiState.isVaultLocked) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding)
                                .padding(24.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = if (pendingIncomingCallReason != null) "Orbit is calling" else "Orbit Vault Locked",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = if (pendingIncomingCallReason != null) {
                                    val label = listOfNotNull(pendingReminderTimeLabel, pendingContactName ?: pendingReminderTitle)
                                        .filter { it.isNotBlank() }.joinToString(" • ")
                                    if (label.isNotBlank()) "Reminder: $label — unlock to answer."
                                    else "Your scheduled check-in call is ready — unlock to answer."
                                } else {
                                    "Verify with your fingerprint or device PIN to access your encrypted personal assistant."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            uiState.vaultLockError?.let { err ->
                                Spacer(modifier = Modifier.height(10.dp))
                                Text(
                                    text = err,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                            Spacer(modifier = Modifier.height(20.dp))
                            Button(onClick = triggerBiometricUnlock) {
                                Text("Unlock Orbit")
                            }
                        }
                    } else {
                        when (uiState.currentScreen) {
                            OrbitScreen.Onboarding -> {
                                com.praxis.orbit.ui.OnboardingScreen(
                                    initialName = uiState.userName,
                                    onFinishOnboarding = { name, callsEnabled, mHour, mMin, launchDemoCall ->
                                        orbitViewModel.onCompleteOnboarding(name, callsEnabled, mHour, mMin)
                                        if (launchDemoCall) {
                                            launchCallWithMicCheck(CallTriggerReason.MORNING_CHECK_IN, true)
                                        }
                                    },
                                    modifier = Modifier.padding(innerPadding)
                                )
                            }

                            OrbitScreen.Home -> {
                                LivingOrbHost(
                                    appState = uiState,
                                    onStartVoiceCapture = onVoiceClick,
                                    onStopVoiceCapture = orbitViewModel::onStopVoiceCapture,
                                    onClearVoiceInput = orbitViewModel::onClearInput,
                                    onCallOrbit = { launchCallWithMicCheck(CallTriggerReason.MANUAL_USER_CALL, false) },
                                    onOpenModelSetup = orbitViewModel::onOpenBrainPrivacy,
                                    onSpeakReply = orbitViewModel::speakOrbReply,
                                    onStopSpeech = orbitViewModel::stopOrbSpeech,
                                    onNoteFastPath = orbitViewModel::noteFastPathExchange,
                                    onConsumeToolPills = orbitViewModel::consumeLastToolPills,
                                    onAskSlm = { input, history, memory, streamTts, onPartial ->
                                        orbitViewModel.converseForLivingOrb(
                                            userInput = input,
                                            conversationHistory = history,
                                            memoryContext = memory,
                                            streamTts = streamTts,
                                            onPartialUpdate = onPartial
                                        )
                                    },
                                    incomingVaultResult = pendingVaultResult,
                                    onVaultResultConsumed = { pendingVaultResult = null },
                                    incomingSharedText = pendingVaultTextForShield,
                                    onSharedTextConsumed = { pendingVaultTextForShield = null },
                                    paRefreshTick = paRefreshTick,
                                    incomingPaNotice = paImportNotice,
                                    onPaNoticeConsumed = { paImportNotice = null },
                                    modifier = Modifier.padding(innerPadding)
                                )
                            }

                            OrbitScreen.BrainPrivacy -> {
                                com.praxis.orbit.ui.BrainPrivacyScreen(
                                    appState = uiState,
                                    onBackHome = orbitViewModel::onNavigateHome,
                                    onToggleStrictOffline = orbitViewModel::onToggleStrictOffline,
                                    onToggleAllowCellularSync = orbitViewModel::onToggleAllowBrainSyncOnCellular,
                                    onUpdateUserName = orbitViewModel::onUpdateUserName,
                                    onToggleScheduledCalls = orbitViewModel::onToggleScheduledCalls,
                                    onPrepareOfflineBrainAndVoice = orbitViewModel::onPrepareOfflineVoiceOrBrain,
                                    onSelectBackendPreference = orbitViewModel::onSelectBackendPreference,
                                    onToggleSpeculativeDecoding = orbitViewModel::onToggleSpeculativeDecoding,
                                    onSelectModelTier = orbitViewModel::onSelectModelTier,
                                    onTestOrbitCallNow = {
                                        launchCallWithMicCheck(CallTriggerReason.MANUAL_USER_CALL, true)
                                    },
                                    modifier = Modifier.padding(innerPadding)
                                )
                            }

                            OrbitScreen.Call -> {
                                OrbitCallScreen(
                                    callState = callState,
                                    onAnswerCall = orbitViewModel::onAnswerCall,
                                    onDeclineCall = orbitViewModel::onDeclineCall,
                                    onInterruptAndListen = orbitViewModel::onInterruptAndListen,
                                    onToggleMute = orbitViewModel::onToggleCallMute,
                                    onToggleSpeaker = orbitViewModel::onToggleCallSpeaker,
                                    onToggleCaptions = orbitViewModel::onToggleCallCaptions,
                                    onSubmitTypedTurn = orbitViewModel::onSubmitTypedCallTurn,
                                    onEndCall = orbitViewModel::onEndCall,
                                    onUndoMemory = orbitViewModel::onUndoCallMemory,
                                    onDoneSummary = orbitViewModel::onDismissCallSummary,
                                    modifier = Modifier.padding(innerPadding)
                                )
                            }

                            OrbitScreen.TaskPreview -> {
                                TaskPreviewScreen(
                                    response = uiState.lastTaskResponse,
                                    proposals = uiState.proposedActions,
                                    actionStatusMessage = uiState.actionStatusMessage,
                                    engineName = uiState.activeEngineName,
                                    onAddToCalendar = orbitViewModel::onLaunchCalendar,
                                    onSetAlarm = orbitViewModel::onLaunchAlarm,
                                    onRejectTask = orbitViewModel::onRejectProposal,
                                    onBackHome = orbitViewModel::onNavigateHome,
                                    onApproveTaskOnly = orbitViewModel::onApproveProposal,
                                    modifier = Modifier.padding(innerPadding)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
