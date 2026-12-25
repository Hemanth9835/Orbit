package com.praxis.orbit.ui

import android.Manifest
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.praxis.orbit.data.TaskDatabase
import com.praxis.orbit.data.brain.BrainEntityType
import com.praxis.orbit.data.brain.BrainSensitivity
import com.praxis.orbit.data.brain.BrainSession
import com.praxis.orbit.data.brain.BrainSessionChannel
import com.praxis.orbit.data.brain.BrainSessionTurn
import com.praxis.orbit.execution.ActionExecutionResult
import com.praxis.orbit.execution.CalendarAdapter
import com.praxis.orbit.execution.ExternalAppHandoff
import com.praxis.orbit.execution.ExternalCalendarConflictReader
import com.praxis.orbit.intelligence.DateTimeResolver
import com.praxis.orbit.models.AppState
import com.praxis.orbit.models.ExtractedTask
import com.praxis.orbit.models.VoiceRecognitionState
import com.praxis.orbit.orchestrator.ProposedTaskAction
import com.praxis.orbit.perception.DocumentPerceptionManager
import com.praxis.orbit.perception.OcrPerceptionService
import com.praxis.orbit.perception.ReceiptAndDocumentParser
import com.praxis.orbit.performance.MemoryPressureMonitor
import com.praxis.orbit.personalization.MorningBriefingBuilder
import com.praxis.orbit.personalization.OrbitUserPreferences
import com.praxis.orbit.personalization.UserPreferencesStore
import com.praxis.orbit.productivity.StudyPlanRequest
import com.praxis.orbit.productivity.StudyPlannerAgent
import com.praxis.orbit.repository.BrainRepository
import com.praxis.orbit.retrieval.PhoneContactFinder
import com.praxis.orbit.retrieval.PhoneContactHit
import com.praxis.orbit.retrieval.PhoneMediaFinder
import com.praxis.orbit.retrieval.PhoneMediaHit
import com.praxis.orbit.retrieval.PhoneMediaKind
import com.praxis.orbit.security.VaultBackupService
import com.praxis.orbit.security.VaultSecurityManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.launch

// Palette aligned with docs/mockups/orbit_ui_mockup.html ("Midnight Obsidian & Electric Mint")
private val OrbitBg = Color(0xFF0B0E16)
private val OrbitSurface = Color(0xFF141925)
private val OrbitSurfaceAlt = Color(0xFF1B2232)
private val OrbitNavBg = Color(0xFF0E121C)
private val OrbitBorder = Color(0xFF252E42)
private val OrbitText = Color(0xFFF3F5F9)
private val OrbitMuted = Color(0xFF8E9BB3)
private val OrbitMint = Color(0xFF34D399)
private val OrbitMintDark = Color(0xFF04130D)
private val OrbitMintDim = Color(0x2434D399)
private val OrbitIndigo = Color(0xFF818CF8)
private val OrbitIndigoBubble = Color(0xFF565CEB)
private val OrbitIndigoDim = Color(0x26818CF8)
private val OrbitCoral = Color(0xFFFB7185)
private val OrbitCoralDim = Color(0x26FB7185)
private val OrbitAmber = Color(0xFFFBBF24)
private val OrbitAmberDim = Color(0x24FBBF24)

@Composable
fun HomeScreen(
    state: AppState,
    onSelectTextMode: () -> Unit,
    onVoiceButtonClick: () -> Unit,
    onStopVoiceClick: () -> Unit,
    onInputChanged: (String) -> Unit,
    onClearClick: () -> Unit,
    onSubmitClick: () -> Unit,
    onOpenModelInfo: () -> Unit,
    onApproveProposal: (Int) -> Unit = {},
    onRejectProposal: (Int) -> Unit = {},
    onEditProposal: (Int, String, String?, String?) -> Unit = { _, _, _, _ -> },
    onCallOrbitClick: () -> Unit = {},
    onRingMeNowClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val isListening = state.voiceState == VoiceRecognitionState.LISTENING
    val preview = state.previewText
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val db = remember { TaskDatabase.getInstance(context) }
    val brainDao = remember { db.brainDao() }
    val brainRepo = remember { BrainRepository(brainDao) }
    val legalAgent = remember { com.praxis.orbit.agents.LegalAgent(brainDao) }
    val docManager = remember { DocumentPerceptionManager() }
    val prefsStore = remember { UserPreferencesStore(context) }
    val prefs by prefsStore.preferencesFlow.collectAsState(
        initial = OrbitUserPreferences(hasCompletedOnboarding = true)
    )

    var selectedTab by remember { mutableIntStateOf(0) }
    var showAttachDialog by remember { mutableStateOf(false) }
    var attachmentStatus by remember { mutableStateOf<String?>(null) }
    var pendingCameraPath by rememberSaveable { mutableStateOf<String?>(null) }

    suspend fun appendVaultTurn(userLabel: String, aiReply: String, intentTag: String) {
        val now = System.currentTimeMillis()
        brainDao.upsertSessionCascadeSafe(
            BrainSession(
                id = "default-session",
                channel = BrainSessionChannel.CHAT,
                title = "Orbit PA",
                startedAt = now,
                endedAt = now
            )
        )
        brainDao.insertTurn(
            BrainSessionTurn(
                sessionId = "default-session",
                role = "user",
                content = userLabel,
                intent = intentTag,
                timestamp = now
            )
        )
        brainDao.insertTurn(
            BrainSessionTurn(
                sessionId = "default-session",
                role = "assistant",
                content = aiReply,
                intent = intentTag,
                timestamp = now + 1L
            )
        )
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        val path = pendingCameraPath
        pendingCameraPath = null
        if (path != null) {
            val photoFile = File(path)
            if (success && photoFile.exists()) {
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", photoFile)
                scope.launch {
                    try {
                        val ocrText = runCatching {
                            OcrPerceptionService.extractTextFromImageUri(context, uri)
                        }.getOrNull().orEmpty()
                        if (ocrText.isNotBlank()) {
                            val receipt = ReceiptAndDocumentParser.parseReceipt(ocrText)
                            withContext(Dispatchers.IO) {
                                brainRepo.upsertEntityWithEmbedding(
                                    type = BrainEntityType.DOCUMENT,
                                    title = receipt.merchant,
                                    summary = ocrText.take(500),
                                    trustOrigin = com.praxis.orbit.data.TrustOrigin.CAMERA_OCR
                                )
                            }
                            val reply = "Extracted ${ocrText.length} chars via offline Camera OCR and saved under ${receipt.merchant} in your Brain."
                            appendVaultTurn("[Scanned photo via Camera OCR]", reply, "OCR")
                            attachmentStatus = "Camera OCR saved (${receipt.merchant}, ${ocrText.length} chars)."
                        } else {
                            attachmentStatus = "Photo captured, but no readable text was detected."
                        }
                    } finally {
                        withContext(Dispatchers.IO) { runCatching { photoFile.delete() } }
                    }
                }
            } else {
                scope.launch(Dispatchers.IO) { runCatching { photoFile.delete() } }
            }
        }
    }

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val name = uri.lastPathSegment ?: "photo"
                val ocrText = runCatching {
                    OcrPerceptionService.extractTextFromImageUri(context, uri)
                }.getOrNull().orEmpty()
                if (ocrText.isNotBlank()) {
                    val receipt = ReceiptAndDocumentParser.parseReceipt(ocrText)
                    withContext(Dispatchers.IO) {
                        brainRepo.upsertEntityWithEmbedding(
                            type = BrainEntityType.DOCUMENT,
                            title = receipt.merchant,
                            summary = ocrText.take(500),
                            trustOrigin = com.praxis.orbit.data.TrustOrigin.CAMERA_OCR
                        )
                    }
                    val reply = "Saved from photo $name:\n${ocrText.take(220)}"
                    appendVaultTurn("[Attached photo: $name]", reply, "OCR")
                    attachmentStatus = "Extracted text from $name into your Brain."
                } else {
                    val labels = runCatching {
                        OcrPerceptionService.extractImageLabels(context, uri)
                    }.getOrDefault(emptyList())
                    val labelSummary = if (labels.isNotEmpty()) {
                        "Detected visual tags: ${labels.joinToString(", ")}"
                    } else {
                        "Attached private image: $name"
                    }
                    withContext(Dispatchers.IO) {
                        brainRepo.upsertEntityWithEmbedding(
                            type = BrainEntityType.FACT,
                            title = labels.firstOrNull() ?: name,
                            summary = labelSummary,
                            trustOrigin = com.praxis.orbit.data.TrustOrigin.CAMERA_OCR
                        )
                    }
                    appendVaultTurn("[Attached photo: $name]", labelSummary, "Vision")
                    attachmentStatus = "Saved offline visual tags for $name."
                }
            }
        }
    }

    val docPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val mime = context.contentResolver.getType(uri).orEmpty()
                val name = uri.lastPathSegment ?: "document"
                if (mime.contains("pdf", ignoreCase = true) || name.endsWith(".pdf", ignoreCase = true)) {
                    val pdfText = runCatching {
                        OcrPerceptionService.extractTextFromPdfUri(context, uri)
                    }.getOrNull().orEmpty()
                    if (pdfText.isNotBlank()) {
                        withContext(Dispatchers.IO) {
                            brainRepo.upsertEntityWithEmbedding(
                                type = BrainEntityType.DOCUMENT,
                                title = name,
                                summary = pdfText.take(600),
                                trustOrigin = com.praxis.orbit.data.TrustOrigin.LOCAL_PDF
                            )
                            val lowerPdf = pdfText.lowercase()
                            if (listOf("lease", "contract", "agreement", "renewal", "notice", "legal").any { lowerPdf.contains(it) }) {
                                legalAgent.recordObligation(title = name, docType = "lease", summary = pdfText.take(250))
                            }
                        }
                        appendVaultTurn(
                            "[Attached PDF: $name]",
                            "Read offline via PdfRenderer + ML Kit OCR (${pdfText.length} chars):\n${pdfText.take(220)}",
                            "PDF"
                        )
                        attachmentStatus = "Imported PDF $name (${pdfText.length} chars)."
                    } else {
                        attachmentStatus = "Could not extract text from PDF $name."
                    }
                } else {
                    val raw = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    }
                    if (!raw.isNullOrBlank()) {
                        val extracted = docManager.extractFromText(name, raw)
                        val summary = extracted.actionableLines.take(5).joinToString("\n")
                            .ifBlank { extracted.normalizedText.take(300) }
                        withContext(Dispatchers.IO) {
                            brainRepo.upsertEntityWithEmbedding(
                                type = BrainEntityType.DOCUMENT,
                                title = extracted.fileName,
                                summary = summary,
                                trustOrigin = com.praxis.orbit.data.TrustOrigin.EXTERNAL_UNTRUSTED
                            )
                        }
                        appendVaultTurn(
                            "[Attached doc: ${extracted.fileName}]",
                            "Extracted ${extracted.actionableLines.size} actionable line(s) locally:\n${summary.take(220)}",
                            "Document"
                        )
                        attachmentStatus = "Imported ${extracted.fileName}."
                    }
                }
            }
        }
    }

    val launchCameraScan: () -> Unit = {
        val mediaDir = File(context.filesDir, "vault_media").apply { mkdirs() }
        val photoFile = File(mediaDir, "scan_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            photoFile
        )
        pendingCameraPath = photoFile.absolutePath
        runCatching { cameraLauncher.launch(uri) }.onFailure {
            pendingCameraPath = null
            photoFile.delete()
            attachmentStatus = "No camera app available on this device."
        }
        Unit
    }

    val launchPhotoPicker = {
        imagePickerLauncher.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        )
    }

    val launchDocPicker = {
        docPickerLauncher.launch(arrayOf("text/plain", "text/markdown", "application/pdf", "text/*"))
    }

    if (!prefs.hasCompletedOnboarding) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(OrbitBg)
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = OrbitSurface,
                border = BorderStroke(1.dp, OrbitBorder)
            ) {
                Column(
                    modifier = Modifier.padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = OrbitMintDim
                    ) {
                        Text(
                            text = "🔒 100% OFFLINE • ENCRYPTED PA",
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            color = OrbitMint,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = "Meet Orbit",
                        color = OrbitText,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        text = "Dump anything — receipts, secrets, bills, photos, or study goals. Orbit organizes everything privately on your phone with SQLCipher AES-256 encryption.",
                        color = OrbitMuted,
                        fontSize = 14.sp,
                        lineHeight = 20.sp
                    )
                    Button(
                        onClick = { scope.launch { prefsStore.setOnboardingCompleted(true) } },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = OrbitMint,
                            contentColor = OrbitMintDark
                        )
                    ) {
                        Text("Open My Private PA", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        return
    }

    val navItems = listOf(
        "✨" to "Ask",
        "🧠" to "Brain",
        "📅" to "Today",
        "🔒" to "You"
    )

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = OrbitBg,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Column(modifier = Modifier.background(OrbitBg)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Orbit",
                            color = OrbitText,
                            fontSize = 21.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = (-0.5).sp
                        )
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = if (prefs.strictOfflineMode) OrbitMintDim else OrbitAmberDim
                        ) {
                            Text(
                                text = if (prefs.strictOfflineMode) "🔒 Offline" else "⚡ Hybrid",
                                color = if (prefs.strictOfflineMode) OrbitMint else OrbitAmber,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = OrbitMintDim,
                            border = BorderStroke(1.dp, OrbitMint.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onCallOrbitClick()
                                }
                        ) {
                            Text(
                                text = "📞 Call",
                                color = OrbitMint,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                        TopPillChip(
                            label = "✨ AI Setup",
                            onClick = onOpenModelInfo
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(OrbitBorder)
                )
            }
        },
        bottomBar = {
            Column(modifier = Modifier.background(OrbitNavBg)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(OrbitBorder)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(64.dp)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    navItems.forEachIndexed { index, (emoji, title) ->
                        val isSelected = selectedTab == index
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxSize()
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (isSelected) OrbitMintDim else Color.Transparent)
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    selectedTab = index
                                },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(text = emoji, fontSize = 16.sp)
                            Text(
                                text = title,
                                fontSize = 11.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                color = if (isSelected) OrbitMint else OrbitMuted
                            )
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
        ) {
            when (selectedTab) {
                0 -> AskTabSection(
                    state = state,
                    isListening = isListening,
                    preview = preview,
                    attachmentStatus = attachmentStatus,
                    onDismissAttachmentStatus = { attachmentStatus = null },
                    onCameraClick = launchCameraScan,
                    onAttachClick = { showAttachDialog = true },
                    onSelectTextMode = onSelectTextMode,
                    onVoiceButtonClick = onVoiceButtonClick,
                    onStopVoiceClick = onStopVoiceClick,
                    onInputChanged = onInputChanged,
                    onClearClick = onClearClick,
                    onSubmitClick = onSubmitClick,
                    onApproveProposal = onApproveProposal,
                    onRejectProposal = onRejectProposal,
                    onEditProposal = onEditProposal
                )

                1 -> Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    BrainTabSection(
                        attachmentStatus = attachmentStatus,
                        onScanCamera = launchCameraScan,
                        onAttachPhoto = launchPhotoPicker,
                        onImportDoc = launchDocPicker
                    )
                }

                2 -> Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    TodayTabSection()
                }

                else -> Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    YouTabSection(
                        onCallOrbitClick = onCallOrbitClick,
                        onRingMeNowClick = onRingMeNowClick
                    )
                }
            }
        }
    }

    if (showAttachDialog) {
        AlertDialog(
            onDismissRequest = { showAttachDialog = false },
            containerColor = OrbitSurface,
            titleContentColor = OrbitText,
            textContentColor = OrbitMuted,
            title = { Text("Attach to Private Vault", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Everything stays offline on your device via Android OCR & PdfRenderer.",
                        fontSize = 13.sp,
                        color = OrbitMuted
                    )
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable {
                                showAttachDialog = false
                                launchPhotoPicker()
                            },
                        shape = RoundedCornerShape(14.dp),
                        color = OrbitSurfaceAlt,
                        border = BorderStroke(1.dp, OrbitBorder)
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text("🖼️ Photo or Receipt (Gallery OCR)", color = OrbitText, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text("Extracts bill merchant, amount, and visual tags", color = OrbitMuted, fontSize = 12.sp)
                        }
                    }
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable {
                                showAttachDialog = false
                                launchDocPicker()
                            },
                        shape = RoundedCornerShape(14.dp),
                        color = OrbitSurfaceAlt,
                        border = BorderStroke(1.dp, OrbitBorder)
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text("📄 PDF or Text Document", color = OrbitText, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text("Imports notes, legal PDFs, or timetables locally", color = OrbitMuted, fontSize = 12.sp)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAttachDialog = false }) {
                    Text("Cancel", color = OrbitMint)
                }
            }
        )
    }
}

@Composable
private fun TopPillChip(label: String, onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(50),
        color = OrbitSurface,
        border = BorderStroke(1.dp, OrbitBorder)
    ) {
        Text(
            text = label,
            color = OrbitText,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun AskTabSection(
    state: AppState,
    isListening: Boolean,
    preview: String,
    attachmentStatus: String?,
    onDismissAttachmentStatus: () -> Unit,
    onCameraClick: () -> Unit,
    onAttachClick: () -> Unit,
    onSelectTextMode: () -> Unit,
    onVoiceButtonClick: () -> Unit,
    onStopVoiceClick: () -> Unit,
    onInputChanged: (String) -> Unit,
    onClearClick: () -> Unit,
    onSubmitClick: () -> Unit,
    onApproveProposal: (Int) -> Unit,
    onRejectProposal: (Int) -> Unit,
    onEditProposal: (Int, String, String?, String?) -> Unit
) {
    val context = LocalContext.current
    val db = remember { TaskDatabase.getInstance(context) }
    val brainDao = remember { db.brainDao() }
    val messages by remember {
        brainDao.observeTurnsForSession("default-session")
    }.collectAsState(initial = emptyList())
    val postponements by remember { brainDao.observeActivePostponements() }.collectAsState(initial = emptyList())
    val openDecisions by remember { brainDao.observeDecisions() }.collectAsState(initial = emptyList())

    val chatScroll = rememberScrollState()
    LaunchedEffect(messages.size) {
        chatScroll.animateScrollTo(chatScroll.maxValue)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Horizontal Proactive Nudge Strip (Brain v9: Postponements & Decisions)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            postponements.take(2).forEach { p ->
                NudgeStripCard(
                    title = "⏳ ${p.title} (${p.postponeCount}x)",
                    subtitle = "Tap to discuss or shrink",
                    onClick = { onInputChanged("Help me finish a small step of ${p.title}") }
                )
            }
            openDecisions.filter { it.status == "OPEN" }.take(1).forEach { d ->
                NudgeStripCard(
                    title = "🧭 ${d.topic.take(22)}",
                    subtitle = "Follow-up ${d.followUpDateIso ?: "soon"}",
                    onClick = { onInputChanged("Let's revisit my decision about ${d.topic}") }
                )
            }
            NudgeStripCard(
                title = "🏢 Office Mode",
                subtitle = "Check clashes & open Maps",
                onClick = { onInputChanged("Navigate to Office") }
            )
            NudgeStripCard(
                title = "⏰ Alarm 6 PM",
                subtitle = "Silent Clock handoff (SKIP_UI)",
                onClick = { onInputChanged("Set an alarm for 6 PM today") }
            )
            NudgeStripCard(
                title = "🖼️ Find Phone Photos",
                subtitle = "Zero-copy MediaStore lookup",
                onClick = { onInputChanged("Find photos on my phone") }
            )
            NudgeStripCard(
                title = "🔑 Vault Recall",
                subtitle = "Search saved secrets & notes",
                onClick = { onInputChanged("What did I save in memory?") }
            )
        }

        // Conversation Stream
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(chatScroll)
                .padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Permanent welcome greeting bubble matching mockup when conversation starts
            if (messages.isEmpty()) {
                AssistantChatBubble(
                    metaLeft = "ORBIT • LOCAL PA",
                    metaRight = "Cat A",
                    text = "Hey! Dump any thought, snap a bill with 📷, attach a PDF with 📎, or ask me to find photos & contacts on your phone. Everything stays encrypted here."
                )
            } else {
                messages.takeLast(25).forEach { msg ->
                    if (msg.role == "user") {
                        UserChatBubble(text = msg.content)
                    } else {
                        AssistantChatBubble(
                            metaLeft = "ORBIT • LOCAL PA",
                            metaRight = msg.intent ?: "Cat A",
                            text = msg.content
                        )
                    }
                }
            }

            // Inline Editable Action Confirmation Cards directly inside Chat (fixes dead-end "Please confirm.")
            var editingProposalIdx by remember { mutableStateOf<Int?>(null) }
            val actionableProposals = state.proposedActions.filter {
                it.status == com.praxis.orbit.orchestrator.ProposalStatus.PENDING ||
                    it.status == com.praxis.orbit.orchestrator.ProposalStatus.FAILED
            }
            actionableProposals.forEach { proposal ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = OrbitSurface,
                    border = BorderStroke(1.dp, OrbitIndigo.copy(alpha = 0.6f))
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = proposal.task.title,
                                color = OrbitText,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = proposal.task.actionType.name,
                                color = OrbitMint,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Text(
                            text = "Date: ${proposal.resolvedDate ?: "Not set"} • Time: ${proposal.resolvedStartTime ?: "Not set"}",
                            color = OrbitMuted,
                            fontSize = 12.sp
                        )
                        proposal.policyNote?.let { note ->
                            Text(text = "⚠ $note", color = OrbitCoral, fontSize = 11.5.sp)
                        }
                        if (proposal.conflicts.isNotEmpty()) {
                            Text(
                                text = "⚠ ${proposal.conflicts.first()}",
                                color = OrbitAmber,
                                fontSize = 11.5.sp
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { onApproveProposal(proposal.index) },
                                enabled = proposal.policyNote == null || proposal.status == com.praxis.orbit.orchestrator.ProposalStatus.FAILED,
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(containerColor = OrbitMint, contentColor = Color.Black),
                                contentPadding = PaddingValues(vertical = 6.dp)
                            ) {
                                Text("Confirm ✓", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                            OutlinedButton(
                                onClick = { editingProposalIdx = proposal.index },
                                border = BorderStroke(1.dp, OrbitBorder),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text("Edit", color = OrbitText, fontSize = 12.sp)
                            }
                            OutlinedButton(
                                onClick = { onRejectProposal(proposal.index) },
                                border = BorderStroke(1.dp, OrbitCoral.copy(alpha = 0.5f)),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text("Cancel", color = OrbitCoral, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            editingProposalIdx?.let { idx ->
                val target = state.proposedActions.getOrNull(idx)
                if (target != null) {
                    var titleEdit by remember(idx) { mutableStateOf(target.task.title) }
                    var dateEdit by remember(idx) { mutableStateOf(target.resolvedDate?.toString() ?: target.task.rawDateText.orEmpty()) }
                    var timeEdit by remember(idx) { mutableStateOf(target.resolvedStartTime?.toString() ?: target.task.startTime.orEmpty()) }
                    AlertDialog(
                        onDismissRequest = { editingProposalIdx = null },
                        containerColor = OrbitSurface,
                        titleContentColor = OrbitText,
                        textContentColor = OrbitMuted,
                        title = { Text("Edit Action Details", fontWeight = FontWeight.Bold) },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = titleEdit,
                                    onValueChange = { titleEdit = it },
                                    label = { Text("Title") },
                                    singleLine = true
                                )
                                OutlinedTextField(
                                    value = dateEdit,
                                    onValueChange = { dateEdit = it },
                                    label = { Text("Date (e.g. tomorrow or 2026-12-12)") },
                                    singleLine = true
                                )
                                OutlinedTextField(
                                    value = timeEdit,
                                    onValueChange = { timeEdit = it },
                                    label = { Text("Time (e.g. 18:00 or 6:00 pm)") },
                                    singleLine = true
                                )
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                onEditProposal(idx, titleEdit, dateEdit, timeEdit)
                                editingProposalIdx = null
                            }) {
                                Text("Save", color = OrbitMint)
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { editingProposalIdx = null }) {
                                Text("Cancel", color = OrbitMuted)
                            }
                        }
                    )
                }
            }

            state.actionStatusMessage?.let { status ->
                Text(status, color = OrbitMint, fontSize = 12.sp)
            }
            Spacer(modifier = Modifier.height(6.dp))
        }

        // Live Voice / Error / OCR Feedback Pill
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            attachmentStatus?.let { msg ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = OrbitMintDim,
                    border = BorderStroke(1.dp, OrbitMint.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(msg, color = OrbitMint, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        Text(
                            "✕",
                            color = OrbitMint,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clickable(onClick = onDismissAttachmentStatus)
                                .padding(start = 8.dp)
                        )
                    }
                }
            }
            state.voiceStatusMessage?.let {
                Text(it, color = OrbitMint, fontSize = 11.5.sp)
            }
            state.errorMessage?.let {
                Text(it, color = OrbitCoral, fontSize = 11.5.sp)
            }
        }

        // Sticky Multimodal Omnibox
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(OrbitBg)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(OrbitBorder)
            )
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                shape = RoundedCornerShape(24.dp),
                color = OrbitSurface,
                border = BorderStroke(1.dp, OrbitBorder)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OmniboxCircleButton(
                        emoji = "📷",
                        background = OrbitSurfaceAlt,
                        onClick = onCameraClick
                    )
                    OmniboxCircleButton(
                        emoji = "📎",
                        background = OrbitSurfaceAlt,
                        onClick = onAttachClick
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (state.inputText.isEmpty()) {
                            Text(
                                text = "Dump anything, ask, or command...",
                                color = OrbitMuted,
                                fontSize = 13.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        BasicTextField(
                            value = state.inputText,
                            onValueChange = {
                                onSelectTextMode()
                                onInputChanged(it)
                            },
                            textStyle = TextStyle(
                                color = OrbitText,
                                fontSize = 13.5.sp
                            ),
                            cursorBrush = SolidColor(OrbitMint),
                            maxLines = 3,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (state.inputText.isNotEmpty()) {
                        Text(
                            text = "✕",
                            color = OrbitMuted,
                            fontSize = 13.sp,
                            modifier = Modifier
                                .clickable(onClick = onClearClick)
                                .padding(horizontal = 4.dp)
                        )
                    }
                    OmniboxCircleButton(
                        emoji = if (isListening) "■" else "🎙️",
                        background = if (isListening) OrbitCoral else OrbitSurfaceAlt,
                        onClick = if (isListening) onStopVoiceClick else onVoiceButtonClick
                    )
                    val canSend = preview.isNotBlank() && !state.isUnderstanding
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable(enabled = canSend, onClick = onSubmitClick),
                        shape = RoundedCornerShape(50),
                        color = if (canSend) OrbitMint else OrbitSurfaceAlt
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (state.isUnderstanding) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = OrbitMint
                                )
                            } else {
                                Text(
                                    text = "↑",
                                    color = if (canSend) OrbitMintDark else OrbitMuted,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NudgeStripCard(
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .widthIn(min = 178.dp, max = 228.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = OrbitSurface,
        border = BorderStroke(1.dp, OrbitBorder)
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                text = title,
                color = OrbitText,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                color = OrbitMuted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun UserChatBubble(text: String) {
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.CenterEnd
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 295.dp),
            shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 4.dp),
            color = OrbitIndigoBubble
        ) {
            Text(
                text = text,
                color = Color.White,
                fontSize = 13.5.sp,
                lineHeight = 19.sp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
            )
        }
    }
}

@Composable
private fun AssistantChatBubble(
    metaLeft: String,
    metaRight: String,
    text: String
) {
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.CenterStart
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 335.dp),
            shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 4.dp, bottomEnd = 18.dp),
            color = OrbitSurface,
            border = BorderStroke(1.dp, OrbitBorder)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 13.dp, vertical = 11.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = metaLeft,
                        color = OrbitMint,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = OrbitIndigoDim
                    ) {
                        Text(
                            text = metaRight,
                            color = OrbitIndigo,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }
                Text(
                    text = text,
                    color = OrbitText,
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp
                )
            }
        }
    }
}

@Composable
private fun OmniboxCircleButton(
    emoji: String,
    background: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(background)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(text = emoji, fontSize = 14.sp, color = OrbitText)
    }
}

@Composable
private fun BrainTabSection(
    attachmentStatus: String?,
    onScanCamera: () -> Unit,
    onAttachPhoto: () -> Unit,
    onImportDoc: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val db = remember { TaskDatabase.getInstance(context) }
    val brainDao = remember { db.brainDao() }
    val brainRepo = remember { BrainRepository(brainDao) }

    val allEntities by remember { brainDao.observeActiveEntities() }.collectAsState(initial = emptyList())
    val allEdges by remember { brainDao.observeAllEdges() }.collectAsState(initial = emptyList())
    val postponements by remember { brainDao.observeActivePostponements() }.collectAsState(initial = emptyList())
    val decisions by remember { brainDao.observeDecisions() }.collectAsState(initial = emptyList())

    var searchQuery by remember { mutableStateOf("") }
    var activeFilter by remember { mutableStateOf("all") }
    var showQuickAdd by remember { mutableStateOf(false) }
    var subject by remember { mutableStateOf("") }
    var noteContent by remember { mutableStateOf("") }
    var saveAsSecret by remember { mutableStateOf(false) }
    var localStatus by remember { mutableStateOf<String?>(null) }
    val revealedSecretIds = remember { mutableStateMapOf<String, Boolean>() }

    var mediaHits by remember { mutableStateOf<List<PhoneMediaHit>>(emptyList()) }
    var contactHits by remember { mutableStateOf<List<PhoneContactHit>>(emptyList()) }

    val permLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        mediaHits = PhoneMediaFinder.searchMedia(context, searchQuery, PhoneMediaKind.PHOTO)
        contactHits = PhoneContactFinder.searchContacts(context, searchQuery)
    }

    val entityById = remember(allEntities) { allEntities.associateBy { it.id } }
    val peopleCount = allEntities.count { it.type == BrainEntityType.PERSON }
    val goalCount = allEntities.count { it.type == BrainEntityType.GOAL || it.type == BrainEntityType.PROJECT || it.type == BrainEntityType.HABIT }

    val filterChips = listOf(
        "all" to "All",
        "goals" to "🎯 Goals",
        "people" to "👥 People",
        "edges" to "🔗 Links",
        "secret" to "🔒 Secrets",
        "document" to "📁 Docs"
    )

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Search Input
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("🔍 Search Brain v9 entities, people, goals, links...", color = OrbitMuted, fontSize = 13.sp) },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = OrbitSurface,
                unfocusedContainerColor = OrbitSurface,
                focusedBorderColor = OrbitMint,
                unfocusedBorderColor = OrbitBorder,
                focusedTextColor = OrbitText,
                unfocusedTextColor = OrbitText
            ),
            modifier = Modifier.fillMaxWidth()
        )

        // Filter Chip Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            filterChips.forEach { (key, label) ->
                val selected = activeFilter == key
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable { activeFilter = key },
                    shape = RoundedCornerShape(50),
                    color = if (selected) OrbitMintDim else OrbitSurface,
                    border = BorderStroke(1.dp, if (selected) OrbitMint else OrbitBorder)
                ) {
                    Text(
                        text = label,
                        color = if (selected) OrbitMint else OrbitMuted,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
                    )
                }
            }
        }

        // Live Brain v9 Graph Inspector KPI Bar (9-Table Consolidated Architecture)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = OrbitSurface,
            border = BorderStroke(1.dp, OrbitMint.copy(alpha = 0.4f))
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("🧠 ORBIT Brain v9 (9 Connected Tables)", color = OrbitMint, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("🧩 ${allEntities.size} Nodes", color = OrbitText, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                    Text("🔗 ${allEdges.size} Links", color = OrbitIndigo, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                    Text("🎯 $goalCount Goals", color = OrbitMint, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                    Text("👥 $peopleCount People", color = OrbitAmber, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                }
                if (postponements.isNotEmpty() || decisions.isNotEmpty()) {
                    Text(
                        text = "⏳ ${postponements.size} postponed • 🧭 ${decisions.size} logged decisions",
                        color = OrbitMuted,
                        fontSize = 11.sp
                    )
                }
            }
        }

        // Action Bar (+ Save, Scan Camera, Photo, PDF)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TopPillChip(label = if (showQuickAdd) "− Close Form" else "+ Add Note / Secret") {
                showQuickAdd = !showQuickAdd
            }
            TopPillChip(label = "📷 Camera OCR", onClick = onScanCamera)
            TopPillChip(label = "🖼️ Gallery OCR", onClick = onAttachPhoto)
            TopPillChip(label = "📄 Import PDF", onClick = onImportDoc)
        }

        (localStatus ?: attachmentStatus)?.let { msg ->
            Text(msg, color = OrbitMint, fontSize = 12.sp)
        }

        // Expandable Quick Save Note / Secret Form
        if (showQuickAdd) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = OrbitSurface,
                border = BorderStroke(1.dp, OrbitBorder)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = subject,
                        onValueChange = { subject = it },
                        label = { Text("Title / Topic", color = OrbitMuted) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = noteContent,
                        onValueChange = { noteContent = it },
                        label = { Text("Note, PIN, or fact to remember", color = OrbitMuted) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Mask as Secret (🔒)", color = OrbitText, fontSize = 13.sp)
                        Switch(
                            checked = saveAsSecret,
                            onCheckedChange = { saveAsSecret = it },
                            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = OrbitMint)
                        )
                    }
                    Button(
                        onClick = {
                            if (noteContent.isNotBlank()) {
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        brainRepo.upsertEntityWithEmbedding(
                                            type = if (saveAsSecret) BrainEntityType.SECRET else BrainEntityType.FACT,
                                            title = subject.ifBlank { "Quick Note" },
                                            summary = noteContent,
                                            sensitivity = if (saveAsSecret) BrainSensitivity.SECRET else BrainSensitivity.PRIVATE
                                        )
                                    }
                                    localStatus = if (saveAsSecret) "Locked in encrypted Secret vault." else "Saved to Brain v9."
                                    subject = ""
                                    noteContent = ""
                                    showQuickAdd = false
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = OrbitMint, contentColor = OrbitMintDark)
                    ) {
                        Text("Save Encrypted", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        val q = searchQuery.trim().lowercase()

        // Live Auto-Created Graph Edges View
        if (activeFilter == "all" || activeFilter == "edges") {
            allEdges.take(12).forEach { edge ->
                val src = entityById[edge.sourceId]
                val dst = entityById[edge.targetId]
                if (src != null && dst != null &&
                    src.sensitivity != BrainSensitivity.SECRET &&
                    dst.sensitivity != BrainSensitivity.SECRET &&
                    (q.isBlank() || src.title.lowercase().contains(q) || dst.title.lowercase().contains(q))
                ) {
                    VaultCardItem(
                        title = "🔗 ${src.title} → ${dst.title}",
                        subtitle = "Relation: ${edge.relation} • Strength: ${(edge.weight * 100).toInt()}% • Seen ${edge.evidenceCount}x",
                        badge = edge.relation.take(10),
                        badgeColor = OrbitIndigo
                    )
                }
            }
        }

        // Filtered Unified Brain Entities with Emotional Valence & Secret Masking
        val filteredEntities = allEntities.filter { entry ->
            val matchesFilter = when (activeFilter) {
                "all" -> true
                "secret" -> entry.sensitivity == BrainSensitivity.SECRET || entry.type == BrainEntityType.SECRET
                "people" -> entry.type == BrainEntityType.PERSON
                "goals" -> entry.type == BrainEntityType.GOAL || entry.type == BrainEntityType.PROJECT || entry.type == BrainEntityType.HABIT
                "document" -> entry.type == BrainEntityType.DOCUMENT
                else -> false
            }
            val matchesQuery = q.isBlank() ||
                entry.title.lowercase().contains(q) ||
                entry.summary.lowercase().contains(q)
            matchesFilter && matchesQuery
        }

        filteredEntities.take(25).forEach { entry ->
            val isSecret = entry.sensitivity == BrainSensitivity.SECRET || entry.type == BrainEntityType.SECRET
            val isRevealed = revealedSecretIds[entry.id] == true
            val valenceBadge = when {
                isSecret -> "🔒 SECRET"
                entry.emotionalValence <= -0.4f -> "😟 HEAVY"
                entry.emotionalValence >= 0.45f -> "✨ POSITIVE"
                else -> entry.type
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = OrbitSurface,
                border = BorderStroke(1.dp, OrbitBorder)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = if (isSecret) "🔒 ${entry.title}" else "${entry.title}  •  $valenceBadge",
                            color = OrbitText,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (isSecret && !isRevealed) {
                                "•••••••••••••••••••• (Tap Reveal)"
                            } else {
                                entry.summary
                            },
                            color = OrbitMuted,
                            fontSize = 12.sp,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    if (isSecret) {
                        TopPillChip(label = if (isRevealed) "Hide" else "👁️ Reveal") {
                            revealedSecretIds[entry.id] = !isRevealed
                        }
                    } else {
                        Surface(shape = RoundedCornerShape(50), color = OrbitIndigoDim) {
                            Text(
                                text = entry.type.uppercase(),
                                color = OrbitIndigo,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
            }
        }

        // Zero-Duplication Phone Finder (Category B -> Category C)
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "Phone Finder (Zero Duplication • Cat B → C)",
            color = OrbitText,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = {
                    val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
                    } else {
                        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
                    }
                    permLauncher.launch(perms)
                },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, OrbitBorder)
            ) {
                Text("🖼️ Find Photos", color = OrbitText, fontSize = 12.sp)
            }
            OutlinedButton(
                onClick = { permLauncher.launch(arrayOf(Manifest.permission.READ_CONTACTS)) },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, OrbitBorder)
            ) {
                Text("📞 Find Contacts", color = OrbitText, fontSize = 12.sp)
            }
        }

        mediaHits.forEach { hit ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = OrbitSurface,
                border = BorderStroke(1.dp, OrbitBorder)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(hit.displayName, color = OrbitText, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        Text(hit.folderName.ifBlank { hit.mimeType }, color = OrbitMuted, fontSize = 11.sp)
                    }
                    TopPillChip(label = "Open ↗") {
                        ExternalAppHandoff.openContentInViewer(context, hit.contentUri, hit.mimeType)
                    }
                }
            }
        }

        contactHits.forEach { contact ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = OrbitSurface,
                border = BorderStroke(1.dp, OrbitBorder)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(contact.displayName, color = OrbitText, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        Text(contact.phoneNumber, color = OrbitMuted, fontSize = 11.sp)
                    }
                    TopPillChip(label = "Dial ↗") {
                        ExternalAppHandoff.openDialer(context, contact.phoneNumber)
                    }
                }
            }
        }
    }
}

@Composable
private fun VaultCardItem(
    title: String,
    subtitle: String,
    badge: String,
    badgeColor: Color
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = OrbitSurface,
        border = BorderStroke(1.dp, OrbitBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, color = OrbitText, fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                Text(subtitle, color = OrbitMuted, fontSize = 12.sp)
            }
            Spacer(modifier = Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(50),
                color = badgeColor.copy(alpha = 0.16f)
            ) {
                Text(
                    text = badge,
                    color = badgeColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }
    }
}

@Composable
private fun TodayTabSection() {
    val context = LocalContext.current
    val planner = remember { StudyPlannerAgent() }
    val db = remember { TaskDatabase.getInstance(context) }
    val brainDao = remember { db.brainDao() }
    val activeEntities by remember { brainDao.observeActiveEntities() }.collectAsState(initial = emptyList())
    val commitments by remember { brainDao.observeAllCommitments() }.collectAsState(initial = emptyList())
    val postponements by remember { brainDao.observeActivePostponements() }.collectAsState(initial = emptyList())
    val prefs by remember { UserPreferencesStore(context).preferencesFlow }
        .collectAsState(initial = OrbitUserPreferences())
    val briefing = remember(activeEntities, prefs.preferredStudyHour) {
        MorningBriefingBuilder.buildFromBrain(activeEntities, prefs.preferredStudyHour)
    }

    var subject by remember { mutableStateOf("") }
    var daysAhead by remember { mutableStateOf("5") }
    var dailyMinutes by remember { mutableStateOf("60") }
    var blocks by remember { mutableStateOf<List<ExtractedTask>>(emptyList()) }
    var scheduleStatus by remember { mutableStateOf<String?>(null) }

    val todayScope = rememberCoroutineScope()
    val savedTasks = remember(commitments) {
        commitments.map { c ->
            com.praxis.orbit.data.TaskEntity(
                id = c.id,
                title = c.title,
                dateIso = c.dueDateIso,
                startTime = c.startTime,
                durationMinutes = c.durationMinutes,
                actionType = c.kind,
                status = c.status,
                createdAtEpochMs = c.createdAt,
                sourceCalendarEventId = c.calendarEventId,
                conflictStatus = c.conflictStatus
            )
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Morning Lock-In / Nightly Closure Ritual Card
        val currentHour = remember { java.time.LocalTime.now().hour }
        val ritualCard = remember(currentHour, savedTasks) {
            com.praxis.orbit.productivity.DailyRitualEngine.buildForHour(
                hourOfDay = currentHour,
                transactions = emptyList(),
                legalObligations = emptyList(),
                tasks = savedTasks
            )
        }
        var ritualDoneMsg by remember { mutableStateOf<String?>(null) }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = OrbitSurface,
            border = BorderStroke(1.dp, OrbitMint.copy(alpha = 0.5f))
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(ritualCard.title, color = OrbitMint, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                ritualCard.priorities.forEach { line ->
                    Text(line, color = OrbitText, fontSize = 13.sp)
                }
                Button(
                    onClick = {
                        if (ritualCard.phase == com.praxis.orbit.productivity.RitualPhase.NIGHTLY_CLOSURE) {
                            val alarmProposal = ProposedTaskAction(
                                index = 0,
                                task = ExtractedTask(title = "Wake Up", startTime = "06:30"),
                                resolvedDate = LocalDate.now().plusDays(1),
                                resolvedStartTime = java.time.LocalTime.of(6, 30),
                                missingFields = emptyList(),
                                conflicts = emptyList()
                            )
                            com.praxis.orbit.execution.AlarmAdapter.launchSetAlarm(context, alarmProposal)
                            ritualDoneMsg = "6:30 AM alarm armed — sleep well!"
                        } else {
                            ritualDoneMsg = "Today's priorities locked in!"
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = OrbitMint, contentColor = OrbitMintDark)
                ) {
                    Text(ritualCard.ctaLabel, fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                }
                ritualDoneMsg?.let { Text(it, color = OrbitMint, fontSize = 11.5.sp) }
            }
        }

        // Morning Briefing Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = OrbitIndigoDim,
            border = BorderStroke(1.dp, OrbitIndigo.copy(alpha = 0.4f))
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "✦ MORNING BRIEFING",
                    color = OrbitIndigo,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = briefing,
                    color = OrbitText,
                    fontSize = 13.5.sp,
                    lineHeight = 19.sp
                )
                if (postponements.isNotEmpty()) {
                    Text(
                        text = "• ${postponements.size} postponed commitment(s) waiting for a small win",
                        color = OrbitMint,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // Adaptive Empathy Check-In Card (Guilt-Free Workload Adjustment)
        val empathySuggestion = remember(savedTasks, dailyMinutes) {
            com.praxis.orbit.personalization.AdaptiveEmpathyEngine.evaluateWorkload(
                tasks = savedTasks,
                currentDailyMinutes = dailyMinutes.toIntOrNull() ?: 60
            )
        }
        empathySuggestion?.let { suggestion ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = OrbitIndigoDim,
                border = BorderStroke(1.dp, OrbitIndigo.copy(alpha = 0.45f))
            ) {
                Column(modifier = Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(suggestion.title, color = OrbitIndigo, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                    Text(suggestion.message, color = OrbitText, fontSize = 13.sp, lineHeight = 18.sp)
                    Button(
                        onClick = {
                            dailyMinutes = suggestion.suggestedMinutes.toString()
                            if (subject.isNotBlank()) {
                                val days = (daysAhead.toLongOrNull() ?: 5L).coerceIn(1L, 30L)
                                blocks = planner.generateStudyBlocks(
                                    StudyPlanRequest(
                                        subject = subject,
                                        examDate = LocalDate.now().plusDays(days),
                                        dailyMinutes = suggestion.suggestedMinutes
                                    )
                                )
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = OrbitMint, contentColor = OrbitMintDark)
                    ) {
                        Text("Shrink to ${suggestion.suggestedMinutes} min ✓", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
            }
        }

        // 1-Tap Life Modes (Office / Study / Night)
        var selectedMode by remember { mutableStateOf<com.praxis.orbit.productivity.LifeModeType?>(null) }
        var modeStatus by remember { mutableStateOf<String?>(null) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            listOf(
                com.praxis.orbit.productivity.LifeModeType.OFFICE to "🏢 Office",
                com.praxis.orbit.productivity.LifeModeType.STUDY to "📚 Study",
                com.praxis.orbit.productivity.LifeModeType.NIGHT to "🌙 Night"
            ).forEach { (mode, label) ->
                val isSelected = selectedMode == mode
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            selectedMode = if (isSelected) null else mode
                            modeStatus = null
                        },
                    shape = RoundedCornerShape(12.dp),
                    color = if (isSelected) OrbitMintDim else OrbitSurface,
                    border = BorderStroke(1.dp, if (isSelected) OrbitMint else OrbitBorder)
                ) {
                    Box(
                        modifier = Modifier.padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            color = if (isSelected) OrbitMint else OrbitText,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        selectedMode?.let { mode ->
            val brief = com.praxis.orbit.productivity.LifeModeRoutineEngine.buildBrief(
                mode = mode,
                transactions = emptyList(),
                legalCount = postponements.size,
                preferredStudyHour = prefs.preferredStudyHour
            )
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = OrbitSurface,
                border = BorderStroke(1.dp, OrbitMint.copy(alpha = 0.5f))
            ) {
                Column(modifier = Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(brief.title, color = OrbitText, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    brief.summaryLines.forEach { line ->
                        Text(line, color = OrbitMuted, fontSize = 12.sp)
                    }
                    Button(
                        onClick = {
                            when (mode) {
                                com.praxis.orbit.productivity.LifeModeType.OFFICE -> {
                                    ExternalAppHandoff.openNavigation(context, "Office")
                                    modeStatus = "Launched Maps navigation for Office."
                                }
                                com.praxis.orbit.productivity.LifeModeType.STUDY -> {
                                    com.praxis.orbit.productivity.TaskReminderScheduler.schedule(
                                        context = context,
                                        title = "Study Focus Complete",
                                        body = "Great 45-minute study session!",
                                        delayMinutes = 45L
                                    )
                                    modeStatus = "Started 45-minute Study Focus timer."
                                }
                                com.praxis.orbit.productivity.LifeModeType.NIGHT -> {
                                    val alarmProposal = ProposedTaskAction(
                                        index = 0,
                                        task = ExtractedTask(title = "Wake Up", startTime = "06:30"),
                                        resolvedDate = LocalDate.now().plusDays(1),
                                        resolvedStartTime = java.time.LocalTime.of(6, 30),
                                        missingFields = emptyList(),
                                        conflicts = emptyList()
                                    )
                                    val res = com.praxis.orbit.execution.AlarmAdapter.launchSetAlarm(context, alarmProposal)
                                    modeStatus = when (res) {
                                        is ActionExecutionResult.Launched -> res.message
                                        is ActionExecutionResult.Unavailable -> res.reason
                                    }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = OrbitMint, contentColor = OrbitMintDark)
                    ) {
                        Text(brief.primaryActionLabel, fontWeight = FontWeight.Bold)
                    }
                    modeStatus?.let { Text(it, color = OrbitMint, fontSize = 11.5.sp) }
                }
            }
        }

        // 1-Tap Postponed Commitments in Today (Mark Done ✓)
        postponements.take(5).forEach { item ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = OrbitSurface,
                border = BorderStroke(1.dp, OrbitBorder)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "⏳ ${item.title} • pushed ${item.postponeCount}x",
                            color = OrbitText,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = item.lastPostponeReason.ifBlank { "Tap Done once you knock it out" },
                            color = OrbitMuted,
                            fontSize = 11.5.sp
                        )
                    }
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                todayScope.launch {
                                    brainDao.updateCommitmentStatus(item.id, "COMPLETED")
                                }
                            },
                        shape = RoundedCornerShape(10.dp),
                        color = OrbitMint
                    ) {
                        Text(
                            text = "Done ✓",
                            color = OrbitMintDark,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }

        // Study Autopilot Generator Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = OrbitSurface,
            border = BorderStroke(1.dp, OrbitBorder)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("📚 Study Autopilot", color = OrbitText, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(
                    "Break down exams into daily blocks & detect Google/Office calendar clashes before adding.",
                    color = OrbitMuted,
                    fontSize = 12.sp
                )
                OutlinedTextField(
                    value = subject,
                    onValueChange = { subject = it },
                    label = { Text("Subject (e.g. Operating Systems)", color = OrbitMuted) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = daysAhead,
                        onValueChange = { daysAhead = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Days to Exam", color = OrbitMuted) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = dailyMinutes,
                        onValueChange = { dailyMinutes = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Mins / Day", color = OrbitMuted) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Button(
                    onClick = {
                        val days = (daysAhead.toLongOrNull() ?: 5L).coerceIn(1L, 30L)
                        val mins = (dailyMinutes.toIntOrNull() ?: 60).coerceIn(15, 240)
                        blocks = planner.generateStudyBlocks(
                            StudyPlanRequest(
                                subject = subject,
                                examDate = LocalDate.now().plusDays(days),
                                dailyMinutes = mins
                            )
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = OrbitMint, contentColor = OrbitMintDark)
                ) {
                    Text("Generate Study Plan", fontWeight = FontWeight.Bold)
                }
            }
        }

        blocks.forEach { block ->
            VaultCardItem(
                title = block.title,
                subtitle = "Date: ${block.rawDateText} • ${block.startTime} • ${block.durationMinutes} min",
                badge = block.priority?.name ?: "STUDY",
                badgeColor = OrbitMint
            )
        }

        if (blocks.isNotEmpty()) {
            Button(
                onClick = {
                    var added = 0
                    var clashes = 0
                    blocks.forEachIndexed { idx, task ->
                        val resolved = DateTimeResolver.resolve(task.rawDateText, task.startTime)
                        val date = resolved.date
                        val time = resolved.startTime
                        if (date != null && time != null) {
                            val extClashes = ExternalCalendarConflictReader.findOverlappingEvents(
                                context, date, time, task.durationMinutes ?: 60
                            )
                            if (extClashes.isNotEmpty()) clashes++
                            val proposal = ProposedTaskAction(
                                index = idx,
                                task = task,
                                resolvedDate = date,
                                resolvedStartTime = time,
                                missingFields = emptyList(),
                                conflicts = extClashes
                            )
                            if (CalendarAdapter.launchInsertEvent(context, proposal) is ActionExecutionResult.Launched) {
                                added++
                            }
                        }
                    }
                    scheduleStatus = "Scheduled $added study block(s) ($clashes calendar clash warning(s))."
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = OrbitIndigoBubble, contentColor = Color.White)
            ) {
                Text("+ Schedule All Blocks Silently", fontWeight = FontWeight.Bold)
            }
            scheduleStatus?.let {
                Text(it, color = OrbitMint, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun YouTabSection(
    onCallOrbitClick: () -> Unit = {},
    onRingMeNowClick: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefsStore = remember { UserPreferencesStore(context) }
    val prefs by prefsStore.preferencesFlow.collectAsState(initial = OrbitUserPreferences())
    var nameDraft by remember(prefs.userName) { mutableStateOf(prefs.userName) }
    var nameSavedHint by remember { mutableStateOf<String?>(null) }
    val memSnapshot = remember { MemoryPressureMonitor.capture(context) }
    val isSecured = remember { VaultSecurityManager.isDeviceSecured(context) }
    var wipeStatus by remember { mutableStateOf<String?>(null) }
    var showExportPassphraseDialog by remember { mutableStateOf(false) }
    var showRestorePassphraseDialog by remember { mutableStateOf(false) }
    var showWipeConfirmDialog by remember { mutableStateOf(false) }
    var pendingExportPassphrase by remember { mutableStateOf("") }
    var pendingRestoreUri by remember { mutableStateOf<Uri?>(null) }

    val backupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val passphrase = pendingExportPassphrase
        pendingExportPassphrase = ""
        if (uri != null && passphrase.length >= 6) {
            scope.launch {
                val outcome = runCatching {
                    val backupService = com.praxis.orbit.security.VaultBackupService.fromDatabase(
                        TaskDatabase.getInstance(context)
                    )
                    val encrypted = backupService.exportEncryptedBackup(passphrase)
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use {
                            it.write(encrypted.toByteArray(Charsets.UTF_8))
                        }
                    }
                }
                wipeStatus = outcome.fold(
                    onSuccess = { "Exported full passphrase-encrypted backup (.orbitbackup)." },
                    onFailure = { "Backup export failed: ${it.message ?: "error"}" }
                )
            }
        }
    }

    val restorePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            pendingRestoreUri = uri
            showRestorePassphraseDialog = true
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Orbit Calls Me — Personal Companion Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = OrbitSurface,
            border = BorderStroke(1.dp, OrbitMint.copy(alpha = 0.4f))
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("📞 Orbit Calls Me (Hands-Free Companion)", color = OrbitMint, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text(
                    text = "Orbit greets you by name, listens hands-free without tapping the mic, remembers past calls, and checks in daily.",
                    color = OrbitMuted,
                    fontSize = 12.sp
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = nameDraft,
                        onValueChange = { nameDraft = it; nameSavedHint = null },
                        label = { Text("What should Orbit call you?", fontSize = 11.sp) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = OrbitText,
                            unfocusedTextColor = OrbitText,
                            focusedBorderColor = OrbitMint,
                            unfocusedBorderColor = OrbitBorder
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            scope.launch {
                                prefsStore.setUserName(nameDraft)
                                nameSavedHint = "Orbit will greet you as ${nameDraft.trim().ifBlank { "Friend" }}."
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = OrbitMint, contentColor = OrbitMintDark),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Save", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
                nameSavedHint?.let { Text(it, color = OrbitMint, fontSize = 11.5.sp) }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Daily Check-In Calls", color = OrbitText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Morning ${String.format(java.util.Locale.ROOT, "%02d:%02d", prefs.morningCallHour, prefs.morningCallMinute)} • Night ${String.format(java.util.Locale.ROOT, "%02d:%02d", prefs.nightCallHour, prefs.nightCallMinute)} (Quiet ${prefs.quietHoursStart}:00–${prefs.quietHoursEnd}:00)",
                            color = OrbitMuted,
                            fontSize = 11.sp
                        )
                    }
                    Switch(
                        checked = prefs.scheduledCallsEnabled,
                        onCheckedChange = { enabled ->
                            scope.launch {
                                prefsStore.setScheduledCallsEnabled(enabled)
                                com.praxis.orbit.call.OrbitCallScheduler.syncDailySchedulesAsync(context)
                            }
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = OrbitMint
                        )
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = onCallOrbitClick,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = OrbitMint, contentColor = OrbitMintDark)
                    ) {
                        Text("📞 Call Orbit", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = onRingMeNowClick,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, OrbitMint.copy(alpha = 0.5f))
                    ) {
                        Text("🔔 Ring Me Now", color = OrbitMint, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                    }
                }
            }
        }

        SettingsToggleCard(
            title = "Biometric Vault Lock",
            subtitle = "Locks automatically when you leave Orbit",
            checked = prefs.biometricLockEnabled,
            onCheckedChange = { enabled -> scope.launch { prefsStore.setBiometricLockEnabled(enabled) } }
        )
        SettingsToggleCard(
            title = "Strict Offline Mode",
            subtitle = "Keeps personal context 100% air-gapped",
            checked = prefs.strictOfflineMode,
            onCheckedChange = { enabled -> scope.launch { prefsStore.setStrictOfflineMode(enabled) } }
        )
        SettingsToggleCard(
            title = "Voice Replies (TTS PA)",
            subtitle = "Hands-free spoken confirmations",
            checked = prefs.voiceFeedbackEnabled,
            onCheckedChange = { enabled -> scope.launch { prefsStore.setVoiceFeedbackEnabled(enabled) } }
        )
        SettingsToggleCard(
            title = "Developer Diagnostics",
            subtitle = "Show M14 memory & runtime telemetry",
            checked = prefs.developerModeEnabled,
            onCheckedChange = { enabled -> scope.launch { prefsStore.setDeveloperModeEnabled(enabled) } }
        )

        if (prefs.developerModeEnabled) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = OrbitSurface,
                border = BorderStroke(1.dp, OrbitIndigo)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Developer Diagnostics (M14 Guard)", color = OrbitIndigo, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                    Text("Available RAM: ${memSnapshot.availableMb} MB / ${memSnapshot.totalMb} MB", color = OrbitMuted, fontSize = 12.sp)
                    Text("Low Memory State: ${memSnapshot.isLowMemory}", color = OrbitMuted, fontSize = 12.sp)
                }
            }
        }

        val rhythms by remember {
            TaskDatabase.getInstance(context).brainDao().observeAllRhythms()
        }.collectAsState(initial = emptyList())
        var syncStatus by remember { mutableStateOf<String?>(null) }

        // 24x7 Personal Rhythm Intelligence Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = OrbitSurface,
            border = BorderStroke(1.dp, OrbitBorder)
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Personal Rhythms & Patterns (Brain v9)", color = OrbitText, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text(
                    text = "Learned Rhythms: ${rhythms.size} • 9-Table Encrypted SQLCipher Brain",
                    color = OrbitMint,
                    fontSize = 12.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = {
                            com.praxis.orbit.ingestion.PassiveIngestionWorker.runOnce(context)
                            syncStatus = "Background signal sync queued."
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, OrbitBorder)
                    ) {
                        Text("Sync Now", color = OrbitText, fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    android.content.Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS)
                                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, OrbitBorder)
                    ) {
                        Text("Usage Access", color = OrbitText, fontSize = 12.sp)
                    }
                }
                syncStatus?.let { Text(it, color = OrbitMint, fontSize = 11.5.sp) }
            }
        }

        // Privacy & Vault Controls Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = OrbitSurface,
            border = BorderStroke(1.dp, OrbitBorder)
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Private AI & Vault Backup", color = OrbitText, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text(
                    text = "● SQLCipher AES-256 + Keystore • Device Lock: ${if (isSecured) "Enabled" else "Not Set"}",
                    color = OrbitMint,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
                OutlinedButton(
                    onClick = { showExportPassphraseDialog = true },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, OrbitBorder),
                    contentPadding = PaddingValues(vertical = 11.dp)
                ) {
                    Text("Export Encrypted Backup (.orbitbackup)", color = OrbitText, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = { restorePickerLauncher.launch(arrayOf("*/*")) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, OrbitMint.copy(alpha = 0.5f)),
                    contentPadding = PaddingValues(vertical = 11.dp)
                ) {
                    Text("Restore Encrypted Backup (.orbitbackup)", color = OrbitMint, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                }
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { showWipeConfirmDialog = true },
                    shape = RoundedCornerShape(12.dp),
                    color = OrbitCoralDim,
                    border = BorderStroke(1.dp, OrbitCoral.copy(alpha = 0.4f))
                ) {
                    Box(
                        modifier = Modifier.padding(vertical = 11.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "Wipe All Local Vault Data",
                            color = OrbitCoral,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                wipeStatus?.let {
                    Text(it, color = OrbitMint, fontSize = 12.sp)
                }
            }
        }
    }

    if (showExportPassphraseDialog) {
        var pass by remember { mutableStateOf("") }
        var confirm by remember { mutableStateOf("") }
        var err by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showExportPassphraseDialog = false },
            containerColor = OrbitSurface,
            titleContentColor = OrbitText,
            textContentColor = OrbitMuted,
            title = { Text("Set Backup Recovery Passphrase", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Choose a passphrase (min 8 chars) you can remember on any device to decrypt this backup.", fontSize = 12.sp)
                    OutlinedTextField(
                        value = pass,
                        onValueChange = { pass = it; err = null },
                        label = { Text("Passphrase") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = confirm,
                        onValueChange = { confirm = it; err = null },
                        label = { Text("Confirm Passphrase") },
                        singleLine = true
                    )
                    err?.let { Text(it, color = OrbitCoral, fontSize = 12.sp) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    when {
                        pass.length < 8 -> err = "Use at least 8 characters."
                        pass != confirm -> err = "Passphrases do not match."
                        else -> {
                            pendingExportPassphrase = pass
                            showExportPassphraseDialog = false
                            backupLauncher.launch("orbit_vault_${System.currentTimeMillis()}.orbitbackup")
                        }
                    }
                }) {
                    Text("Continue", color = OrbitMint)
                }
            },
            dismissButton = {
                TextButton(onClick = { showExportPassphraseDialog = false }) {
                    Text("Cancel", color = OrbitMuted)
                }
            }
        )
    }

    if (showRestorePassphraseDialog && pendingRestoreUri != null) {
        var pass by remember { mutableStateOf("") }
        var err by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = {
                showRestorePassphraseDialog = false
                pendingRestoreUri = null
            },
            containerColor = OrbitSurface,
            titleContentColor = OrbitText,
            textContentColor = OrbitMuted,
            title = { Text("Enter Backup Passphrase", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Enter the recovery passphrase used when this .orbitbackup file was created.", fontSize = 12.sp)
                    OutlinedTextField(
                        value = pass,
                        onValueChange = { pass = it; err = null },
                        label = { Text("Passphrase") },
                        singleLine = true
                    )
                    err?.let { Text(it, color = OrbitCoral, fontSize = 12.sp) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (pass.length < 6) {
                        err = "Passphrase must be at least 6 characters."
                        return@TextButton
                    }
                    val targetUri = pendingRestoreUri ?: return@TextButton
                    val enteredPass = pass
                    showRestorePassphraseDialog = false
                    pendingRestoreUri = null
                    scope.launch {
                        val result = runCatching {
                            val bundle = withContext(Dispatchers.IO) {
                                context.contentResolver.openInputStream(targetUri)?.bufferedReader()?.use { it.readText() }
                                    ?: error("Could not read backup file.")
                            }
                            val backupService = com.praxis.orbit.security.VaultBackupService.fromDatabase(
                                TaskDatabase.getInstance(context)
                            )
                            backupService.restoreFromEncryptedBackup(bundle, enteredPass)
                        }
                        wipeStatus = result.fold(
                            onSuccess = { rep ->
                                "Restored ${rep.totalRestoredItems} items (${rep.restoredEntities} entities, " +
                                    "${rep.restoredEdges} links, ${rep.restoredSessions} sessions, ${rep.restoredCommitments} commitments)."
                            },
                            onFailure = { "Restore failed (wrong passphrase or corrupt file): ${it.message ?: "error"}" }
                        )
                    }
                }) {
                    Text("Restore", color = OrbitMint)
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showRestorePassphraseDialog = false
                    pendingRestoreUri = null
                }) {
                    Text("Cancel", color = OrbitMuted)
                }
            }
        )
    }

    if (showWipeConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showWipeConfirmDialog = false },
            containerColor = OrbitSurface,
            titleContentColor = OrbitText,
            textContentColor = OrbitMuted,
            title = { Text("Wipe All Local Vault Data?", fontWeight = FontWeight.Bold) },
            text = {
                Text("This permanently deletes your encrypted local database, keys, and scanned media. Export a passphrase backup first if needed.")
            },
            confirmButton = {
                TextButton(onClick = {
                    showWipeConfirmDialog = false
                    scope.launch {
                        VaultSecurityManager.wipeAllLocalData(context)
                        wipeStatus = "All local tasks, chats, and memories wiped."
                    }
                }) {
                    Text("Wipe Permanently", color = OrbitCoral, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showWipeConfirmDialog = false }) {
                    Text("Cancel", color = OrbitMuted)
                }
            }
        )
    }
}

@Composable
private fun SettingsToggleCard(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = OrbitSurface,
        border = BorderStroke(1.dp, OrbitBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, color = OrbitText, fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
                Text(subtitle, color = OrbitMuted, fontSize = 11.5.sp)
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = OrbitMint,
                    uncheckedThumbColor = OrbitMuted,
                    uncheckedTrackColor = OrbitSurfaceAlt,
                    uncheckedBorderColor = OrbitBorder
                )
            )
        }
    }
}
