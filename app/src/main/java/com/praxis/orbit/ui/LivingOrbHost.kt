package com.praxis.orbit.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.praxis.orbit.execution.ActionExecutionResult
import com.praxis.orbit.execution.CalendarAdapter
import com.praxis.orbit.execution.NativeNotesOrchestrator
import com.praxis.orbit.execution.NativeScheduleReader
import com.praxis.orbit.intelligence.ReflexResult
import com.praxis.orbit.intelligence.ReflexRouter
import com.praxis.orbit.models.AppState
import com.praxis.orbit.models.ExtractedTask
import com.praxis.orbit.models.TaskActionType
import com.praxis.orbit.models.VoiceRecognitionState
import com.praxis.orbit.orchestrator.ProposedTaskAction
import com.praxis.orbit.personalization.PersonalityVector
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Unified Living Orb Host:
 * - Observes OrbitViewModel's AppState for real voice capture (partial transcripts, final speech, errors)
 * - Routes fast facts (< 20ms) through ReflexRouter + real NativeScheduleReader + NativeNotesOrchestrator
 * - Routes open multi-turn conversation to the real on-device SLM with clean 8-turn rolling history
 * - Executes real Android Calendar (CalendarAdapter) and Alarm intents with on-demand permissions
 */
@Composable
fun LivingOrbHost(
    appState: AppState,
    onStartVoiceCapture: () -> Unit,
    onStopVoiceCapture: () -> Unit,
    onClearVoiceInput: () -> Unit,
    onCallOrbit: () -> Unit,
    onOpenModelSetup: () -> Unit = {},
    onSpeakReply: (String) -> Unit = {},
    onStopSpeech: () -> Unit = {},
    onNoteFastPath: (String, String) -> Unit = { _, _ -> },
    onConsumeToolPills: () -> List<EphemeralPill> = { emptyList() },
    onAskSlm: suspend (userInput: String, history: String, memoryContext: String, streamTts: Boolean, onPartial: (String) -> Unit) -> String,
    incomingVaultResult: com.praxis.orbit.vault.VaultIngestResult? = null,
    onVaultResultConsumed: () -> Unit = {},
    incomingSharedText: String? = null,
    onSharedTextConsumed: () -> Unit = {},
    paRefreshTick: Int = 0,
    incomingPaNotice: String? = null,
    onPaNoticeConsumed: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val appFilesDir = remember {
        File(context.applicationContext.applicationInfo.dataDir, "files")
    }
    val notesOrchestrator = remember {
        NativeNotesOrchestrator(File(appFilesDir, "orbit_notes"))
    }
    val memoryLedger = remember {
        com.praxis.orbit.memory.PersonalMemoryLedger.shared(context)
    }

    var orbState by remember { mutableStateOf(LivingOrbUiState(userName = appState.userName)) }
    var activeSheet by remember { mutableStateOf(QuietSheetKind.NONE) }
    var vaultDocCount by remember { mutableIntStateOf(0) }
    var spotlightMatches by remember { mutableStateOf<List<com.praxis.orbit.vault.VaultSearchHit>>(emptyList()) }
    var spotlightJob by remember { mutableStateOf<Job?>(null) }
    var paTopLoops by remember { mutableStateOf<List<com.praxis.orbit.companion.PaOpenLoopItem>>(emptyList()) }
    var paWhisperLine by remember { mutableStateOf("") }
    var localPaRefresh by remember { mutableIntStateOf(0) }
    var livingMoments by remember { mutableStateOf<List<LivingMoment>>(emptyList()) }
    var docReturnMoment by remember { mutableStateOf<LivingMoment?>(null) }
    var lastUploadedVaultDoc by remember { mutableStateOf<com.praxis.orbit.vault.VaultSearchHit?>(null) }
    var piiInitialDraft by remember { mutableStateOf("") }
    var persona by remember { mutableStateOf(PersonalityVector()) }
    var lastResolvedContact by remember { mutableStateOf<com.praxis.orbit.execution.ContactMatch?>(null) }
    var pendingDeviceActionInput by remember { mutableStateOf("") }
    var pendingAlarmMins by remember { mutableIntStateOf(6 * 60 + 30) }
    var pendingCalendarDate by remember { mutableStateOf(LocalDate.now()) }
    var pendingCalendarTime by remember { mutableStateOf<LocalTime?>(LocalTime.of(18, 0)) }
    val conversationTurns = remember { mutableStateListOf<String>() }
    val historyPairs = remember { mutableStateListOf<Pair<String, String>>() }
    var slmJob by remember { mutableStateOf<Job?>(null) }
    var wasVoiceListening by remember { mutableStateOf(false) }

    LaunchedEffect(appState.liteRtTaskReady, appState.brainSyncProgressPct, appState.brainSyncStatusText, appState.userName) {
        orbState = orbState.copy(
            userName = appState.userName,
            isDeepBrainReady = appState.liteRtTaskReady,
            brainSyncPct = appState.brainSyncProgressPct,
            brainSyncStatus = appState.brainSyncStatusText
        )
    }

    LaunchedEffect(paRefreshTick, localPaRefresh, docReturnMoment) {
        val (loops, whisper, moments) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val top = com.praxis.orbit.companion.PaOpenLoopEngine.getTopLoops(context, limit = 3)
            val dossier = com.praxis.orbit.companion.PaOpenLoopEngine.loadDossier(context)
            val plans = memoryLedger.getCommitments()
                .filterNot { com.praxis.orbit.memory.PersonalMemoryLedger.isJunkCommitmentDetail(it.detail) }
            val entries = com.praxis.orbit.retrieval.ScheduleTemporalEngine.buildTemporalEntries(
                events = emptyList(),
                commitments = plans,
                dayOffset = 0L
            )
            val expiring = com.praxis.orbit.vault.ConfidentialVaultService
                .findExpiringDocuments(context, withinDays = 30L)
                .firstOrNull()
            val laterSlots = computeLaterSlotLabels(LocalTime.now(), entries)
            val memRecords = com.praxis.orbit.vault.PhotoMemoryEngine.loadIndex(context)
            val flashback = com.praxis.orbit.vault.PhotoMemoryEngine.findFlashback(memRecords)
            val oldOtpCount = com.praxis.orbit.vault.PhotoMemoryEngine.countOldOtpScreenshots(memRecords)
            val built = buildList {
                docReturnMoment?.let { add(it) }
                top.forEach { loop ->
                    add(
                        LivingMoment(
                            id = loop.id,
                            kind = LivingMomentKind.PA_LOOP,
                            headline = loop.title,
                            subtitle = loop.subtitle,
                            primaryLabel = loop.primaryActionLabel,
                            secondaryLabel = "Later",
                            laterSlots = laterSlots,
                            paLoopId = loop.id,
                            url = loop.url
                        )
                    )
                }
                if (expiring != null && top.none { it.title.contains(expiring.title, ignoreCase = true) }) {
                    val whenStr = if (expiring.daysRemaining <= 0) "due" else "${expiring.daysRemaining}d"
                    add(
                        LivingMoment(
                            id = "exp-${expiring.entityId}",
                            kind = LivingMomentKind.EXPIRING_DOC,
                            headline = "${expiring.title} · $whenStr",
                            subtitle = expiring.category,
                            primaryLabel = "Open PDF",
                            secondaryLabel = "Later",
                            laterSlots = laterSlots
                        )
                    )
                }
                val nextUpcoming = entries.firstOrNull {
                    it.status == com.praxis.orbit.retrieval.TemporalStatus.UPCOMING ||
                        it.status == com.praxis.orbit.retrieval.TemporalStatus.IN_PROGRESS
                }
                if (nextUpcoming != null) {
                    add(
                        LivingMoment(
                            id = "next-${nextUpcoming.startLabel}-${nextUpcoming.title.hashCode()}",
                            kind = LivingMomentKind.NEXT_COMMITMENT,
                            headline = nextUpcoming.title,
                            subtitle = nextUpcoming.startLabel,
                            primaryLabel = "See Day",
                            secondaryLabel = "Later",
                            laterSlots = laterSlots
                        )
                    )
                }
                if (flashback != null) {
                    add(
                        LivingMoment(
                            id = "flash-${flashback.title.hashCode()}",
                            kind = LivingMomentKind.FLASHBACK,
                            headline = flashback.title,
                            subtitle = flashback.subtitle,
                            primaryLabel = "See Photos",
                            secondaryLabel = null
                        )
                    )
                }
                if (oldOtpCount >= 5) {
                    add(
                        LivingMoment(
                            id = "otp-cleanup",
                            kind = LivingMomentKind.OTP_CLEANUP,
                            headline = "$oldOtpCount old OTP screenshots",
                            subtitle = "Over 30 days old",
                            primaryLabel = "Review",
                            secondaryLabel = null
                        )
                    )
                }
            }
            Triple(top, com.praxis.orbit.companion.PaOpenLoopEngine.buildWhisperLine(top, dossier), built)
        }
        paTopLoops = loops
        paWhisperLine = whisper
        livingMoments = moments
    }

    LaunchedEffect(incomingPaNotice) {
        val msg = incomingPaNotice
        if (!msg.isNullOrBlank()) {
            orbState = orbState.copy(whisper = msg)
            localPaRefresh++
            onPaNoticeConsumed()
        }
    }

    LaunchedEffect(Unit) {
        data class LaunchSnapshot(
            val turns: List<com.praxis.orbit.memory.LedgerTurn>,
            val docCount: Int,
            val anchorLine: String,
            val anchorAction: String,
            val latestDoc: com.praxis.orbit.vault.VaultSearchHit?
        )
        val snap = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            memoryLedger.ensureLoaded()
            // Quietly index newly added Screenshots / WhatsApp / Download documents with zero file copies
            com.praxis.orbit.vault.GalleryDocumentIndexer.runOnce(context)
            runCatching { com.praxis.orbit.vault.PhotoMemoryEngine.indexRecentMemories(context, maxNewItems = 30) }
            runCatching { com.praxis.orbit.vault.PhotoMemoryEngine.backfillVisualVectors(context, maxItems = 20) }
            val turns = memoryLedger.getRecentTurns(8)
            val vaultStats = com.praxis.orbit.vault.ConfidentialVaultService.estimateIndexStats(context)
            val docs = vaultStats.docCount
            val latest = com.praxis.orbit.vault.ConfidentialVaultService.getLatestUploadedDocument(context)
            val plans = memoryLedger.getCommitments()
                .filterNot { com.praxis.orbit.memory.PersonalMemoryLedger.isJunkCommitmentDetail(it.detail) }
            val entries = com.praxis.orbit.retrieval.ScheduleTemporalEngine.buildTemporalEntries(
                events = emptyList(),
                commitments = plans,
                dayOffset = 0L
            )
            val doneCount = entries.count { it.status == com.praxis.orbit.retrieval.TemporalStatus.DONE }
            val upcoming = entries.filter {
                it.status == com.praxis.orbit.retrieval.TemporalStatus.UPCOMING ||
                    it.status == com.praxis.orbit.retrieval.TemporalStatus.IN_PROGRESS
            }
            val urgentAnchor = com.praxis.orbit.ingestion.OrbitNotificationListenerService.getTopUrgentAnchorOrNull()
            val expiringDoc = com.praxis.orbit.vault.ConfidentialVaultService.findExpiringDocuments(context, withinDays = 30L).firstOrNull()
            val notifOk = com.praxis.orbit.ingestion.OrbitNotificationListenerService.isNotificationAccessEnabled(context)
            val (line, actionLabel) = when {
                urgentAnchor != null -> urgentAnchor to "View today"
                expiringDoc != null -> {
                    val whenStr = if (expiringDoc.daysRemaining <= 0) "due/expired" else "in ${expiringDoc.daysRemaining}d"
                    "${expiringDoc.title} expires $whenStr." to "Open vault"
                }
                upcoming.isNotEmpty() -> {
                    val first = upcoming.first()
                    val doneBit = if (doneCount > 0) "$doneCount done · " else ""
                    "$doneBit${upcoming.size} left today · next ${first.startLabel} ${first.title}" to "View day"
                }
                docs > 0 ->
                    "$docs private doc(s) ready · ${vaultStats.formattedSizeLabel} index" to "Open vault"
                !notifOk ->
                    "Connect Gallery, PDFs & alerts once — zero copies." to "Connect phone"
                doneCount > 0 -> "$doneCount done today · rest of your day is clear." to "View day"
                else -> "Zero copies. 100% on this phone." to "Open vault"
            }
            LaunchSnapshot(
                turns = turns,
                docCount = docs,
                anchorLine = line,
                anchorAction = actionLabel,
                latestDoc = latest
            )
        }
        vaultDocCount = snap.docCount
        lastUploadedVaultDoc = snap.latestDoc
        val restoredTurns = snap.turns
        val anchorLine = snap.anchorLine
        val anchorAction = snap.anchorAction
        if (restoredTurns.isNotEmpty() && historyPairs.isEmpty()) {
            restoredTurns.forEach { t ->
                conversationTurns.add("${t.speaker}: ${t.text}")
                historyPairs.add(t.speaker to t.text)
            }
            val lastOrbit = restoredTurns.lastOrNull { it.speaker.equals("Orbit", ignoreCase = true) }?.text
            val lastUser = restoredTurns.lastOrNull { it.speaker.equals("User", ignoreCase = true) }?.text
            orbState = orbState.copy(
                dayAnchorLine = anchorLine,
                dayAnchorActionLabel = anchorAction,
                recentTurns = historyPairs.toList(),
                userEcho = lastUser ?: orbState.userEcho,
                whisper = lastOrbit ?: orbState.whisper
            )
        } else {
            orbState = orbState.copy(dayAnchorLine = anchorLine, dayAnchorActionLabel = anchorAction)
        }
    }

    val contextPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            orbState = orbState.copy(whisper = "Connected — go ahead and ask me again.")
        }
    }

    val calendarPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val readGranted = grants[Manifest.permission.READ_CALENDAR] == true
        if (readGranted) {
            orbState = orbState.copy(whisper = "Calendar connected. Ask me about your day anytime.")
        }
    }

    val contactsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            orbState = orbState.copy(whisper = "Contacts connected. Ask me to call or check anyone anytime.")
        }
    }

    fun hasCalendarReadPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun hasContactsReadPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun formatMins(totalMins: Int): String {
        val norm = ((totalMins % 1440) + 1440) % 1440
        val time = LocalTime.of(norm / 60, norm % 60)
        return time.format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))
    }

    fun appendHistory(role: String, text: String) {
        val cleanedText = text.trim()
        conversationTurns.add("$role: $cleanedText")
        while (conversationTurns.size > 12) {
            conversationTurns.removeAt(0)
        }
        historyPairs.add(role to cleanedText)
        while (historyPairs.size > 12) {
            historyPairs.removeAt(0)
        }
        orbState = orbState.copy(recentTurns = historyPairs.toList())
        memoryLedger.recordTurn(role, cleanedText)
    }

    fun showVaultIngestResult(result: com.praxis.orbit.vault.VaultIngestResult) {
        val hlSummary = result.highlights.take(4).joinToString(" · ") { "${it.first}: ${it.second}" }
        val reply = result.autoExplanation.ifBlank {
            if (hlSummary.isNotBlank()) {
                "Saved \"${result.title}\" locally as ${result.category}. Key details: $hlSummary."
            } else {
                "Saved \"${result.title}\" locally in your encrypted vault (${result.extractedCharCount} characters indexed)."
            }
        }
        lastUploadedVaultDoc = com.praxis.orbit.vault.VaultSearchHit(
            entityId = result.entityId,
            title = result.title,
            category = result.category,
            snippet = result.summary.take(220),
            highlights = result.highlights,
            score = 1.0,
            sourceUri = result.sourceUri,
            mimeType = result.mimeType,
            fullText = result.summary
        )
        appendHistory("User", "Added: ${result.title}")
        appendHistory("Orbit", reply)
        // Sync immediately into Gemma 4's live KV-cache so follow-ups like "what is it?" know instantly!
        onNoteFastPath("Added ${result.category}: ${result.title}", reply)
        val pill = if (!result.sourceUri.isNullOrBlank()) {
            EphemeralPill.DeviceAction(
                id = "vault-open|${result.sourceUri}|${result.mimeType}",
                badge = result.category.uppercase(Locale.ROOT).take(14),
                title = result.title,
                subtitle = hlSummary.ifBlank { result.summary.take(90) },
                actionLabel = "Open",
                confirmed = false
            )
        } else {
            EphemeralPill.NoteRecall(
                id = result.entityId,
                title = result.title,
                snippet = hlSummary.ifBlank { result.summary.take(90) },
                confirmed = true
            )
        }
        orbState = orbState.copy(
            whisper = reply,
            userEcho = "Added: ${result.title}",
            ephemeralPills = listOf(pill)
        )
        scope.launch {
            vaultDocCount = com.praxis.orbit.vault.ConfidentialVaultService.getVaultCount(context)
        }
    }

    val pdfPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val res = com.praxis.orbit.vault.ConfidentialVaultService.ingestSharedUri(context, uri, "application/pdf")
                if (res != null) {
                    showVaultIngestResult(res)
                } else {
                    orbState = orbState.copy(whisper = "Couldn't read text from that PDF — try a clearer copy or screenshot.")
                }
            }
        }
    }

    val cameraSnapLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicturePreview()
    ) { bitmap ->
        if (bitmap != null) {
            scope.launch {
                val uri = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching {
                        val snapFile = File(context.cacheDir, "orbit_snap_${System.currentTimeMillis()}.jpg")
                        snapFile.outputStream().use { out ->
                            bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, out)
                        }
                        android.net.Uri.fromFile(snapFile)
                    }.getOrNull()
                }
                if (uri != null) {
                    val res = com.praxis.orbit.vault.ConfidentialVaultService.ingestSharedUri(context, uri, "image/jpeg")
                    if (res != null) {
                        val item = VisualMatchCardItem(
                            entityId = res.entityId,
                            displayTitle = res.title,
                            subtitle = res.category,
                            sourceUri = res.sourceUri,
                            mimeType = res.mimeType,
                            fullText = res.summary,
                            highlights = res.highlights,
                            category = res.category
                        )
                        lastUploadedVaultDoc = item.toVaultSearchHit()
                        orbState = orbState.copy(
                            whisper = "",
                            ephemeralPills = listOf(
                                EphemeralPill.VisualMatches(
                                    id = "snap-${System.currentTimeMillis()}",
                                    caption = res.title,
                                    items = listOf(item)
                                )
                            )
                        )
                    } else {
                        orbState = orbState.copy(whisper = "Couldn't read text from that photo.")
                    }
                }
            }
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val res = com.praxis.orbit.vault.ConfidentialVaultService.ingestSharedUri(context, uri, "image/*")
                if (res != null) {
                    showVaultIngestResult(res)
                } else {
                    orbState = orbState.copy(whisper = "No readable text found in that image.")
                }
            }
        }
    }

    LaunchedEffect(incomingVaultResult) {
        if (incomingVaultResult != null) {
            showVaultIngestResult(incomingVaultResult)
            onVaultResultConsumed()
        }
    }

    LaunchedEffect(incomingSharedText) {
        if (!incomingSharedText.isNullOrBlank()) {
            piiInitialDraft = incomingSharedText
            activeSheet = QuietSheetKind.PII_SHIELD
            onSharedTextConsumed()
        }
    }

    fun buildGroundedCalendarContext(currentQuery: String = ""): String {
        val ledgerBlock = memoryLedger.formatCompactContextBlock()
        val contactsBlock = if (currentQuery.isNotBlank()) {
            com.praxis.orbit.call.OrbitCallController.findContactsBlock(context, currentQuery)
        } else ""
        val activeDoc = lastUploadedVaultDoc
        val vaultDigest = kotlinx.coroutines.runBlocking {
            runCatching {
                com.praxis.orbit.vault.ConfidentialVaultService.buildRecentVaultDigest(context, limit = 3)
            }.getOrDefault("")
        }
        val brainDossier = kotlinx.coroutines.runBlocking {
            runCatching {
                val brainDao = com.praxis.orbit.data.TaskDatabase.getInstance(context).brainDao()
                com.praxis.orbit.companion.LifeDossierBuilder(brainDao).build(
                    userName = appState.userName,
                    currentQuery = currentQuery,
                    maxDossierTokens = 260
                ).formattedBlock
            }.getOrDefault("")
        }
        return buildString {
            appendLine(persona.toCompactPromptDirective())
            if (activeDoc != null) {
                val hl = activeDoc.highlights.take(4).joinToString(" · ") { "${it.first}: ${it.second}" }
                appendLine("Active Document: ${activeDoc.title} (${activeDoc.category})${if (hl.isNotBlank()) " [$hl]" else ""} — ${activeDoc.fullText.take(360)}")
            }
            if (vaultDigest.isNotBlank()) {
                appendLine("Recent Vault Docs:")
                appendLine(vaultDigest)
            }
            val kbSubGraph = runCatching {
                com.praxis.orbit.memory.KbV2Engine.shared(context).compileSubGraph(currentQuery)
            }.getOrDefault("")
            com.praxis.orbit.telemetry.OrbitEvalLogger.log(
                context,
                if (kbSubGraph.isNotBlank()) {
                    "KB_V2 | chars=${kbSubGraph.length} | snippet=\"${kbSubGraph.replace("\n", " ").take(140)}\""
                } else {
                    "KB_V2 | chars=0 | query=\"${currentQuery.take(80)}\""
                }
            )
            if (kbSubGraph.isNotBlank()) {
                appendLine(kbSubGraph)
            }
            if (brainDossier.isNotBlank()) {
                appendLine(brainDossier)
            }
            if (contactsBlock.isNotBlank()) {
                appendLine(contactsBlock)
            }
            if (ledgerBlock.isNotBlank()) {
                appendLine(ledgerBlock)
            }
            val photoHits = runCatching {
                val allPhotos = com.praxis.orbit.vault.PhotoMemoryEngine.loadIndex(context)
                com.praxis.orbit.vault.PhotoMemoryEngine.searchRecords(allPhotos, currentQuery, limit = 3)
            }.getOrDefault(emptyList())
            if (photoHits.isNotEmpty()) {
                appendLine("Matching Gallery Photos: " + photoHits.joinToString("; ") { hit ->
                    val place = hit.placeName?.takeIf { it.isNotBlank() }?.let { " @ $it" }.orEmpty()
                    val snippet = hit.ocrSnippet.replace(Regex("""\s+"""), " ").trim().take(60)
                    "${hit.displayName}$place${if (snippet.isNotBlank()) " ($snippet)" else ""}"
                })
            }
            if (hasCalendarReadPermission()) {
                val today = com.praxis.orbit.retrieval.PartialAsrPrefetcher.getTodayEventsCached(context)
                val tomorrow = com.praxis.orbit.retrieval.PartialAsrPrefetcher.getTomorrowEventsCached(context)
                appendLine(
                    if (today.isEmpty()) "Today's Calendar: No events."
                    else "Today's Calendar: " + today.joinToString("; ") { "${it.startTimeLabel} ${it.title}" }
                )
                appendLine(
                    if (tomorrow.isEmpty()) "Tomorrow's Calendar: No events."
                    else "Tomorrow's Calendar: " + tomorrow.joinToString("; ") { "${it.startTimeLabel} ${it.title}" }
                )
            }
        }.trim()
    }

    var lastInputWasVoice by remember { mutableStateOf(false) }

    fun maybeSpeak(reply: String) {
        if (lastInputWasVoice && reply.isNotBlank()) {
            onSpeakReply(reply)
        }
    }

    fun handleUserTurn(
        raw: String,
        fromVoice: Boolean = false,
        rawAlternatives: List<String> = emptyList(),
        asrConfidence: Float? = null
    ) {
        lastInputWasVoice = fromVoice
        val correctionStartNs = System.nanoTime()
        val hasVisualMatches = orbState.ephemeralPills.any { it is EphemeralPill.VisualMatches }
        val allBeams = if (fromVoice) {
            (rawAlternatives + listOf(raw)).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        } else {
            emptyList()
        }
        val preClean = if (fromVoice) {
            com.praxis.orbit.voice.VoiceTranscriptNormalizer.normalizeFromBeams(allBeams, hasVisualMatches).trim()
        } else {
            raw.trim()
        }
        val normalizedAlts = if (fromVoice) {
            allBeams.map { com.praxis.orbit.voice.VoiceTranscriptNormalizer.normalize(it, hasVisualMatches).trim() }
                .filter { it.isNotEmpty() }
                .distinct()
        } else {
            emptyList()
        }
        val contactFix = com.praxis.orbit.execution.InnerCircleContactCorrector.correctTranscript(
            context = context,
            transcript = preClean,
            alternatives = normalizedAlts
        )
        val cleaned = contactFix.correctedText
        if (fromVoice) {
            com.praxis.orbit.telemetry.OrbitEvalLogger.logSpeechResult(
                context, "ORB", correctionStartNs, raw, cleaned
            )
        }
        if (cleaned.isBlank()) return
        if (fromVoice && !cleaned.equals(raw.trim(), ignoreCase = true)) {
            com.praxis.orbit.telemetry.OrbitEvalLogger.log(
                context,
                "VOICE_FIX | surface=ORB | raw=\"${raw.trim()}\" | beams=${allBeams.size} | fixed=\"$cleaned\""
            )
        }
        contactFix.resolvedContacts.firstOrNull()?.let { lastResolvedContact = it }

        val startNs = System.nanoTime()
        persona = persona.observeTurn(cleaned)
        appendHistory("User", cleaned)
        fun recordFastPath(reply: String) {
            appendHistory("Orbit", reply)
            onNoteFastPath(cleaned, reply)
        }

        val lower = cleaned.lowercase()
        if ((lower.contains("call") || lower.contains("contact") || lower.contains("friend") || lower.contains("whatsapp") || lower.contains("text ") || lower.contains("message ")) &&
            !hasContactsReadPermission()
        ) {
            contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
        }
        val mood = when {
            lower.contains("exhausted") || lower.contains("bad day") || lower.contains("drained") -> OrbMood.WARM
            lower.contains("procrastinat") || lower.contains("push me") -> OrbMood.FIRE
            else -> OrbMood.CALM
        }

        // Instant active-document recall for "could you elaborate" / "that same image" / "when was this downloaded?" / "explain this"
        // (Zero 30s Gemma rotation freeze, zero "which document?" amnesia!)
        val activeDoc = lastUploadedVaultDoc
        val asksAboutActiveDoc = activeDoc != null && isFollowUpAboutActiveDocument(cleaned)
        if (asksAboutActiveDoc) {
            val asksMeta = Regex("""\b(?:when|download(?:ed)?|date|time|folder|where|source|came\s+from|saved)\b""", RegexOption.IGNORE_CASE)
                .containsMatchIn(cleaned)
            val metaLine = if (asksMeta) readSourceMediaMeta(context, activeDoc.sourceUri) else null
            val readableSnippet = activeDoc.fullText
                .replace(Regex("""\s+"""), " ")
                .trim()
                .take(260)
            val reply = when {
                asksMeta && metaLine != null -> "${activeDoc.displayTitle} — $metaLine."
                asksMeta -> "${activeDoc.displayTitle} (${activeDoc.category}) is indexed locally — tap to open the original."
                readableSnippet.isNotBlank() -> "${activeDoc.displayTitle}: $readableSnippet"
                else -> "Here's ${activeDoc.displayTitle} — tap the preview to open the original."
            }
            recordFastPath(reply)
            maybeSpeak(reply)
            val stripPill = EphemeralPill.VisualMatches(
                id = "active-doc-${System.currentTimeMillis()}",
                caption = activeDoc.displayTitle,
                items = listOf(
                    VisualMatchCardItem(
                        entityId = activeDoc.entityId,
                        displayTitle = activeDoc.displayTitle,
                        subtitle = metaLine?.take(22) ?: activeDoc.category,
                        sourceUri = activeDoc.sourceUri,
                        mimeType = activeDoc.mimeType,
                        fullText = activeDoc.fullText,
                        highlights = activeDoc.highlights,
                        category = activeDoc.category
                    )
                )
            )
            orbState = orbState.copy(
                whisper = reply,
                userEcho = cleaned,
                mood = mood,
                isListening = false,
                ephemeralPills = listOf(stripPill)
            )
            val followMs = (System.nanoTime() - startNs) / 1_000_000L
            com.praxis.orbit.telemetry.OrbitEvalLogger.log(
                context,
                "TURN | latency=${followMs}ms | route=ActiveDocFollowUp | input=\"$cleaned\" | reply=\"$reply\""
            )
            return
        }

        // Instant helpful response when the user rejects the just-shown VisualMatches strip
        // (avoids 30s+ Gemma rotation freeze to clarify "none of them match")
        if (hasVisualMatches && com.praxis.orbit.voice.VoiceTranscriptNormalizer.isVisualMatchRejection(cleaned)) {
            val reply = "Got it — those weren't the right ones. Tell me a word on the image, the rough month, or swipe up for Photos."
            recordFastPath(reply)
            maybeSpeak(reply)
            orbState = orbState.copy(
                whisper = reply,
                userEcho = cleaned,
                mood = OrbMood.CALM,
                isListening = false,
                ephemeralPills = emptyList()
            )
            val rejectMs = (System.nanoTime() - startNs) / 1_000_000L
            com.praxis.orbit.telemetry.OrbitEvalLogger.log(
                context,
                "TURN | latency=${rejectMs}ms | route=VisualMatchReject | input=\"$cleaned\" | reply=\"$reply\""
            )
            return
        }

        val routeDecision = com.praxis.orbit.intelligence.UnifiedTurnRouter.route(
            context = context,
            rawInput = preClean,
            rawAlternatives = normalizedAlts,
            asrConfidence = if (fromVoice) asrConfidence else null,
            lastResolvedContact = lastResolvedContact,
            ledger = memoryLedger,
            userName = appState.userName,
            launchImmediately = true,
            hasVisualMatchesContext = hasVisualMatches
        )
        val gerContextBlock = (routeDecision as? com.praxis.orbit.intelligence.UnifiedRouteDecision.NeedsDeepBrain)
            ?.gerAssessment
            ?.buildGerContextBlock()
            .orEmpty()
        if (routeDecision is com.praxis.orbit.intelligence.UnifiedRouteDecision.InstantPhoneAction) {
            val dispatched = routeDecision.outcome
            dispatched.resolvedContact?.let { lastResolvedContact = it }
            pendingDeviceActionInput = cleaned
            recordFastPath(dispatched.spokenReply)
            maybeSpeak(dispatched.spokenReply)
            orbState = orbState.copy(
                whisper = dispatched.spokenReply,
                userEcho = cleaned,
                mood = mood,
                isListening = false,
                ephemeralPills = listOfNotNull(dispatched.pill)
            )
            val actionLatencyMs = (System.nanoTime() - startNs) / 1_000_000L
            com.praxis.orbit.telemetry.OrbitEvalLogger.log(
                context,
                "TURN | latency=${actionLatencyMs}ms | route=UnifiedAction | input=\"$cleaned\" | reply=\"${dispatched.spokenReply}\""
            )
            com.praxis.orbit.performance.OrbitTelemetryLogger.logTurn(
                context = context,
                telemetry = com.praxis.orbit.performance.OrbitTurnTelemetry(
                    sessionId = "living_orb",
                    turnId = "orb_${System.currentTimeMillis()}",
                    inputMode = if (fromVoice) "ORB_VOICE" else "ORB_TEXT",
                    modelName = "UnifiedTurnRouter",
                    inferenceMs = actionLatencyMs,
                    intent = "UNIFIED_PHONE_ACTION",
                    actionType = dispatched.pill?.let { it::class.simpleName },
                    executionResult = "OK"
                )
            )
            return
        }

        if (routeDecision is com.praxis.orbit.intelligence.UnifiedRouteDecision.InstantPhoneContext) {
            val ctxOutcome = routeDecision.outcome
            ctxOutcome.missingPermission?.let { perm ->
                contextPermissionLauncher.launch(perm)
            }
            (ctxOutcome.pill as? EphemeralPill.VisualMatches)?.items?.firstOrNull()?.let { top ->
                lastUploadedVaultDoc = top.toVaultSearchHit()
            }
            recordFastPath(ctxOutcome.spokenReply)
            maybeSpeak(ctxOutcome.spokenReply)
            val morphPill = if (ctxOutcome.kind == com.praxis.orbit.retrieval.PhoneQueryKind.SCHEDULE_LOOKUP) {
                val offset = if (cleaned.contains("tomorrow", ignoreCase = true)) 1L else 0L
                val plans = memoryLedger.getCommitments()
                    .filterNot { com.praxis.orbit.memory.PersonalMemoryLedger.isJunkCommitmentDetail(it.detail) }
                val entries = com.praxis.orbit.retrieval.ScheduleTemporalEngine.buildTemporalEntries(
                    events = emptyList(),
                    commitments = plans,
                    dayOffset = offset
                )
                if (entries.isNotEmpty()) buildClockTimelinePill(entries) else ctxOutcome.pill
            } else {
                ctxOutcome.pill
            }
            orbState = orbState.copy(
                whisper = if (morphPill is EphemeralPill.VisualMatches || morphPill is EphemeralPill.ClockTimeline) "" else ctxOutcome.spokenReply,
                userEcho = cleaned,
                mood = mood,
                isListening = false,
                ephemeralPills = listOfNotNull(morphPill)
            )
            val ctxLatencyMs = (System.nanoTime() - startNs) / 1_000_000L
            com.praxis.orbit.telemetry.OrbitEvalLogger.log(
                context,
                "TURN | latency=${ctxLatencyMs}ms | route=UnifiedContext_${ctxOutcome.kind} | input=\"$cleaned\" | reply=\"${ctxOutcome.spokenReply}\""
            )
            com.praxis.orbit.performance.OrbitTelemetryLogger.logTurn(
                context = context,
                telemetry = com.praxis.orbit.performance.OrbitTurnTelemetry(
                    sessionId = "living_orb",
                    turnId = "orb_${System.currentTimeMillis()}",
                    inputMode = if (fromVoice) "ORB_VOICE" else "ORB_TEXT",
                    modelName = "PhoneContextQueryEngine",
                    inferenceMs = ctxLatencyMs,
                    intent = "UNIFIED_CONTEXT_${ctxOutcome.kind.name}",
                    actionType = ctxOutcome.pill?.let { it::class.simpleName },
                    executionResult = "OK"
                )
            )
            return
        }

        val reflex = ReflexRouter.route(cleaned)
        var launchedAsyncSlm = false
        when (reflex) {
            is ReflexResult.Greeting -> {
                recordFastPath(reflex.reply)
                maybeSpeak(reflex.reply)
                orbState = orbState.copy(
                    whisper = reflex.reply,
                    userEcho = cleaned,
                    mood = mood,
                    isListening = false,
                    ephemeralPills = emptyList()
                )
            }

            is ReflexResult.ScheduleQuery -> {
                if (!hasCalendarReadPermission()) {
                    calendarPermissionLauncher.launch(
                        arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
                    )
                    orbState = orbState.copy(
                        whisper = "Allow calendar access so I can read your real schedule.",
                        userEcho = cleaned,
                        mood = OrbMood.CALM,
                        isListening = false,
                        ephemeralPills = emptyList()
                    )
                    return
                }
                val targetDate = if (reflex.targetDateLabel == "tomorrow") LocalDate.now().plusDays(1) else LocalDate.now()
                val events = NativeScheduleReader.readEventsForDate(context, targetDate)
                val savedPlans = memoryLedger.getCommitments().take(4)
                val greetingPrefix = if (reflex.includesGreeting) "Hey, I'm good! " else ""
                val reply = when {
                    events.isEmpty() && savedPlans.isEmpty() ->
                        "${greetingPrefix}Your schedule for ${reflex.targetDateLabel} is wide open. Want to block focus time or set an alarm?"
                    events.isEmpty() && savedPlans.isNotEmpty() -> {
                        val summary = savedPlans.joinToString(", ") {
                            val t = if (it.timeLabel.isNotBlank()) "${it.timeLabel} " else ""
                            "$t${it.detail}"
                        }
                        "${greetingPrefix}Here's what you've told me so far: $summary. Anything else you want to add or tweak?"
                    }
                    else -> {
                        val extra = if (savedPlans.isNotEmpty()) " plus ${savedPlans.size} saved reminder${if (savedPlans.size > 1) "s" else ""}" else ""
                        "${greetingPrefix}You have ${events.size} calendar event${if (events.size > 1) "s" else ""}$extra ${reflex.targetDateLabel}."
                    }
                }
                val calPills = events.take(3).mapIndexed { idx, ev ->
                    EphemeralPill.CalendarEvent(
                        id = "cal-$idx",
                        title = ev.title,
                        timeLabel = ev.startTimeLabel,
                        subtitle = if (ev.endTimeLabel.isNotBlank()) "Until ${ev.endTimeLabel}" else "All day",
                        confirmed = true
                    )
                }
                val planPills = savedPlans.take(3 - calPills.size).mapIndexed { idx, plan ->
                    EphemeralPill.CalendarEvent(
                        id = "plan-$idx",
                        title = plan.detail,
                        timeLabel = plan.timeLabel.ifBlank { plan.kind },
                        subtitle = plan.kind,
                        confirmed = true
                    )
                }
                val pills = calPills + planPills
                recordFastPath(reply)
                maybeSpeak(reply)
                orbState = orbState.copy(
                    whisper = reply,
                    userEcho = cleaned,
                    mood = OrbMood.CALM,
                    isListening = false,
                    ephemeralPills = pills
                )
            }

            is ReflexResult.TimeRevision -> {
                val parts = reflex.newTime24h.split(":")
                val h = parts.getOrNull(0)?.toIntOrNull() ?: 6
                val m = parts.getOrNull(1)?.toIntOrNull() ?: 0
                pendingAlarmMins = h * 60 + m
                val label = formatMins(pendingAlarmMins)
                val reply = "Shifted to $label — lock it in?"
                recordFastPath(reply)
                orbState = orbState.copy(
                    whisper = reply,
                    userEcho = cleaned,
                    mood = OrbMood.CALM,
                    isListening = false,
                    ephemeralPills = listOf(
                        EphemeralPill.Alarm(
                            id = "alarm-rev",
                            timeLabel = label,
                            label = "Updated Alarm"
                        )
                    )
                )
            }

            is ReflexResult.NoteQuery -> {
                val matches = notesOrchestrator.findMatchingNotes(reflex.queryTopic)
                if (matches.isEmpty()) {
                    val reply = "I couldn't find a note about \"${reflex.queryTopic}\" yet. Want me to save one right now?"
                    recordFastPath(reply)
                    orbState = orbState.copy(
                        whisper = reply,
                        userEcho = cleaned,
                        mood = OrbMood.CALM,
                        isListening = false,
                        ephemeralPills = emptyList()
                    )
                } else {
                    val top = matches.first()
                    val reply = "Are you referring to this note?"
                    recordFastPath(reply)
                    orbState = orbState.copy(
                        whisper = reply,
                        userEcho = cleaned,
                        mood = OrbMood.CALM,
                        isListening = false,
                        ephemeralPills = listOf(
                            EphemeralPill.NoteRecall(
                                id = top.id,
                                title = top.title,
                                snippet = top.body.take(80)
                            )
                        )
                    )
                }
            }

            is ReflexResult.FastAction -> {
                val firstTask = reflex.response.tasks.firstOrNull()
                if (lower.contains("alarm") || lower.contains("wake")) {
                    val t = firstTask?.startTime ?: "06:30"
                    val parts = t.split(":")
                    pendingAlarmMins = (parts.getOrNull(0)?.toIntOrNull() ?: 6) * 60 + (parts.getOrNull(1)?.toIntOrNull() ?: 30)
                    val formattedTime = formatMins(pendingAlarmMins)
                    val title = firstTask?.title ?: "Alarm"
                    memoryLedger.recordCommitment("Alarm", formattedTime, title)
                    val reply = "Got $formattedTime lined up for your alarm — tap Set, or tell me if you want a reminder attached to it too."
                    recordFastPath(reply)
                    maybeSpeak(reply)
                    orbState = orbState.copy(
                        whisper = reply,
                        userEcho = cleaned,
                        mood = OrbMood.CALM,
                        isListening = false,
                        ephemeralPills = listOf(
                            EphemeralPill.Alarm(
                                id = "alarm-fast",
                                timeLabel = formattedTime,
                                label = title
                            )
                        )
                    )
                } else {
                    pendingCalendarDate = if (lower.contains("tomorrow")) LocalDate.now().plusDays(1) else LocalDate.now()
                    val t = firstTask?.startTime
                    pendingCalendarTime = t?.split(":")?.let { p ->
                        val hh = p.getOrNull(0)?.toIntOrNull()
                        val mm = p.getOrNull(1)?.toIntOrNull() ?: 0
                        if (hh != null && hh in 0..23) LocalTime.of(hh, mm.coerceIn(0, 59)) else null
                    } ?: LocalTime.of(18, 0)
                    val targetTime = pendingCalendarTime ?: LocalTime.of(18, 0)
                    val formattedTime = targetTime.format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))
                    val title = firstTask?.title ?: cleaned.take(40)
                    val matchedContact = com.praxis.orbit.call.OrbitCallController
                        .findMatchingContactList(context, cleaned)
                        .firstOrNull()
                    val ringExplicitly = com.praxis.orbit.call.OrbitCallScheduler.shouldRingExplicitly(title, cleaned)
                    memoryLedger.recordCommitment("Reminder", formattedTime, title)
                    com.praxis.orbit.call.OrbitCallScheduler.scheduleReminderCall(
                        context = context,
                        title = title,
                        hour = targetTime.hour,
                        minute = targetTime.minute,
                        contactName = matchedContact?.displayName,
                        contactNumber = matchedContact?.phoneNumber,
                        ringExplicitly = ringExplicitly
                    )
                    val deliveryPhrase = if (ringExplicitly) {
                        "I'll call you then"
                    } else {
                        "I'll ping you quietly then with Done, Call Me, and Snooze"
                    }
                    val reply = when {
                        matchedContact != null ->
                            "Locked in \"$title\" for $formattedTime — $deliveryPhrase for ${matchedContact.displayName}."
                        lower.contains("call") && (lower.contains("friend") || lower.contains("someone")) ->
                            "I've got $formattedTime lined up and $deliveryPhrase — may I know their name so I can match them in your contacts?"
                        lower.contains("grocer") || lower.contains("dinner") ->
                            "Got $formattedTime down for groceries and $deliveryPhrase — anything specific you're picking up for dinner?"
                        else ->
                            "Locked in \"$title\" at $formattedTime and $deliveryPhrase. Tap Add if you also want it on Google Calendar."
                    }
                    recordFastPath(reply)
                    maybeSpeak(reply)
                    orbState = orbState.copy(
                        whisper = reply,
                        userEcho = cleaned,
                        mood = OrbMood.CALM,
                        isListening = false,
                        ephemeralPills = listOf(
                            EphemeralPill.CalendarEvent(
                                id = "cal-fast",
                                title = title,
                                timeLabel = formattedTime
                            )
                        )
                    )
                }
            }

            ReflexResult.OpenConversation -> {
                if (lower.startsWith("note:") || lower.startsWith("note ")) {
                    val body = cleaned.removePrefix("note:").removePrefix("Note:").removePrefix("note ").trim()
                    val saved = notesOrchestrator.saveNote(title = body.take(32), body = body)
                    val reply = "Saved cleanly. Tap Open to push it to your phone's Notes app."
                    recordFastPath(reply)
                    orbState = orbState.copy(
                        whisper = reply,
                        userEcho = cleaned,
                        mood = OrbMood.CALM,
                        isListening = false,
                        ephemeralPills = listOf(
                            EphemeralPill.NoteRecall(id = saved.id, title = saved.title, snippet = saved.body)
                        )
                    )
                } else {
                    val kbDirectReply = runCatching {
                        com.praxis.orbit.memory.KbV2Engine.shared(context).answerDirectly(cleaned)
                    }.getOrNull()
                    if (kbDirectReply != null) {
                        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                        com.praxis.orbit.telemetry.OrbitEvalLogger.log(
                            context,
                            "KB_V2_FASTPATH | latency=${elapsedMs}ms | input=\"$cleaned\" | reply=\"$kbDirectReply\""
                        )
                        recordFastPath(kbDirectReply)
                        maybeSpeak(kbDirectReply)
                        orbState = orbState.copy(
                            whisper = kbDirectReply,
                            userEcho = cleaned,
                            mood = OrbMood.CALM,
                            isListening = false,
                            ephemeralPills = emptyList()
                        )
                    } else {
                    // Real on-device SLM inference with clean rolling multi-turn history & calendar grounding
                    orbState = orbState.copy(
                        whisper = "Thinking...",
                        userEcho = cleaned,
                        mood = mood,
                        isListening = false,
                        ephemeralPills = emptyList()
                    )
                    slmJob?.cancel()
                    val historySnapshot = conversationTurns.dropLast(1).takeLast(8).joinToString("\n")
                    val timedSpecs = memoryLedger.extractTimedCommitments(cleaned)
                    timedSpecs.forEach { spec ->
                        memoryLedger.recordCommitment(spec.kind, spec.timeLabel, spec.detail)
                        if (!spec.kind.equals("Alarm", ignoreCase = true)) {
                            val matched = com.praxis.orbit.call.OrbitCallController
                                .findMatchingContactList(context, spec.detail)
                                .firstOrNull()
                            com.praxis.orbit.call.OrbitCallScheduler.scheduleReminderCall(
                                context = context,
                                title = spec.detail,
                                hour = spec.hour24,
                                minute = spec.minute,
                                contactName = matched?.displayName,
                                contactNumber = matched?.phoneNumber
                            )
                        }
                    }
                    launchedAsyncSlm = true
                    slmJob = scope.launch {
                        val memorySnapshot = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            buildString {
                                append(buildGroundedCalendarContext(cleaned))
                                if (gerContextBlock.isNotBlank()) {
                                    if (isNotBlank()) appendLine().appendLine()
                                    append(gerContextBlock)
                                }
                            }.trim()
                        }
                        val slmReply = onAskSlm(cleaned, historySnapshot, memorySnapshot, fromVoice) { partial ->
                            if (partial.isNotBlank()) {
                                orbState = orbState.copy(whisper = partial)
                            }
                        }
                        appendHistory("Orbit", slmReply)
                        val toolPills = onConsumeToolPills()
                        toolPills.filterIsInstance<EphemeralPill.VisualMatches>()
                            .firstOrNull()?.items?.firstOrNull()?.let { top ->
                                lastUploadedVaultDoc = top.toVaultSearchHit()
                            }
                        orbState = orbState.copy(
                            whisper = slmReply,
                            mood = mood,
                            ephemeralPills = if (toolPills.isNotEmpty()) toolPills else orbState.ephemeralPills
                        )
                        val slmElapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                        val gpuSnagHit = slmReply.startsWith("I hit a quick snag on the local GPU")
                        com.praxis.orbit.telemetry.OrbitEvalLogger.log(
                            context,
                            "TURN | latency=${slmElapsedMs}ms | route=SLM | mood=$mood | pills=${orbState.ephemeralPills.size} | input=\"$cleaned\" | reply=\"$slmReply\""
                        )
                        com.praxis.orbit.performance.OrbitTelemetryLogger.logTurn(
                            context = context,
                            telemetry = com.praxis.orbit.performance.OrbitTurnTelemetry(
                                sessionId = "living_orb",
                                turnId = "orb_${System.currentTimeMillis()}",
                                inputMode = if (fromVoice) "ORB_VOICE" else "ORB_TEXT",
                                modelName = "SLM",
                                inferenceMs = slmElapsedMs,
                                intent = "CONVERSATIONAL_SLM",
                                actionType = toolPills.firstOrNull()?.let { it::class.simpleName },
                                parseValid = !gpuSnagHit,
                                executionResult = if (gpuSnagHit) "GPU_SNAG_FALLBACK" else "OK",
                                errorCategory = if (gpuSnagHit) "GPU_SNAG" else null
                            )
                        )
                    }
                    }
                }
            }
        }
        if (!launchedAsyncSlm) {
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            com.praxis.orbit.telemetry.OrbitEvalLogger.log(
                context,
                "TURN | latency=${elapsedMs}ms | route=${reflex::class.simpleName} | mood=$mood | pills=${orbState.ephemeralPills.size} | input=\"$cleaned\" | reply=\"${orbState.whisper}\""
            )
            com.praxis.orbit.performance.OrbitTelemetryLogger.logTurn(
                context = context,
                telemetry = com.praxis.orbit.performance.OrbitTurnTelemetry(
                    sessionId = "living_orb",
                    turnId = "orb_${System.currentTimeMillis()}",
                    inputMode = if (fromVoice) "ORB_VOICE" else "ORB_TEXT",
                    modelName = "ReflexRouter",
                    inferenceMs = elapsedMs,
                    intent = reflex::class.simpleName ?: "Reflex",
                    executionResult = "OK"
                )
            )
        }
    }

    // Sync real Android SpeechRecognizer events + live amplitude from OrbitViewModel into LivingOrbScreen!
    LaunchedEffect(
        appState.voiceState,
        appState.partialTranscript,
        appState.inputText,
        appState.voiceStatusMessage,
        appState.voiceAmplitude
    ) {
        when (appState.voiceState) {
            VoiceRecognitionState.LISTENING -> {
                wasVoiceListening = true
                if (appState.partialTranscript.isNotBlank()) {
                    com.praxis.orbit.retrieval.PartialAsrPrefetcher.onPartialTranscript(context, appState.partialTranscript)
                }
                orbState = orbState.copy(
                    isListening = true,
                    voiceAmplitude = appState.voiceAmplitude,
                    userEcho = appState.partialTranscript,
                    whisper = if (appState.partialTranscript.isBlank()) "Listening..." else "Hearing you..."
                )
            }
            VoiceRecognitionState.PROCESSING -> {
                orbState = orbState.copy(isListening = false, voiceAmplitude = 0f, whisper = "Understanding you...")
            }
            VoiceRecognitionState.IDLE -> {
                if (wasVoiceListening) {
                    wasVoiceListening = false
                    orbState = orbState.copy(isListening = false, voiceAmplitude = 0f)
                    val spoken = appState.inputText.trim()
                    val capturedBeams = appState.lastFinalAlternatives
                    val capturedConf = appState.lastFinalConfidence
                    if (spoken.isNotBlank()) {
                        onClearVoiceInput()
                        handleUserTurn(
                            raw = spoken,
                            fromVoice = true,
                            rawAlternatives = capturedBeams,
                            asrConfidence = capturedConf
                        )
                    } else {
                        orbState = orbState.copy(whisper = "Didn't catch that — tap the orb to try again, or type below.")
                    }
                }
            }
            VoiceRecognitionState.UNAVAILABLE_OFFLINE,
            VoiceRecognitionState.PERMISSION_DENIED,
            VoiceRecognitionState.ERROR -> {
                wasVoiceListening = false
                orbState = orbState.copy(
                    isListening = false,
                    whisper = appState.voiceStatusMessage ?: "Voice unavailable offline on this phone — type below anytime."
                )
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        LivingOrbScreen(
            state = orbState,
            onTapOrb = {
                onStopSpeech()
                if (appState.voiceState == VoiceRecognitionState.LISTENING ||
                    appState.voiceState == VoiceRecognitionState.PROCESSING ||
                    orbState.isListening
                ) {
                    onStopVoiceCapture()
                } else {
                    onStartVoiceCapture()
                }
            },
            onLongPressOrb = onOpenModelSetup,
            onSendText = { handleUserTurn(it, fromVoice = false) },
            onCallOrbit = onCallOrbit,
            onOpenPlusSheet = { activeSheet = QuietSheetKind.ACTIONS },
            onOpenProofSheet = { activeSheet = QuietSheetKind.SECURITY_PROOF },
            spotlightMatches = spotlightMatches,
            onQueryChanged = { q ->
                spotlightJob?.cancel()
                val cleanQ = q.trim()
                if (cleanQ.length < 2) {
                    spotlightMatches = emptyList()
                } else {
                    spotlightJob = scope.launch {
                        val merged = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            val vaultHits = com.praxis.orbit.vault.ConfidentialVaultService
                                .instantSpotlightMatch(context, cleanQ, limit = 4)
                            val clipVec = if (cleanQ.length >= 3 && com.praxis.orbit.vault.VisualClipEngine.isReady(context.filesDir)) {
                                com.praxis.orbit.vault.VisualClipEngine.encodeText(context, cleanQ)
                            } else null
                            val memHits = com.praxis.orbit.vault.PhotoMemoryEngine
                                .searchRecords(
                                    records = com.praxis.orbit.vault.PhotoMemoryEngine.loadIndex(context),
                                    rawQuery = cleanQ,
                                    limit = 4,
                                    queryClipVecBase64 = clipVec
                                )
                                .map { r ->
                                    com.praxis.orbit.vault.VaultSearchHit(
                                        entityId = "mem-${r.mediaId}",
                                        title = r.displayName,
                                        displayTitle = r.placeName.ifBlank { r.displayName.substringBeforeLast('.').replace('_', ' ') }.take(32),
                                        category = com.praxis.orbit.vault.PhotoMemoryEngine.formatRecordSubtitle(r),
                                        snippet = r.ocrSnippet.take(120),
                                        highlights = emptyList(),
                                        score = 0.85,
                                        sourceUri = r.contentUri,
                                        mimeType = r.mimeType,
                                        fullText = r.ocrSnippet
                                    )
                                }
                            val mediaHits = if ((vaultHits.size + memHits.size) < 6) {
                                com.praxis.orbit.retrieval.PhoneMediaFinder
                                    .searchAll(context, cleanQ, limit = 8 - (vaultHits.size + memHits.size).coerceAtMost(6))
                                    .map { m ->
                                        com.praxis.orbit.vault.VaultSearchHit(
                                            entityId = "fs-${m.kind.name}-${m.id}",
                                            title = m.displayName,
                                            displayTitle = m.displayName.substringBeforeLast('.').replace('_', ' ').take(34),
                                            category = when (m.kind) {
                                                com.praxis.orbit.retrieval.PhoneMediaKind.AUDIO -> "Audio"
                                                com.praxis.orbit.retrieval.PhoneMediaKind.VIDEO -> "Video"
                                                com.praxis.orbit.retrieval.PhoneMediaKind.FILE -> m.displayName.substringAfterLast('.', "Doc").uppercase(Locale.ROOT)
                                                com.praxis.orbit.retrieval.PhoneMediaKind.PHOTO -> m.folderName.ifBlank { "Photo" }
                                            },
                                            snippet = m.folderName,
                                            highlights = emptyList(),
                                            score = 0.65,
                                            sourceUri = m.contentUri.toString(),
                                            mimeType = m.mimeType
                                        )
                                    }
                            } else emptyList()
                            (memHits + vaultHits + mediaHits).distinctBy { it.sourceUri ?: it.entityId }.take(8)
                        }
                        spotlightMatches = merged
                    }
                }
            },
            onOpenSpotlightDoc = { hit ->
                spotlightMatches = emptyList()
                if (!hit.sourceUri.isNullOrBlank()) {
                    val uri = android.net.Uri.parse(hit.sourceUri)
                    val res = com.praxis.orbit.execution.ExternalAppHandoff.openContentInViewer(context, uri, hit.mimeType)
                    if (res is ActionExecutionResult.Unavailable) {
                        orbState = orbState.copy(whisper = res.reason)
                    }
                } else {
                    orbState = orbState.copy(
                        userEcho = hit.displayTitle,
                        whisper = hit.fullText.take(260)
                    )
                }
            },
            onMaskSpotlightDoc = { hit ->
                spotlightMatches = emptyList()
                val draft = com.praxis.orbit.vault.VaultSafeShareHelper.buildSafeSummary(hit)
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("Orbit Safe Copy", draft.safeText))
                orbState = orbState.copy(
                    userEcho = hit.displayTitle,
                    whisper = "Safe copy ready (${draft.maskedCount} hidden)."
                )
            },
            onOpenVisualItem = { item ->
                lastUploadedVaultDoc = item.toVaultSearchHit()
                if (!item.sourceUri.isNullOrBlank()) {
                    val uri = android.net.Uri.parse(item.sourceUri)
                    val res = com.praxis.orbit.execution.ExternalAppHandoff.openContentInViewer(context, uri, item.mimeType)
                    if (res is ActionExecutionResult.Unavailable) {
                        orbState = orbState.copy(whisper = res.reason)
                    } else {
                        // Silent open — zero "0 copies" bragging. Prepare only the real next human action on return!
                        docReturnMoment = LivingMoment(
                            id = "ret-${item.entityId}",
                            kind = LivingMomentKind.DOC_RETURN,
                            headline = item.displayTitle,
                            subtitle = "Need to do anything else with it?",
                            primaryLabel = "Send Details",
                            secondaryLabel = "Later",
                            visualItem = item
                        )
                    }
                } else {
                    orbState = orbState.copy(
                        userEcho = item.displayTitle,
                        whisper = item.fullText.take(260).ifBlank { "Saved locally in Orbit." }
                    )
                }
            },
            onMaskVisualItem = { item ->
                val hit = item.toVaultSearchHit()
                val draft = com.praxis.orbit.vault.VaultSafeShareHelper.buildSafeSummary(hit)
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("Orbit Safe Copy", draft.safeText))
                orbState = orbState.copy(
                    userEcho = item.displayTitle,
                    whisper = "Safe copy ready (${draft.maskedCount} hidden)."
                )
            },
            paWhisperLine = paWhisperLine,
            paTopLoops = paTopLoops,
            onPaPrimaryAction = { loop ->
                scope.launch {
                    when (loop.primaryActionLabel) {
                        "Open" -> {
                            val url = loop.url
                            if (!url.isNullOrBlank()) {
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                }
                                com.praxis.orbit.companion.PaOpenLoopEngine.markDone(context, loop.id)
                                orbState = orbState.copy(whisper = "Opened link from ${loop.sender.ifBlank { "chat" }}.")
                            } else {
                                com.praxis.orbit.companion.PaOpenLoopEngine.markDone(context, loop.id)
                            }
                        }
                        "Open PDF", "Open Ticket", "Copy Masked" -> {
                            val q = loop.linkedDocTitle ?: loop.title
                            val hit = com.praxis.orbit.vault.ConfidentialVaultService
                                .instantSpotlightMatch(context, q, limit = 1)
                                .firstOrNull()
                            if (loop.primaryActionLabel == "Copy Masked" && hit != null) {
                                val draft = com.praxis.orbit.vault.VaultSafeShareHelper.buildSafeSummary(hit)
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                cm?.setPrimaryClip(android.content.ClipData.newPlainText("Orbit Safe Copy", draft.safeText))
                                orbState = orbState.copy(whisper = "Safe copy ready (${draft.maskedCount} hidden).")
                            } else if (hit != null && !hit.sourceUri.isNullOrBlank()) {
                                com.praxis.orbit.execution.ExternalAppHandoff.openContentInViewer(
                                    context,
                                    android.net.Uri.parse(hit.sourceUri),
                                    hit.mimeType
                                )
                            } else {
                                orbState = orbState.copy(whisper = "Add that paper via + to link it.")
                            }
                            com.praxis.orbit.companion.PaOpenLoopEngine.markDone(context, loop.id)
                        }
                        "Ping 7pm" -> {
                            val nowTime = LocalTime.now()
                            val dayOffset = if (nowTime.hour >= 19) 1 else 0
                            memoryLedger.recordCommitment("Reminder", "7:00 PM", loop.title)
                            com.praxis.orbit.call.OrbitCallScheduler.scheduleReminderCall(
                                context = context,
                                title = loop.title,
                                hour = 19,
                                minute = 0,
                                dayOffset = dayOffset,
                                ringExplicitly = false
                            )
                            com.praxis.orbit.companion.PaOpenLoopEngine.markDone(context, loop.id)
                            orbState = orbState.copy(
                                whisper = "Quiet ping set for 7:00 PM${if (dayOffset > 0) " tomorrow" else ""}."
                            )
                        }
                        else -> {
                            com.praxis.orbit.companion.PaOpenLoopEngine.markDone(context, loop.id)
                            orbState = orbState.copy(whisper = "Marked done.")
                        }
                    }
                    localPaRefresh++
                }
            },
            onPaSkipLoop = { loop ->
                com.praxis.orbit.companion.PaOpenLoopEngine.markSkipped(context, loop.id)
                localPaRefresh++
            },
            livingMoments = livingMoments,
            onMomentPrimary = { moment ->
                when (moment.kind) {
                    LivingMomentKind.DOC_RETURN -> {
                        val item = moment.visualItem
                        if (item != null) {
                            val cleanText = com.praxis.orbit.vault.VaultSafeShareHelper.buildNaturalShareDetails(item.toVaultSearchHit())
                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, cleanText)
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            runCatching { context.startActivity(Intent.createChooser(shareIntent, "Send Details")) }
                        }
                        docReturnMoment = null
                        orbState = orbState.copy(whisper = "", ephemeralPills = emptyList())
                    }
                    LivingMomentKind.PA_LOOP -> {
                        val loop = paTopLoops.firstOrNull { it.id == moment.paLoopId }
                        if (loop != null) {
                            scope.launch {
                                when (loop.primaryActionLabel) {
                                    "Open" -> {
                                        loop.url?.takeIf { it.isNotBlank() }?.let { url ->
                                            runCatching {
                                                context.startActivity(
                                                    Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))
                                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                )
                                            }
                                        }
                                        com.praxis.orbit.companion.PaOpenLoopEngine.markDone(context, loop.id)
                                    }
                                    "Open PDF", "Open Ticket", "Copy Masked" -> {
                                        val hit = com.praxis.orbit.vault.ConfidentialVaultService
                                            .instantSpotlightMatch(context, loop.linkedDocTitle ?: loop.title, limit = 1)
                                            .firstOrNull()
                                        if (hit != null && loop.primaryActionLabel == "Copy Masked") {
                                            val cleanText = com.praxis.orbit.vault.VaultSafeShareHelper.buildNaturalShareDetails(hit)
                                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                                type = "text/plain"
                                                putExtra(Intent.EXTRA_TEXT, cleanText)
                                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            }
                                            runCatching { context.startActivity(Intent.createChooser(shareIntent, "Send Details")) }
                                        } else if (hit != null && !hit.sourceUri.isNullOrBlank()) {
                                            com.praxis.orbit.execution.ExternalAppHandoff.openContentInViewer(
                                                context, android.net.Uri.parse(hit.sourceUri), hit.mimeType
                                            )
                                        }
                                        com.praxis.orbit.companion.PaOpenLoopEngine.markDone(context, loop.id)
                                    }
                                    else -> {
                                        com.praxis.orbit.companion.PaOpenLoopEngine.markDone(context, loop.id)
                                    }
                                }
                                localPaRefresh++
                            }
                        }
                    }
                    LivingMomentKind.EXPIRING_DOC -> {
                        scope.launch {
                            val titleKey = moment.headline.substringBefore(" · ").trim()
                            val hit = com.praxis.orbit.vault.ConfidentialVaultService
                                .instantSpotlightMatch(context, titleKey, limit = 1)
                                .firstOrNull()
                            if (hit != null && !hit.sourceUri.isNullOrBlank()) {
                                com.praxis.orbit.execution.ExternalAppHandoff.openContentInViewer(
                                    context, android.net.Uri.parse(hit.sourceUri), hit.mimeType
                                )
                                docReturnMoment = LivingMoment(
                                    id = "ret-${hit.entityId}",
                                    kind = LivingMomentKind.DOC_RETURN,
                                    headline = hit.displayTitle,
                                    subtitle = "Need to do anything else with it?",
                                    primaryLabel = "Send Details",
                                    secondaryLabel = "Later",
                                    visualItem = VisualMatchCardItem(
                                        entityId = hit.entityId,
                                        displayTitle = hit.displayTitle,
                                        subtitle = hit.category,
                                        sourceUri = hit.sourceUri,
                                        mimeType = hit.mimeType,
                                        fullText = hit.fullText,
                                        highlights = hit.highlights,
                                        category = hit.category
                                    )
                                )
                            }
                        }
                    }
                    LivingMomentKind.NEXT_COMMITMENT -> {
                        val plans = memoryLedger.getCommitments()
                            .filterNot { com.praxis.orbit.memory.PersonalMemoryLedger.isJunkCommitmentDetail(it.detail) }
                        val entries = com.praxis.orbit.retrieval.ScheduleTemporalEngine.buildTemporalEntries(
                            events = emptyList(),
                            commitments = plans,
                            dayOffset = 0L
                        )
                        orbState = orbState.copy(
                            whisper = "",
                            ephemeralPills = listOf(buildClockTimelinePill(entries))
                        )
                    }
                    LivingMomentKind.FLASHBACK -> {
                        scope.launch {
                            val fb = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                com.praxis.orbit.vault.PhotoMemoryEngine.findFlashback(
                                    com.praxis.orbit.vault.PhotoMemoryEngine.loadIndex(context)
                                )
                            }
                            if (fb != null) {
                                orbState = orbState.copy(
                                    whisper = "",
                                    ephemeralPills = listOf(
                                        EphemeralPill.VisualMatches(
                                            id = "fb-${System.currentTimeMillis()}",
                                            caption = fb.title,
                                            items = fb.records.map { r ->
                                                VisualMatchCardItem(
                                                    entityId = "mem-${r.mediaId}",
                                                    displayTitle = r.placeName.ifBlank { r.displayName.substringBeforeLast('.') },
                                                    subtitle = com.praxis.orbit.vault.PhotoMemoryEngine.formatRecordSubtitle(r),
                                                    sourceUri = r.contentUri,
                                                    mimeType = r.mimeType,
                                                    fullText = r.ocrSnippet,
                                                    category = r.placeName.ifBlank { "Memory" }
                                                )
                                            }
                                        )
                                    )
                                )
                            }
                        }
                    }
                    LivingMomentKind.OTP_CLEANUP -> {
                        scope.launch {
                            val oldOtps = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                val now = System.currentTimeMillis()
                                com.praxis.orbit.vault.PhotoMemoryEngine.loadIndex(context)
                                    .filter { it.isOtpJunk && (now - it.dateTakenMs) >= 30L * 86_400_000L }
                                    .take(6)
                            }
                            if (oldOtps.isNotEmpty()) {
                                orbState = orbState.copy(
                                    whisper = "",
                                    ephemeralPills = listOf(
                                        EphemeralPill.VisualMatches(
                                            id = "otp-${System.currentTimeMillis()}",
                                            caption = "Old OTP screenshots",
                                            items = oldOtps.map { r ->
                                                VisualMatchCardItem(
                                                    entityId = "otp-${r.mediaId}",
                                                    displayTitle = "OTP screenshot",
                                                    subtitle = com.praxis.orbit.vault.PhotoMemoryEngine.formatRecordSubtitle(r),
                                                    sourceUri = r.contentUri,
                                                    mimeType = r.mimeType,
                                                    fullText = r.ocrSnippet,
                                                    category = "Screenshot"
                                                )
                                            }
                                        )
                                    )
                                )
                            }
                        }
                    }
                }
            },
            onMomentDone = { moment ->
                when (moment.kind) {
                    LivingMomentKind.DOC_RETURN -> docReturnMoment = null
                    LivingMomentKind.PA_LOOP -> moment.paLoopId?.let {
                        com.praxis.orbit.companion.PaOpenLoopEngine.markSkipped(context, it)
                    }
                    LivingMomentKind.NEXT_COMMITMENT -> memoryLedger.markCommitmentCompleted(moment.headline)
                    LivingMomentKind.EXPIRING_DOC,
                    LivingMomentKind.FLASHBACK,
                    LivingMomentKind.OTP_CLEANUP -> Unit
                }
                livingMoments = livingMoments.filterNot { it.id == moment.id }
                localPaRefresh++
            },
            onMomentScheduleSlot = { moment, slotLabel ->
                val (targetTime, dayOffset) = resolveLaterSlotTime(slotLabel, LocalTime.now())
                val formatted = targetTime.format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))
                memoryLedger.recordCommitment(
                    kind = "Reminder",
                    timeLabel = formatted,
                    detail = moment.headline,
                    dateLabel = if (dayOffset > 0) "Tomorrow" else "Today"
                )
                com.praxis.orbit.call.OrbitCallScheduler.scheduleReminderCall(
                    context = context,
                    title = moment.headline,
                    hour = targetTime.hour,
                    minute = targetTime.minute,
                    dayOffset = dayOffset,
                    ringExplicitly = false
                )
                if (moment.kind == LivingMomentKind.DOC_RETURN) docReturnMoment = null
                moment.paLoopId?.let { com.praxis.orbit.companion.PaOpenLoopEngine.markDone(context, it) }
                livingMoments = livingMoments.filterNot { it.id == moment.id }
                localPaRefresh++
                orbState = orbState.copy(whisper = "Set for $slotLabel.", ephemeralPills = emptyList())
            },
            onMomentSayTime = { moment ->
                pendingDeviceActionInput = moment.headline
                onStopSpeech()
                onStartVoiceCapture()
            },
            onSnapPhoto = {
                runCatching { cameraSnapLauncher.launch(null) }
                    .onFailure { photoPickerLauncher.launch("image/*") }
            },
            onOpenSignalsSheet = { activeSheet = QuietSheetKind.PRIVATE_SIGNALS },
            onTapDayAnchor = {
                when (orbState.dayAnchorActionLabel) {
                    "Open vault" -> activeSheet = QuietSheetKind.VAULT_DRAWER
                    "Connect phone" -> activeSheet = QuietSheetKind.PRIVATE_SIGNALS
                    else -> handleUserTurn("What's left for today?", fromVoice = false)
                }
            },
            onClearThread = {
                conversationTurns.clear()
                historyPairs.clear()
                orbState = orbState.copy(
                    recentTurns = emptyList(),
                    userEcho = "",
                    whisper = "",
                    ephemeralPills = emptyList()
                )
            },
            onTweakAlarmMinutes = { pillId, delta ->
                pendingAlarmMins += delta
                val updatedLabel = formatMins(pendingAlarmMins)
                orbState = orbState.copy(
                    ephemeralPills = orbState.ephemeralPills.map { pill ->
                        if (pill is EphemeralPill.Alarm && pill.id == pillId) {
                            pill.copy(timeLabel = updatedLabel)
                        } else pill
                    }
                )
            },
            onConfirmPill = { pill ->
                when (pill) {
                    is EphemeralPill.Alarm -> {
                        launchNativeAlarm(context, pendingAlarmMins, pill.label)
                        orbState = orbState.copy(
                            whisper = "Alarm set for ${pill.timeLabel}.",
                            ephemeralPills = orbState.ephemeralPills.map {
                                if (it is EphemeralPill.Alarm && it.id == pill.id) it.copy(confirmed = true) else it
                            }
                        )
                    }
                    is EphemeralPill.CalendarEvent -> {
                        val proposal = ProposedTaskAction(
                            index = 0,
                            task = ExtractedTask(
                                title = pill.title,
                                actionType = TaskActionType.CALENDAR_EVENT,
                                durationMinutes = 30
                            ),
                            resolvedDate = pendingCalendarDate,
                            resolvedStartTime = pendingCalendarTime,
                            conflicts = emptyList(),
                            missingFields = emptyList()
                        )
                        val result = CalendarAdapter.launchInsertEvent(context, proposal)
                        val statusMsg = when (result) {
                            is ActionExecutionResult.Launched -> result.message
                            is ActionExecutionResult.Unavailable -> result.reason
                        }
                        orbState = orbState.copy(
                            whisper = statusMsg,
                            ephemeralPills = orbState.ephemeralPills.map {
                                if (it is EphemeralPill.CalendarEvent && it.id == pill.id) it.copy(confirmed = true) else it
                            }
                        )
                    }
                    is EphemeralPill.NoteRecall -> {
                        val intent = notesOrchestrator.buildPushToNotesAppIntent(pill.title, pill.snippet)
                        runCatching { context.startActivity(Intent.createChooser(intent, "Push to Notes")) }
                        orbState = orbState.copy(
                            ephemeralPills = orbState.ephemeralPills.map {
                                if (it is EphemeralPill.NoteRecall && it.id == pill.id) it.copy(confirmed = true) else it
                            }
                        )
                    }
                    is EphemeralPill.DeviceAction -> {
                        if (pill.id == "ctx-notif-perm") {
                            com.praxis.orbit.ingestion.OrbitNotificationListenerService.openNotificationAccessSettings(context)
                        } else if (pill.id == "all-files-access") {
                            com.praxis.orbit.retrieval.PhoneMediaFinder.openAllFilesAccessSettings(context)
                        } else if (pill.id.startsWith("vault-open|")) {
                            val parts = pill.id.split("|", limit = 3)
                            val uriStr = parts.getOrNull(1).orEmpty()
                            val mime = parts.getOrNull(2).orEmpty().ifBlank { "*/*" }
                            if (uriStr.isNotBlank()) {
                                val uri = android.net.Uri.parse(uriStr)
                                val res = com.praxis.orbit.execution.ExternalAppHandoff.openContentInViewer(context, uri, mime)
                                if (res is ActionExecutionResult.Unavailable) {
                                    orbState = orbState.copy(whisper = res.reason)
                                }
                            }
                        } else if (pendingDeviceActionInput.isNotBlank()) {
                            com.praxis.orbit.execution.PhoneActionDispatcher.tryDispatch(
                                context = context,
                                utterance = pendingDeviceActionInput,
                                lastResolvedContact = lastResolvedContact,
                                launchImmediately = true
                            )
                        }
                        orbState = orbState.copy(
                            ephemeralPills = orbState.ephemeralPills.map {
                                if (it is EphemeralPill.DeviceAction && it.id == pill.id) it.copy(confirmed = true) else it
                            }
                        )
                    }
                    is EphemeralPill.VisualMatches -> {
                        pill.items.firstOrNull()?.let { first ->
                            lastUploadedVaultDoc = first.toVaultSearchHit()
                            if (!first.sourceUri.isNullOrBlank()) {
                                com.praxis.orbit.execution.ExternalAppHandoff.openContentInViewer(
                                    context,
                                    android.net.Uri.parse(first.sourceUri),
                                    first.mimeType
                                )
                            }
                        }
                    }
                    is EphemeralPill.ClockTimeline -> {
                        orbState = orbState.copy(whisper = "", ephemeralPills = emptyList())
                    }
                }
            }
        )

        QuietSheetOverlay(
            visible = activeSheet != QuietSheetKind.NONE,
            onDismiss = { activeSheet = QuietSheetKind.NONE }
        ) {
            when (activeSheet) {
                QuietSheetKind.ACTIONS -> {
                    val notifReady = remember(activeSheet) {
                        com.praxis.orbit.ingestion.OrbitNotificationListenerService.isNotificationAccessEnabled(context)
                    }
                    PrivateActionsSheetContent(
                        vaultDocCount = vaultDocCount,
                        notificationAccessEnabled = notifReady,
                        onConnectPrivateSignals = {
                            activeSheet = QuietSheetKind.PRIVATE_SIGNALS
                        },
                        onAddPdfOrDoc = {
                            activeSheet = QuietSheetKind.NONE
                            pdfPickerLauncher.launch(arrayOf("application/pdf", "text/plain"))
                        },
                        onAddPhotoOrScreenshot = {
                            activeSheet = QuietSheetKind.NONE
                            photoPickerLauncher.launch("image/*")
                        },
                        onOpenPiiShield = {
                            piiInitialDraft = ""
                            activeSheet = QuietSheetKind.PII_SHIELD
                        },
                        onStartVoiceCall = {
                            activeSheet = QuietSheetKind.NONE
                            onCallOrbit()
                        },
                        onSearchVault = {
                            activeSheet = QuietSheetKind.VAULT_DRAWER
                        }
                    )
                }
                QuietSheetKind.PII_SHIELD -> {
                    val knownContactNames = remember {
                        com.praxis.orbit.execution.InnerCircleContactCorrector.loadPhoneContactsCached(context)
                            .mapNotNull {
                                com.praxis.orbit.execution.NativeContactsReader.cleanReadableName(it.displayName)
                                    .split(Regex("""\s+""")).firstOrNull()?.takeIf { n -> n.length >= 3 }
                            }
                            .distinct()
                            .take(60)
                    }
                    PiiShieldSheetContent(
                        initialText = piiInitialDraft,
                        knownNames = knownContactNames,
                        onInsertResultToThread = { summary ->
                            appendHistory("Orbit", summary)
                        },
                        onClose = { activeSheet = QuietSheetKind.NONE }
                    )
                }
                QuietSheetKind.SECURITY_PROOF -> {
                    val audit = remember(activeSheet) {
                        com.praxis.orbit.security.NetworkEgressInterceptor.snapshotAudit()
                    }
                    val notifReady = remember(activeSheet) {
                        com.praxis.orbit.ingestion.OrbitNotificationListenerService.isNotificationAccessEnabled(context)
                    }
                    val galleryReady = remember(activeSheet) {
                        com.praxis.orbit.vault.GalleryDocumentIndexer.hasMediaPermission(context)
                    }
                    val exactReady = remember(activeSheet) {
                        com.praxis.orbit.call.OrbitCallScheduler.canScheduleExactAlarms(context)
                    }
                    SecurityProofSheetContent(
                        audit = audit,
                        vaultDocCount = vaultDocCount,
                        strictOfflineEnabled = appState.strictOfflineMode,
                        deepBrainReady = appState.liteRtTaskReady,
                        syncPct = appState.brainSyncProgressPct,
                        notificationAccessEnabled = notifReady,
                        galleryIndexReady = galleryReady,
                        exactAlarmsReady = exactReady,
                        onConnectNotifications = {
                            activeSheet = QuietSheetKind.PRIVATE_SIGNALS
                        },
                        onEnableExactAlarms = {
                            activeSheet = QuietSheetKind.PRIVATE_SIGNALS
                        },
                        onOpenSettings = {
                            activeSheet = QuietSheetKind.NONE
                            onOpenModelSetup()
                        },
                        onWipeAllData = {
                            activeSheet = QuietSheetKind.NONE
                            scope.launch {
                                com.praxis.orbit.security.VaultSecurityManager.wipeAllLocalData(context)
                                conversationTurns.clear()
                                historyPairs.clear()
                                vaultDocCount = 0
                                orbState = LivingOrbUiState(
                                    userName = appState.userName,
                                    dayAnchorLine = "Local vault wiped cleanly."
                                )
                            }
                        }
                    )
                }
                QuietSheetKind.PRIVATE_SIGNALS -> {
                    PrivateSignalsSheetContent(
                        onClose = { activeSheet = QuietSheetKind.NONE }
                    )
                }
                QuietSheetKind.VAULT_DRAWER -> {
                    VaultDrawerSheetContent(
                        onConnectSources = { activeSheet = QuietSheetKind.PRIVATE_SIGNALS },
                        onFeedback = { msg ->
                            orbState = orbState.copy(whisper = msg)
                        },
                        onClose = { activeSheet = QuietSheetKind.NONE }
                    )
                }
                QuietSheetKind.NONE -> Unit
            }
        }
    }
}

private fun launchNativeAlarm(context: Context, totalMinutes: Int, label: String) {
    val norm = ((totalMinutes % 1440) + 1440) % 1440
    val intent = Intent(android.provider.AlarmClock.ACTION_SET_ALARM).apply {
        putExtra(android.provider.AlarmClock.EXTRA_HOUR, norm / 60)
        putExtra(android.provider.AlarmClock.EXTRA_MINUTES, norm % 60)
        putExtra(android.provider.AlarmClock.EXTRA_MESSAGE, label)
        putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, false)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}

internal fun isFollowUpAboutActiveDocument(cleaned: String): Boolean {
    val trimmed = cleaned.trim()
    if (trimmed.isBlank() || trimmed.length > 110) return false
    val pattern = Regex(
        """\b(?:elaborate|read\s+more|tell\s+me\s+more|what\s+else|same\s+image|same\s+document|that\s+image|that\s+doc(?:ument)?|this\s+image|this\s+doc(?:ument)?|when\s+was\s+(?:this|it|that)\s+(?:downloaded|saved|added|taken)|where\s+is\s+(?:this|it|that)\s+(?:saved|stored)|which\s+folder|what\s+(?:is|does)\s+(?:it|this|that)\s*(?:say|mean)?|explain\s+(?:it|this|that)|decode\s+(?:it|this|that))\b""",
        RegexOption.IGNORE_CASE
    )
    return pattern.containsMatchIn(trimmed)
}

private fun VisualMatchCardItem.toVaultSearchHit(): com.praxis.orbit.vault.VaultSearchHit =
    com.praxis.orbit.vault.VaultSearchHit(
        entityId = entityId,
        title = displayTitle,
        category = category,
        snippet = fullText.take(220),
        highlights = highlights,
        score = 1.0,
        sourceUri = sourceUri,
        mimeType = mimeType,
        fullText = fullText,
        displayTitle = displayTitle
    )

private fun readSourceMediaMeta(context: Context, uriStr: String?): String? {
    if (uriStr.isNullOrBlank()) return null
    val uri = runCatching { android.net.Uri.parse(uriStr) }.getOrNull() ?: return null
    return runCatching {
        val cols = arrayOf(
            android.provider.MediaStore.MediaColumns.DATE_ADDED,
            android.provider.MediaStore.MediaColumns.DATE_MODIFIED,
            android.provider.MediaStore.MediaColumns.RELATIVE_PATH
        )
        context.contentResolver.query(uri, cols, null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            val addedSec = c.getLong(0).takeIf { it > 0L }
            val modSec = c.getLong(1).takeIf { it > 0L }
            val path = c.getString(2).orEmpty().trim('/').ifBlank { "Gallery" }
            val epochSec = addedSec ?: modSec
            val dateStr = epochSec?.let {
                java.time.Instant.ofEpochSecond(it)
                    .atZone(java.time.ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofPattern("MMM d, yyyy 'at' h:mm a", Locale.US))
            }
            if (dateStr != null) "saved $dateStr in $path" else "stored in $path"
        }
    }.getOrNull()
}

internal fun computeLaterSlotLabels(
    now: LocalTime,
    entries: List<com.praxis.orbit.retrieval.TemporalScheduleEntry>
): List<String> {
    val inOneHour = now.plusHours(1)
    val secondSlot = if (now.hour >= 20) {
        "Tomorrow 10 AM"
    } else {
        val busyHours = entries
            .filter { it.status != com.praxis.orbit.retrieval.TemporalStatus.DONE }
            .mapNotNull { com.praxis.orbit.retrieval.ScheduleTemporalEngine.parseTimeLabel(it.startLabel)?.hour }
            .toSet()
        val candidateHour = (now.hour + 3..21).firstOrNull { it !in busyHours && it != inOneHour.hour }
        if (candidateHour != null) {
            LocalTime.of(candidateHour, 0).format(DateTimeFormatter.ofPattern("h a", Locale.US))
        } else {
            "Tomorrow 10 AM"
        }
    }
    return listOf("In 1 hour", secondSlot, "Say a time")
}

internal fun resolveLaterSlotTime(slotLabel: String, now: LocalTime): Pair<LocalTime, Int> {
    val lower = slotLabel.lowercase(Locale.ROOT)
    return when {
        lower.contains("1 hour") -> {
            val t = now.plusHours(1)
            val offset = if (t.isBefore(now)) 1 else 0
            t to offset
        }
        lower.contains("tomorrow") -> LocalTime.of(10, 0) to 1
        else -> {
            val parsed = com.praxis.orbit.retrieval.ScheduleTemporalEngine.parseTimeLabel(slotLabel)
                ?: LocalTime.of(19, 0)
            val offset = if (parsed.isBefore(now)) 1 else 0
            parsed to offset
        }
    }
}

internal fun buildClockTimelinePill(
    entries: List<com.praxis.orbit.retrieval.TemporalScheduleEntry>
): EphemeralPill.ClockTimeline {
    val rows = entries.take(6).map { entry ->
        TimelineSlotItem(
            timeLabel = entry.startLabel.ifBlank { "—" },
            title = entry.title,
            isDone = entry.status == com.praxis.orbit.retrieval.TemporalStatus.DONE,
            isFreeWindow = false
        )
    }
    return EphemeralPill.ClockTimeline(
        id = "clock-${System.currentTimeMillis()}",
        caption = "Day",
        rows = rows
    )
}
