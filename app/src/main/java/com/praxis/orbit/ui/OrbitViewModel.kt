package com.praxis.orbit.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.praxis.orbit.BuildConfig
import com.praxis.orbit.benchmark.BenchmarkCandidates
import com.praxis.orbit.brain.AutoGraphLinker
import com.praxis.orbit.call.OrbitCallController
import com.praxis.orbit.call.OrbitCallState
import com.praxis.orbit.call.OrbitIncomingCallReceiver
import com.praxis.orbit.companion.CallTriggerReason
import com.praxis.orbit.companion.MoodDetector
import com.praxis.orbit.data.TaskDatabase
import com.praxis.orbit.data.TaskEntity
import com.praxis.orbit.data.TaskRepository
import com.praxis.orbit.data.brain.BrainSession
import com.praxis.orbit.data.brain.BrainSessionChannel
import com.praxis.orbit.data.brain.BrainSessionTurn
import com.praxis.orbit.di.MockEngine
import com.praxis.orbit.intelligence.ChiefOfStaffResult
import com.praxis.orbit.intelligence.ContextManager
import com.praxis.orbit.intelligence.DialogueFrameManager
import com.praxis.orbit.intelligence.OrbitChiefOfStaff
import com.praxis.orbit.performance.OrbitTelemetryLogger
import com.praxis.orbit.performance.OrbitTurnTelemetry
import com.praxis.orbit.personalization.UserPreferencesStore
import com.praxis.orbit.productivity.TaskReminderScheduler
import com.praxis.orbit.repository.BrainRepository
import com.praxis.orbit.security.VaultSecurityManager
import com.praxis.orbit.intelligence.ProcessingMessageResolver
import com.praxis.orbit.intelligence.ProcessingState
import com.praxis.orbit.intelligence.ProcessingStateManager
import com.praxis.orbit.voice.BackchannelDecision
import com.praxis.orbit.voice.BackchannelManager
import com.praxis.orbit.voice.TextToSpeechController
import com.praxis.orbit.voice.VoiceTranscriptNormalizer
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import com.praxis.orbit.execution.ActionExecutionResult
import com.praxis.orbit.execution.AlarmAdapter
import com.praxis.orbit.execution.CalendarAdapter
import com.praxis.orbit.input.PromptValidation
import com.praxis.orbit.input.TextInputManager
import com.praxis.orbit.input.VoiceEvent
import com.praxis.orbit.input.VoiceInputController
import com.praxis.orbit.intelligence.MockSLMEngine
import com.praxis.orbit.intelligence.SLMEngine
import com.praxis.orbit.modelmanager.ModelInstallState
import com.praxis.orbit.modelmanager.ModelManager
import com.praxis.orbit.models.AppState
import com.praxis.orbit.models.InputMode
import com.praxis.orbit.models.ModelStatus
import com.praxis.orbit.models.OrbitScreen
import com.praxis.orbit.models.TaskActionType
import com.praxis.orbit.models.VoiceRecognitionState
import com.praxis.orbit.orchestrator.ActionOrchestrator
import com.praxis.orbit.orchestrator.ProposalStatus
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Unscoped Hilt dependency bundle injected into [OrbitViewModel].
 */
class OrbitViewModelDeps @Inject constructor(
    @MockEngine val slmEngine: SLMEngine,
    val textInputManager: TextInputManager,
    val voiceInputController: VoiceInputController,
    val modelManager: ModelManager,
    val actionOrchestrator: ActionOrchestrator,
    @ApplicationContext val appContext: Context,
    val brainRepository: BrainRepository,
    val ttsController: TextToSpeechController,
    val preferencesStore: UserPreferencesStore,
    val taskRepository: TaskRepository
)

/**
 * Central reactive state holder for Orbit UI, input modes, SLMEngine, and Option B ModelManager.
 */
@HiltViewModel
class OrbitViewModel(
    private val slmEngine: SLMEngine = MockSLMEngine(),
    private val textInputManager: TextInputManager = TextInputManager(),
    private val voiceInputController: VoiceInputController,
    private val modelManager: ModelManager? = null,
    private val actionOrchestrator: ActionOrchestrator = ActionOrchestrator(),
    private val appContext: Context? = null,
    private val brainRepository: BrainRepository? = null,
    private val ttsController: TextToSpeechController? = null,
    private val preferencesStore: UserPreferencesStore? = null,
    private val taskRepository: TaskRepository? = null
) : ViewModel() {

    @Inject
    constructor(deps: OrbitViewModelDeps) : this(
        slmEngine = deps.slmEngine,
        textInputManager = deps.textInputManager,
        voiceInputController = deps.voiceInputController,
        modelManager = deps.modelManager,
        actionOrchestrator = deps.actionOrchestrator,
        appContext = deps.appContext,
        brainRepository = deps.brainRepository,
        ttsController = deps.ttsController,
        preferencesStore = deps.preferencesStore,
        taskRepository = deps.taskRepository
    )

    private var activeEngine: SLMEngine = slmEngine
    private val dialogueFrameManager = DialogueFrameManager()
    private val contextManager = ContextManager()
    val processingStateManager = ProcessingStateManager()
    val backchannelManager = BackchannelManager()
    private val executedActionIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    private val _uiState = MutableStateFlow(
        AppState(
            activeEngineName = slmEngine.engineName,
            modelInstallState = modelManager?.state?.value
        )
    )
    val uiState: StateFlow<AppState> = _uiState.asStateFlow()

    private val liteRtModelDir: java.io.File?
        get() = appContext?.let { java.io.File(it.filesDir, "litert_gpu") }

    private val liteRtModelFile: java.io.File?
        get() = liteRtModelDir?.let { dir ->
            val desiredTier = com.praxis.orbit.modelmanager.Gemma4GpuTier.fromId(_uiState.value.preferredModelTier)
            com.praxis.orbit.modelmanager.LiteRtModelDownloader.activeModelFile(dir, desiredTier)
        }

    private val neuralEmbedder: com.praxis.orbit.memory.NeuralMiniLmEmbedder? =
        appContext?.let { com.praxis.orbit.memory.NeuralMiniLmEmbedder(it) }

    private val liteRtGpuEngine: com.praxis.orbit.intelligence.LiteRtGpuSLMEngine? =
        appContext?.let { ctx ->
            com.praxis.orbit.intelligence.LiteRtGpuSLMEngine(
                context = ctx,
                modelFileProvider = { liteRtModelFile },
                backendPreferenceProvider = {
                    runCatching {
                        com.praxis.orbit.intelligence.LiteRtBackendPreference.valueOf(_uiState.value.preferredBackend)
                    }.getOrDefault(com.praxis.orbit.intelligence.LiteRtBackendPreference.GPU)
                },
                speculativeDecodingProvider = { _uiState.value.speculativeDecodingEnabled }
            )
        }

    private val hybridOrchestrator: com.praxis.orbit.intelligence.HybridBrainOrchestrator? =
        liteRtGpuEngine?.let { gpu ->
            com.praxis.orbit.intelligence.HybridBrainOrchestrator(
                liteRtGpuEngine = gpu,
                syncProgressProvider = { _uiState.value.brainSyncProgressPct }
            )
        }

    private val callController: OrbitCallController? =
        if (appContext != null && ttsController != null && preferencesStore != null) {
            OrbitCallController(
                context = appContext,
                scope = viewModelScope,
                voiceInputController = voiceInputController,
                ttsController = ttsController,
                preferencesStore = preferencesStore,
                engineProvider = { hybridOrchestrator ?: activeEngine },
                brainRepository = brainRepository
            )
        } else {
            null
        }

    private val fallbackCallState = MutableStateFlow(OrbitCallState())
    val callState: StateFlow<OrbitCallState> = callController?.state ?: fallbackCallState.asStateFlow()

    private var downloadJob: Job? = null
    private var benchmarkJob: Job? = null
    private var backgroundedAtEpochMs: Long? = null
    private var initialLockApplied: Boolean = false
    private var initialOnboardingChecked: Boolean = false
    private var callEngineWarmupStarted = false
    private var initialBackgroundSyncTriggered: Boolean = false

    init {
        attachNeuralEmbedderIfReady()
        registerNightlyPaConsolidator()
        (voiceInputController as? com.praxis.orbit.input.HybridVoiceController)?.warmUpLiveVoice()
        (voiceInputController as? com.praxis.orbit.input.HybridVoiceController)?.onBargeInListener = {
            ttsController?.stop()
        }
        initializeEngine()
        observeModelManager()
        observePreferences()
        observeBackgroundBrainSync()
        refreshHybridStatus()
        observeTasks()
    }

    private fun observeTasks() {
        val repo = taskRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            repo.observeAllTasks().collect { taskList ->
                _uiState.update { it.copy(tasks = taskList) }
            }
        }
    }

    fun markTaskCompleted(taskId: Long, completed: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val newStatus = if (completed) "COMPLETED" else "PENDING"
            taskRepository?.updateTaskStatus(taskId, newStatus)
        }
    }

    fun deleteTask(taskId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            taskRepository?.deleteTask(taskId)
        }
    }

    fun updateTask(taskId: Long, title: String, dateIso: String?, startTime: String?) {
        viewModelScope.launch(Dispatchers.IO) {
            taskRepository?.updateTaskDetails(taskId, title, dateIso, startTime)
        }
    }

    fun addTask(title: String, dateIso: String?, startTime: String?) {
        viewModelScope.launch(Dispatchers.IO) {
            taskRepository?.saveTask(
                TaskEntity(
                    title = title,
                    dateIso = dateIso,
                    startTime = startTime,
                    durationMinutes = null,
                    actionType = "TASK_ONLY",
                    status = "PENDING",
                    createdAtEpochMs = System.currentTimeMillis()
                )
            )
        }
    }

    private fun registerNightlyPaConsolidator() {
        val engine = liteRtGpuEngine ?: return
        com.praxis.orbit.companion.CounterfactualNightWorker.registerConsolidator { prompt ->
            if (!engine.isModelAvailable()) return@registerConsolidator null
            if (!_uiState.value.liteRtTaskReady) return@registerConsolidator null
            runCatching {
                engine.converseStreaming(
                    userInput = prompt,
                    systemPersonaHint = "You are Orbit's quiet nightly PA synthesizer. Output strictly MORNING: and up to 3 FACT: lines. Be concise and practical.",
                    onToken = {}
                )
            }.getOrNull()
        }
    }

    private fun attachNeuralEmbedderIfReady() {
        val embedder = neuralEmbedder ?: return
        viewModelScope.launch(Dispatchers.IO) {
            if (embedder.initializeIfAvailable()) {
                com.praxis.orbit.memory.LocalSemanticEmbedder.attachNeuralDelegate(embedder)
            }
        }
    }

    private fun refreshHybridStatus() {
        val gpuReady = liteRtGpuEngine?.isModelAvailable() == true
        val sherpaReady = appContext?.let {
            com.praxis.orbit.input.SherpaAsrDownloader.isReady(
                com.praxis.orbit.input.SherpaAsrDownloader.asrDir(it.filesDir)
            )
        } ?: false
        val activeName = hybridOrchestrator?.engineName ?: activeEngine.engineName
        _uiState.update {
            it.copy(
                byokEnabled = false,
                byokKeySaved = false,
                liteRtTaskReady = gpuReady,
                sherpaAsrReady = sherpaReady,
                activeEngineName = activeName
            )
        }
    }

    private fun observeBackgroundBrainSync() {
        val ctx = appContext ?: return
        viewModelScope.launch {
            androidx.work.WorkManager.getInstance(ctx)
                .getWorkInfosForUniqueWorkFlow(com.praxis.orbit.modelmanager.BackgroundBrainSyncWorker.WORK_NAME)
                .collect { infos ->
                    val info = infos.firstOrNull()
                    if (info == null) {
                        _uiState.update { it.copy(brainSyncProgressPct = null, brainSyncStatusText = null) }
                        return@collect
                    }
                    when (info.state) {
                        androidx.work.WorkInfo.State.RUNNING -> {
                            val pct = info.progress.getInt(com.praxis.orbit.modelmanager.BackgroundBrainSyncWorker.KEY_PROGRESS, 0)
                            val msg = info.progress.getString(com.praxis.orbit.modelmanager.BackgroundBrainSyncWorker.KEY_STATUS)
                                ?: "Syncing deep brain: $pct%"
                            _uiState.update {
                                it.copy(
                                    brainSyncProgressPct = pct,
                                    brainSyncStatusText = msg,
                                    hybridStatusMessage = msg
                                )
                            }
                        }
                        androidx.work.WorkInfo.State.ENQUEUED -> {
                            _uiState.update {
                                it.copy(
                                    brainSyncProgressPct = it.brainSyncProgressPct ?: 0,
                                    brainSyncStatusText = if (it.allowBrainSyncOnCellular) {
                                        "Preparing private brain..."
                                    } else {
                                        "Waiting for Wi-Fi to sync deep brain..."
                                    }
                                )
                            }
                        }
                        androidx.work.WorkInfo.State.SUCCEEDED -> {
                            _uiState.update {
                                it.copy(
                                    brainSyncProgressPct = 100,
                                    brainSyncStatusText = "Private Brain Ready ✓",
                                    hybridStatusMessage = "Gemma 4 E4B private brain & offline voice ready ✓"
                                )
                            }
                            withContext(Dispatchers.IO) {
                                if (neuralEmbedder?.initializeIfAvailable() == true) {
                                    com.praxis.orbit.memory.LocalSemanticEmbedder.attachNeuralDelegate(neuralEmbedder)
                                }
                                ttsController?.warmupNeuralTtsIfReady()
                                liteRtGpuEngine?.initialize()
                            }
                            refreshHybridStatus()
                        }
                        androidx.work.WorkInfo.State.FAILED -> {
                            val err = info.outputData.getString(com.praxis.orbit.modelmanager.BackgroundBrainSyncWorker.KEY_STATUS)
                                ?: "Brain sync paused until Wi-Fi is available."
                            _uiState.update {
                                it.copy(
                                    brainSyncProgressPct = null,
                                    brainSyncStatusText = err,
                                    hybridStatusMessage = err
                                )
                            }
                        }
                        else -> {
                            _uiState.update { it.copy(brainSyncProgressPct = null, brainSyncStatusText = null) }
                        }
                    }
                }
        }
    }

    fun onDownloadSherpaOfflineVoice() {
        val ctx = appContext ?: return
        viewModelScope.launch {
            preferencesStore?.setStrictOfflineMode(false)
            _uiState.update { it.copy(hybridStatusMessage = "Downloading accurate offline voice (72 MB Zipformer)...") }
            val result = com.praxis.orbit.input.SherpaAsrDownloader.downloadZipformerEn(
                rootDir = com.praxis.orbit.input.SherpaAsrDownloader.asrDir(ctx.filesDir)
            ) { progress ->
                _uiState.update { it.copy(hybridStatusMessage = progress) }
            }
            refreshHybridStatus()
            result.fold(
                onSuccess = {
                    _uiState.update {
                        it.copy(hybridStatusMessage = "Accurate offline voice (Sherpa-ONNX Zipformer) is active!")
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(hybridStatusMessage = "Offline voice download failed: ${err.message ?: "network error"}")
                    }
                }
            )
        }
    }

    fun onSelectBackendPreference(backendName: String) {
        val valid = runCatching {
            com.praxis.orbit.intelligence.LiteRtBackendPreference.valueOf(backendName)
        }.getOrDefault(com.praxis.orbit.intelligence.LiteRtBackendPreference.GPU)
        _uiState.update {
            it.copy(
                preferredBackend = valid.name,
                hybridStatusMessage = "Switching compute backend to ${valid.label}..."
            )
        }
        viewModelScope.launch {
            preferencesStore?.setPreferredBackend(valid.name)
            val ok = if (liteRtGpuEngine?.isModelAvailable() == true) {
                withContext(Dispatchers.IO) { liteRtGpuEngine.initialize() }
            } else true
            refreshHybridStatus()
            _uiState.update {
                it.copy(
                    hybridStatusMessage = if (ok) {
                        "Compute backend ready: ${liteRtGpuEngine?.engineName ?: valid.label}"
                    } else {
                        "Could not initialize ${valid.label} — check OrbitEval logs."
                    }
                )
            }
        }
    }

    fun onToggleSpeculativeDecoding(enabled: Boolean) {
        _uiState.update {
            it.copy(
                speculativeDecodingEnabled = enabled,
                hybridStatusMessage = if (enabled) {
                    "Speculative decoding requested (experimental; depends on device LiteRT-LM support)."
                } else {
                    "Speculative decoding turned off."
                }
            )
        }
        viewModelScope.launch {
            preferencesStore?.setSpeculativeDecodingEnabled(enabled)
            if (liteRtGpuEngine?.isModelAvailable() == true) {
                withContext(Dispatchers.IO) { liteRtGpuEngine.initialize() }
            }
            refreshHybridStatus()
        }
    }

    fun onSelectModelTier(tierName: String) {
        val tier = com.praxis.orbit.modelmanager.Gemma4GpuTier.fromId(tierName)
        val dir = liteRtModelDir
        val alreadyInstalled = dir != null && com.praxis.orbit.modelmanager.LiteRtModelDownloader.hasTierInstalled(dir, tier)
        _uiState.update {
            it.copy(
                preferredModelTier = tier.name,
                hybridStatusMessage = if (alreadyInstalled) {
                    "Selected ${tier.shortLabel} (already on device)."
                } else {
                    "Selected ${tier.shortLabel} — tap Sync Private Brain to download (${tier.displayName})."
                }
            )
        }
        viewModelScope.launch {
            preferencesStore?.setPreferredModelTier(tier.name)
            if (alreadyInstalled) {
                withContext(Dispatchers.IO) { liteRtGpuEngine?.initialize() }
                refreshHybridStatus()
            }
        }
    }

    fun onDownloadGemma4Gpu(tier: com.praxis.orbit.modelmanager.Gemma4GpuTier = com.praxis.orbit.modelmanager.Gemma4GpuTier.fromId(_uiState.value.preferredModelTier)) {
        val dir = liteRtModelDir ?: return
        viewModelScope.launch {
            preferencesStore?.setStrictOfflineMode(false)
            _uiState.update { it.copy(hybridStatusMessage = "Releasing current GPU model before downloading ${tier.displayName}...") }
            withContext(Dispatchers.IO) { liteRtGpuEngine?.release() }
            _uiState.update { it.copy(hybridStatusMessage = "Starting 1-click download for ${tier.displayName}...") }
            val result = com.praxis.orbit.modelmanager.LiteRtModelDownloader.downloadGemma4Gpu(
                rootDir = dir,
                tier = tier
            ) { progress ->
                _uiState.update { it.copy(hybridStatusMessage = progress) }
            }
            result.fold(
                onSuccess = {
                    _uiState.update { it.copy(hybridStatusMessage = "Initializing ${tier.displayName} on phone GPU...") }
                    val ok = liteRtGpuEngine?.initialize() == true
                    if (ok) {
                        modelManager?.deleteModel()
                        refreshHybridStatus()
                        _uiState.update {
                            it.copy(
                                modelStatus = ModelStatus.READY,
                                hybridStatusMessage = "${tier.displayName} active on GPU!"
                            )
                        }
                    } else {
                        _uiState.update {
                            it.copy(hybridStatusMessage = "Downloaded ${tier.displayName}, but GPU init failed. Check OrbitEval logs.")
                        }
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(hybridStatusMessage = "Download failed: ${err.message ?: "network error"}")
                    }
                }
            )
        }
    }

    fun onImportLiteRtTaskModel(uri: android.net.Uri) {
        val ctx = appContext ?: return
        val dest = liteRtModelFile ?: return
        _uiState.update { it.copy(hybridStatusMessage = "Importing Local GPU .task model...") }
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    dest.parentFile?.mkdirs()
                    val tmp = java.io.File(dest.parentFile, "${dest.name}.tmp")
                    ctx.contentResolver.openInputStream(uri)?.use { input ->
                        java.io.FileOutputStream(tmp).use { output ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val r = input.read(buf)
                                if (r <= 0) break
                                output.write(buf, 0, r)
                            }
                            output.flush()
                        }
                    } ?: error("Could not read selected .task file.")
                    if (dest.exists()) dest.delete()
                    if (!tmp.renameTo(dest)) {
                        tmp.copyTo(dest, overwrite = true)
                        tmp.delete()
                    }
                    dest
                }
            }
            res.fold(
                onSuccess = {
                    val gpuOk = liteRtGpuEngine?.initialize() == true
                    if (gpuOk) {
                        modelManager?.deleteModel()
                        refreshHybridStatus()
                        _uiState.update {
                            it.copy(hybridStatusMessage = "Local GPU LiteRT-LM active!")
                        }
                    } else {
                        _uiState.update {
                            it.copy(hybridStatusMessage = "Imported .task file, but GPU init failed — kept existing model safe.")
                        }
                    }
                },
                onFailure = { err ->
                    _uiState.update { it.copy(hybridStatusMessage = "Import failed: ${err.message ?: "error"}") }
                }
            )
        }
    }

    private fun observePreferences() {
        val store = preferencesStore ?: return
        val ctx = appContext ?: return
        viewModelScope.launch {
            store.preferencesFlow.collect { prefs ->
                val canLock = prefs.biometricLockEnabled && VaultSecurityManager.canUseBiometricOrDeviceCredential(ctx)
                _uiState.update { state ->
                    val shouldInitialLock = !initialLockApplied && canLock
                    if (shouldInitialLock) initialLockApplied = true
                    val shouldRouteOnboarding = !initialOnboardingChecked
                    if (shouldOnboardingRouteCheck(shouldRouteOnboarding)) {
                        initialOnboardingChecked = true
                    }
                    val nextScreen = if (shouldRouteOnboarding && !prefs.hasCompletedOnboarding && state.currentScreen == OrbitScreen.Home) {
                        OrbitScreen.Onboarding
                    } else {
                        state.currentScreen
                    }
                    state.copy(
                        currentScreen = nextScreen,
                        biometricLockEnabled = prefs.biometricLockEnabled,
                        isVaultLocked = if (shouldInitialLock) true else if (!canLock) false else state.isVaultLocked,
                        userName = prefs.userName,
                        hasCompletedOnboarding = prefs.hasCompletedOnboarding,
                        strictOfflineMode = prefs.strictOfflineMode,
                        scheduledCallsEnabled = prefs.scheduledCallsEnabled,
                        morningCallHour = prefs.morningCallHour,
                        morningCallMinute = prefs.morningCallMinute,
                        preferredBackend = prefs.preferredBackend,
                        speculativeDecodingEnabled = prefs.speculativeDecodingEnabled,
                        preferredModelTier = prefs.preferredModelTier
                    )
                }
                // The call controller uses the hybrid engine, not the default slmEngine.
                // Load only an installed model, after backend preferences are available.
                if (!callEngineWarmupStarted && liteRtGpuEngine?.isModelAvailable() == true) {
                    callEngineWarmupStarted = true
                    viewModelScope.launch(Dispatchers.IO) {
                        liteRtGpuEngine.initialize()
                    }
                }
                val sileroReady = com.praxis.orbit.input.SherpaAsrDownloader.hasSileroVad(
                    com.praxis.orbit.input.SherpaAsrDownloader.asrDir(ctx.filesDir)
                )
                val embedderReady = com.praxis.orbit.memory.NeuralMiniLmEmbedder.isReady(
                    com.praxis.orbit.memory.NeuralMiniLmEmbedder.embedderDir(ctx.filesDir)
                )
                val neuralTtsReady = com.praxis.orbit.voice.SherpaNeuralTtsEngine.isReady(
                    com.praxis.orbit.voice.SherpaNeuralTtsEngine.ttsDir(ctx.filesDir)
                )
                if (prefs.hasCompletedOnboarding &&
                    !prefs.strictOfflineMode &&
                    !initialBackgroundSyncTriggered &&
                    (!_uiState.value.liteRtTaskReady || !_uiState.value.sherpaAsrReady || !sileroReady || !embedderReady || !neuralTtsReady)
                ) {
                    initialBackgroundSyncTriggered = true
                    com.praxis.orbit.modelmanager.BackgroundBrainSyncWorker.enqueue(
                        ctx,
                        allowCellular = _uiState.value.allowBrainSyncOnCellular
                    )
                }
            }
        }
    }

    private fun shouldOnboardingRouteCheck(firstCheck: Boolean): Boolean = firstCheck

    fun onUnlockVaultSucceeded() {
        backgroundedAtEpochMs = null
        _uiState.update { it.copy(isVaultLocked = false, vaultLockError = null) }
    }

    fun onUnlockVaultFailed(message: String) {
        _uiState.update { it.copy(vaultLockError = message) }
    }

    fun onAppBackgrounded(nowEpochMs: Long = System.currentTimeMillis()) {
        if (backgroundedAtEpochMs == null) {
            backgroundedAtEpochMs = nowEpochMs
        }
    }

    fun onAppForegrounded(nowEpochMs: Long = System.currentTimeMillis()) {
        val ctx = appContext ?: return
        val prefsEnabled = _uiState.value.biometricLockEnabled
        if (prefsEnabled &&
            VaultSecurityManager.canUseBiometricOrDeviceCredential(ctx) &&
            VaultSecurityManager.shouldRelockAfterBackground(backgroundedAtEpochMs, nowEpochMs)
        ) {
            _uiState.update { it.copy(isVaultLocked = true, vaultLockError = null) }
        }
        backgroundedAtEpochMs = null
    }

    private fun observeModelManager() {
        val manager = modelManager ?: return
        viewModelScope.launch {
            manager.refreshState()
        }
        viewModelScope.launch {
            manager.state.collect { installState ->
                _uiState.update { it.copy(modelInstallState = installState) }
                if (installState !is ModelInstallState.Installed && activeEngine !== slmEngine) {
                    activeEngine = slmEngine
                    _uiState.update {
                        it.copy(
                            modelStatus = ModelStatus.MOCK_READY,
                            activeEngineName = slmEngine.engineName
                        )
                    }
                }
            }
        }
    }

    private fun initializeEngine() {
        _uiState.update { it.copy(modelStatus = ModelStatus.INITIALIZING) }
        viewModelScope.launch {
            val ok = try {
                slmEngine.initialize()
            } catch (_: Exception) {
                false
            }
            _uiState.update { state ->
                state.copy(
                    modelStatus = when {
                        !ok -> ModelStatus.ERROR
                        slmEngine.isMock -> ModelStatus.MOCK_READY
                        else -> ModelStatus.READY
                    },
                    activeEngineName = slmEngine.engineName
                )
            }
        }
    }

    fun onSelectTextMode() {
        if (_uiState.value.voiceState == VoiceRecognitionState.LISTENING) {
            voiceInputController.stopListening()
        }
        _uiState.update {
            it.copy(
                inputMode = InputMode.TEXT,
                voiceState = VoiceRecognitionState.IDLE,
                partialTranscript = "",
                errorMessage = null
            )
        }
    }

    fun onInputTextChanged(rawText: String) {
        val clamped = textInputManager.clampLength(rawText)
        _uiState.update {
            it.copy(
                inputText = clamped,
                errorMessage = null
            )
        }
    }

    fun onClearInput() {
        _uiState.update {
            it.copy(
                inputText = "",
                partialTranscript = "",
                lastFinalAlternatives = emptyList(),
                lastFinalConfidence = null,
                errorMessage = null,
                voiceStatusMessage = null
            )
        }
    }

    fun onMicPermissionResult(granted: Boolean, shouldShowRationale: Boolean) {
        _uiState.update {
            it.copy(
                micPermissionGranted = granted,
                micPermissionRationaleNeeded = !granted && shouldShowRationale,
                voiceState = if (granted) VoiceRecognitionState.IDLE else VoiceRecognitionState.PERMISSION_DENIED,
                voiceStatusMessage = if (granted) {
                    null
                } else {
                    "Microphone permission was denied. You can continue using text input."
                },
                inputMode = if (granted) it.inputMode else InputMode.TEXT
            )
        }
        if (granted) {
            startVoiceCapture()
        }
    }

    fun startVoiceCapture() {
        ttsController?.stop()
        _uiState.update {
            it.copy(
                inputMode = InputMode.VOICE,
                micPermissionGranted = true,
                micPermissionRationaleNeeded = false,
                partialTranscript = "",
                voiceAmplitude = 0.08f,
                voiceStatusMessage = "Checking on-device speech recognition...",
                errorMessage = null
            )
        }

        val rmsListener: (Float) -> Unit = { rmsDb ->
            _uiState.update { it.copy(voiceAmplitude = (rmsDb / 10f).coerceIn(0.05f, 1f)) }
        }
        (voiceInputController as? com.praxis.orbit.input.HybridVoiceController)?.let { hybrid ->
            hybrid.inCallMode = false
            hybrid.onRmsChangedListener = rmsListener
            hybrid.onBargeInListener = { stopOrbSpeech() }
        }
        (voiceInputController as? com.praxis.orbit.input.SherpaStreamingVoiceController)?.onRmsChangedListener = rmsListener
        (voiceInputController as? com.praxis.orbit.input.SpeechInputManager)?.onRmsChangedListener = rmsListener

        voiceInputController.startListening { event ->
            when (event) {
                is VoiceEvent.ListeningStarted -> {
                    _uiState.update {
                        it.copy(
                            voiceState = VoiceRecognitionState.LISTENING,
                            voiceStatusMessage = "Listening on-device... speak your tasks."
                        )
                    }
                }

                is VoiceEvent.PartialTranscript -> {
                    _uiState.update {
                        it.copy(
                            voiceState = VoiceRecognitionState.LISTENING,
                            partialTranscript = textInputManager.clampLength(event.text)
                        )
                    }
                }

                is VoiceEvent.Processing -> {
                    _uiState.update {
                        it.copy(
                            voiceState = VoiceRecognitionState.PROCESSING,
                            voiceStatusMessage = "Understanding your speech..."
                        )
                    }
                }

                is VoiceEvent.FinalTranscript -> {
                    _uiState.update { state ->
                        val beams = event.alternatives.ifEmpty { listOf(event.text) }
                        val normalizedVoice = VoiceTranscriptNormalizer.normalizeFromBeams(beams)
                        val combined = listOf(state.inputText.trim(), normalizedVoice)
                            .filter { it.isNotEmpty() }
                            .joinToString(" ")
                        state.copy(
                            inputText = textInputManager.clampLength(combined),
                            partialTranscript = "",
                            lastFinalAlternatives = beams,
                            lastFinalConfidence = event.confidence,
                            voiceAmplitude = 0f,
                            voiceState = VoiceRecognitionState.IDLE,
                            voiceStatusMessage = "Speech captured locally."
                        )
                    }
                    onSubmitInput()
                }

                is VoiceEvent.OfflineUnavailable -> {
                    _uiState.update {
                        it.copy(
                            inputMode = InputMode.TEXT,
                            voiceState = VoiceRecognitionState.UNAVAILABLE_OFFLINE,
                            voiceStatusMessage = event.message,
                            voiceAmplitude = 0f,
                            partialTranscript = ""
                        )
                    }
                }

                is VoiceEvent.Error -> {
                    _uiState.update {
                        it.copy(
                            voiceState = VoiceRecognitionState.ERROR,
                            voiceStatusMessage = event.message,
                            voiceAmplitude = 0f,
                            partialTranscript = ""
                        )
                    }
                }

                is VoiceEvent.Stopped -> {
                    _uiState.update { state ->
                        if (state.voiceState == VoiceRecognitionState.LISTENING ||
                            state.voiceState == VoiceRecognitionState.PROCESSING
                        ) {
                            val salvaged = state.partialTranscript.trim()
                            val combinedInput = if (state.inputText.isBlank() && salvaged.isNotEmpty()) {
                                VoiceTranscriptNormalizer.normalize(salvaged)
                            } else {
                                state.inputText
                            }
                            state.copy(
                                inputText = textInputManager.clampLength(combinedInput),
                                voiceState = VoiceRecognitionState.IDLE,
                                partialTranscript = "",
                                voiceAmplitude = 0f,
                                voiceStatusMessage = null
                            )
                        } else {
                            state.copy(voiceAmplitude = 0f)
                        }
                    }
                }
            }
        }
    }

    fun onStopVoiceCapture() {
        voiceInputController.stopListening()
    }

    private fun trace(msg: String) {
        if (BuildConfig.DEBUG) {
            runCatching { android.util.Log.d("OrbitTrace", msg) }
        }
    }

    fun onSubmitInput() {
        val currentState = _uiState.value
        if (currentState.isUnderstanding) {
            trace("onSubmitInput ignored: already understanding")
            return
        }

        val candidate = currentState.previewText
        trace("onSubmitInput: candidate='$candidate' engine=${activeEngine.engineName}")
        when (val validation = textInputManager.validate(candidate)) {
            is PromptValidation.EmptyOrInvalid -> {
                trace("onSubmitInput validation failed: ${validation.message}")
                _uiState.update { it.copy(errorMessage = validation.message) }
            }

            is PromptValidation.Ready -> {
                trace("onSubmitInput validated: '${validation.text}'")
                processingStateManager.transitionTo(ProcessingState.UNDERSTANDING_REQUEST)
                _uiState.update {
                    it.copy(
                        inputText = validation.text,
                        partialTranscript = "",
                        isUnderstanding = true,
                        processingState = ProcessingState.UNDERSTANDING_REQUEST,
                        processingMessage = ProcessingMessageResolver.resolveMessage(ProcessingState.UNDERSTANDING_REQUEST),
                        errorMessage = null
                    )
                }
                viewModelScope.launch {
                    try {
                        val sessionId = "default-session"
                        val brainDao = appContext?.let { withContext(Dispatchers.IO) { TaskDatabase.getInstance(it).brainDao() } }
                        val recentTurns = if (brainDao != null) {
                            withContext(Dispatchers.IO) {
                                brainDao.getRecentTurnsDesc(sessionId, 6)
                            }
                        } else {
                            emptyList()
                        }
                        val historyForChat = contextManager.formatBoundedTurns(recentTurns)
                        val resolvedInput = contextManager.resolveInputWithTurns(validation.text, recentTurns)

                        val now = System.currentTimeMillis()
                        val turnMood = MoodDetector.detect(validation.text)
                        if (brainDao != null) {
                            processingStateManager.transitionTo(ProcessingState.SAVING_CHANGES)
                            _uiState.update {
                                it.copy(
                                    processingState = ProcessingState.SAVING_CHANGES,
                                    processingMessage = ProcessingMessageResolver.resolveMessage(ProcessingState.SAVING_CHANGES)
                                )
                            }
                            withContext(Dispatchers.IO) {
                                brainDao.upsertSessionCascadeSafe(
                                    BrainSession(
                                        id = sessionId,
                                        channel = BrainSessionChannel.CHAT,
                                        title = "Orbit Chat",
                                        summaryText = "Chat: ${validation.text.take(110)}",
                                        startMood = turnMood.name,
                                        endMood = turnMood.name,
                                        emotionalIntensity = kotlin.math.abs(AutoGraphLinker.moodToValence(turnMood)),
                                        startedAt = now,
                                        endedAt = now
                                    )
                                )
                                brainDao.insertTurn(
                                    BrainSessionTurn(
                                        sessionId = sessionId,
                                        role = "user",
                                        content = validation.text,
                                        detectedMood = turnMood.name,
                                        timestamp = now
                                    )
                                )
                                brainDao.pruneOldTurns(keepLatest = 300)
                                // Automatic Cognitive Graph Linking: entities, INT8 embeddings, valence & real graph edges!
                                AutoGraphLinker.processUtterance(
                                    text = validation.text,
                                    sessionId = sessionId,
                                    brainDao = brainDao,
                                    now = now
                                )
                            }
                        }

                        val currentUserName = if (preferencesStore != null && appContext != null) {
                            runCatching { preferencesStore.preferencesFlow.first().userName }.getOrDefault("Friend")
                        } else {
                            "Friend"
                        }
                        val chiefOfStaff = OrbitChiefOfStaff(
                            actionOrchestrator = actionOrchestrator,
                            brainDao = brainDao,
                            appContext = appContext,
                            dialogueFrameManager = dialogueFrameManager,
                            userName = currentUserName
                        )
                        val turnId = "turn_${System.currentTimeMillis()}"
                        val inferenceStartMs = System.currentTimeMillis()
                        when (
                            val turnResult = chiefOfStaff.handleTurn(
                                rawUserInput = validation.text,
                                resolvedInputForAction = resolvedInput,
                                slmEngine = activeEngine,
                                conversationHistory = historyForChat,
                                sessionId = sessionId
                            )
                        ) {
                            is ChiefOfStaffResult.ConversationReply -> {
                                val inferenceMs = System.currentTimeMillis() - inferenceStartMs
                                trace("ChiefOfStaff -> ConversationReply (${inferenceMs}ms): '${turnResult.reply.take(100)}'")
                                appContext?.let { ctx ->
                                    OrbitTelemetryLogger.logTurn(
                                        ctx,
                                        OrbitTurnTelemetry(
                                            sessionId = sessionId,
                                            turnId = turnId,
                                            inputMode = currentState.inputMode.name,
                                            modelName = activeEngine.engineName,
                                            inferenceMs = inferenceMs,
                                            intent = "CONVERSATION",
                                            parseValid = true
                                        )
                                    )
                                }
                                brainDao?.insertTurn(
                                    BrainSessionTurn(
                                        sessionId = sessionId,
                                        role = "assistant",
                                        content = turnResult.reply,
                                        intent = "CONVERSATION",
                                        timestamp = System.currentTimeMillis()
                                    )
                                )
                                appContext?.let { ctx ->
                                    val voiceEnabled = (preferencesStore ?: UserPreferencesStore(ctx)).preferencesFlow.first().voiceFeedbackEnabled
                                    if (voiceEnabled) {
                                        ttsController?.speak(turnResult.reply)
                                    }
                                }
                                processingStateManager.reset()
                                _uiState.update {
                                    it.copy(
                                        isUnderstanding = false,
                                        inputText = "",
                                        errorMessage = null,
                                        processingState = ProcessingState.IDLE,
                                        processingMessage = null
                                    )
                                }
                            }

                            is ChiefOfStaffResult.ActionProposals -> {
                                val inferenceMs = System.currentTimeMillis() - inferenceStartMs
                                val response = turnResult.response
                                val proposals = turnResult.proposals
                                val spokenSummary = turnResult.spokenSummary
                                trace("ChiefOfStaff -> ActionProposals (${inferenceMs}ms) count=${proposals.size} types=${proposals.map { "${it.task.actionType}:${it.resolvedDate}:${it.resolvedStartTime}:missing=${it.missingFields}" }}")
                                appContext?.let { ctx ->
                                    val first = proposals.firstOrNull()
                                    OrbitTelemetryLogger.logTurn(
                                        ctx,
                                        OrbitTurnTelemetry(
                                            sessionId = sessionId,
                                            turnId = turnId,
                                            inputMode = currentState.inputMode.name,
                                            modelName = activeEngine.engineName,
                                            inferenceMs = inferenceMs,
                                            intent = response.intent.name,
                                            actionType = first?.task?.actionType?.name,
                                            parseValid = true,
                                            missingFields = first?.missingFields ?: emptyList()
                                        )
                                    )
                                }
                                brainDao?.insertTurn(
                                    BrainSessionTurn(
                                        sessionId = sessionId,
                                        role = "assistant",
                                        content = spokenSummary,
                                        intent = response.intent.name,
                                        timestamp = System.currentTimeMillis()
                                    )
                                )
                                appContext?.let { ctx ->
                                    val voiceEnabled = (preferencesStore ?: UserPreferencesStore(ctx)).preferencesFlow.first().voiceFeedbackEnabled
                                    if (voiceEnabled) {
                                        ttsController?.speak(spokenSummary)
                                    }
                                }
                                processingStateManager.reset()
                                _uiState.update {
                                    it.copy(
                                        isUnderstanding = false,
                                        inputText = "",
                                        lastTaskResponse = response,
                                        proposedActions = proposals,
                                        actionStatusMessage = null,
                                        processingState = ProcessingState.IDLE,
                                        processingMessage = null,
                                        currentScreen = OrbitScreen.TaskPreview
                                    )
                                }
                            }
                        }
                    } catch (ex: Exception) {
                        processingStateManager.transitionTo(ProcessingState.FAILED)
                        _uiState.update {
                            it.copy(
                                isUnderstanding = false,
                                errorMessage = "Unable to analyze input: ${ex.message ?: "unexpected error"}",
                                processingState = ProcessingState.FAILED,
                                processingMessage = "Unable to complete request"
                            )
                        }
                    }
                }
            }
        }
    }

    fun onEditProposal(
        index: Int,
        newTitle: String,
        newRawDateText: String?,
        newStartTime: String?
    ) {
        val target = _uiState.value.proposedActions.getOrNull(index) ?: return
        viewModelScope.launch {
            val updated = actionOrchestrator.updateProposal(
                existing = target,
                newTitle = newTitle,
                newRawDateText = newRawDateText,
                newStartTime = newStartTime
            )
            updateProposalAt(index, updated, "Updated \"${updated.task.title}\".")
        }
    }

    fun onApproveProposal(index: Int) {
        val target = _uiState.value.proposedActions.getOrNull(index) ?: return
        when (val gate = actionOrchestrator.evaluateExecutionGate(target, userApproved = true)) {
            is com.praxis.orbit.orchestrator.PolicyDecision.NeedsClarification -> {
                updateProposalAt(index, target.copy(policyNote = gate.reason), gate.reason)
                return
            }
            is com.praxis.orbit.orchestrator.PolicyDecision.Denied -> {
                updateProposalAt(index, target.copy(policyNote = gate.reason), gate.reason)
                return
            }
            is com.praxis.orbit.orchestrator.PolicyDecision.ApprovedForPrompt -> Unit
        }
        when (target.task.actionType) {
            TaskActionType.CALENDAR_EVENT -> onLaunchCalendar(index)
            TaskActionType.ALARM -> onLaunchAlarm(index)
            TaskActionType.TASK_ONLY -> {
                viewModelScope.launch {
                    val updated = actionOrchestrator.recordDecision(target, ProposalStatus.EXECUTED)
                    var scheduledDelayMin: Long? = null
                    appContext?.let { ctx ->
                        scheduledDelayMin = TaskReminderScheduler.scheduleFor(
                            context = ctx,
                            title = target.task.title,
                            body = "Orbit reminder: ${target.task.title}",
                            targetDate = target.resolvedDate,
                            targetTime = target.resolvedStartTime
                        )
                    }
                    val detail = if (target.resolvedStartTime != null) {
                        "Scheduled reminder \"${target.task.title}\" for ${target.resolvedStartTime} (in ~${scheduledDelayMin ?: 15} min)."
                    } else {
                        "Saved \"${target.task.title}\" & scheduled local reminder."
                    }
                    trace("onApproveProposal[$index] TASK_ONLY -> $detail")
                    updateProposalAt(index, updated, detail)
                }
            }
        }
    }

    fun onLaunchCalendar(index: Int) {
        val target = _uiState.value.proposedActions.getOrNull(index) ?: return
        when (val gate = actionOrchestrator.evaluateExecutionGate(target, userApproved = true)) {
            is com.praxis.orbit.orchestrator.PolicyDecision.NeedsClarification -> {
                updateProposalAt(index, target.copy(policyNote = gate.reason), gate.reason)
                return
            }
            is com.praxis.orbit.orchestrator.PolicyDecision.Denied -> {
                updateProposalAt(index, target.copy(policyNote = gate.reason), gate.reason)
                return
            }
            is com.praxis.orbit.orchestrator.PolicyDecision.ApprovedForPrompt -> Unit
        }
        trace("onLaunchCalendar[$index]: title='${target.task.title}' date=${target.resolvedDate} time=${target.resolvedStartTime}")
        viewModelScope.launch {
            var updated = actionOrchestrator.recordDecision(target, ProposalStatus.APPROVED)
            val ctx = appContext
            val msg = if (ctx != null) {
                when (val res = withContext(Dispatchers.IO) { CalendarAdapter.launchInsertEvent(ctx, updated) }) {
                    is ActionExecutionResult.Launched -> {
                        trace("onLaunchCalendar[$index] -> Launched: ${res.message}")
                        if (res.directWriteCompleted) {
                            updated = actionOrchestrator.recordDecision(updated, ProposalStatus.EXECUTED)
                        }
                        res.message
                    }
                    is ActionExecutionResult.Unavailable -> {
                        trace("onLaunchCalendar[$index] -> Unavailable: ${res.reason}")
                        updated = actionOrchestrator.recordExecutionFailure(updated, res.reason)
                        res.reason
                    }
                }
            } else {
                "Approved \"${target.task.title}\"."
            }
            updateProposalAt(index, updated, msg)
        }
    }

    fun onLaunchAlarm(index: Int) {
        val target = _uiState.value.proposedActions.getOrNull(index) ?: return
        if (target.status == ProposalStatus.EXECUTED || executedActionIds.contains(target.actionId)) {
            trace("onLaunchAlarm[$index] ignored: actionId=${target.actionId} already executed.")
            return
        }
        executedActionIds.add(target.actionId)

        when (val gate = actionOrchestrator.evaluateExecutionGate(target, userApproved = true)) {
            is com.praxis.orbit.orchestrator.PolicyDecision.NeedsClarification -> {
                executedActionIds.remove(target.actionId)
                updateProposalAt(index, target.copy(policyNote = gate.reason), gate.reason)
                return
            }
            is com.praxis.orbit.orchestrator.PolicyDecision.Denied -> {
                executedActionIds.remove(target.actionId)
                updateProposalAt(index, target.copy(policyNote = gate.reason), gate.reason)
                return
            }
            is com.praxis.orbit.orchestrator.PolicyDecision.ApprovedForPrompt -> Unit
        }
        trace("onLaunchAlarm[$index]: title='${target.task.title}' date=${target.resolvedDate} time=${target.resolvedStartTime}")
        viewModelScope.launch {
            var updated = actionOrchestrator.recordDecision(target, ProposalStatus.APPROVED)
            val ctx = appContext
            val msg = if (ctx != null) {
                when (val res = AlarmAdapter.launchSetAlarm(ctx, updated)) {
                    is ActionExecutionResult.Launched -> {
                        trace("onLaunchAlarm[$index] -> Launched: ${res.message}")
                        updated = actionOrchestrator.recordDecision(updated, ProposalStatus.EXECUTED)
                        res.message
                    }
                    is ActionExecutionResult.Unavailable -> {
                        trace("onLaunchAlarm[$index] -> Unavailable: ${res.reason}")
                        executedActionIds.remove(target.actionId)
                        updated = actionOrchestrator.recordExecutionFailure(updated, res.reason)
                        res.reason
                    }
                }
            } else {
                "Approved \"${target.task.title}\"."
            }
            updateProposalAt(index, updated, msg)
        }
    }

    private fun updateProposalAt(index: Int, updated: com.praxis.orbit.orchestrator.ProposedTaskAction, msg: String) {
        _uiState.update { state ->
            val nextList = state.proposedActions.toMutableList().apply {
                if (index in indices) this[index] = updated
            }
            state.copy(proposedActions = nextList, actionStatusMessage = msg)
        }
    }

    fun onRejectProposal(index: Int) {
        val list = _uiState.value.proposedActions
        val target = list.getOrNull(index) ?: return
        viewModelScope.launch {
            val updated = actionOrchestrator.recordDecision(target, ProposalStatus.REJECTED)
            _uiState.update { state ->
                val nextList = state.proposedActions.toMutableList().apply {
                    if (index in indices) this[index] = updated
                }
                state.copy(
                    proposedActions = nextList,
                    actionStatusMessage = "Rejected \"${target.task.title}\"."
                )
            }
        }
    }

    fun onNavigateHome() {
        _uiState.update { it.copy(currentScreen = OrbitScreen.Home) }
    }

    fun onOpenBrainPrivacy() {
        refreshHybridStatus()
        _uiState.update { it.copy(currentScreen = OrbitScreen.BrainPrivacy) }
    }

    fun onCompleteOnboarding(
        name: String,
        scheduledCallsEnabled: Boolean,
        morningHour: Int,
        morningMinute: Int
    ) {
        viewModelScope.launch {
            preferencesStore?.apply {
                setUserName(name)
                setScheduledCallsEnabled(scheduledCallsEnabled)
                setMorningCallTime(morningHour, morningMinute)
                setOnboardingCompleted(true)
            }
            appContext?.let { ctx ->
                com.praxis.orbit.call.OrbitCallScheduler.syncDailySchedulesAsync(ctx)
                if (!_uiState.value.strictOfflineMode && (!_uiState.value.liteRtTaskReady || !_uiState.value.sherpaAsrReady)) {
                    initialBackgroundSyncTriggered = true
                    com.praxis.orbit.modelmanager.BackgroundBrainSyncWorker.enqueue(
                        ctx,
                        allowCellular = _uiState.value.allowBrainSyncOnCellular
                    )
                }
            }
            _uiState.update {
                it.copy(
                    hasCompletedOnboarding = true,
                    userName = name.trim().ifBlank { "Friend" },
                    currentScreen = OrbitScreen.Home
                )
            }
        }
    }

    fun onToggleStrictOffline(enabled: Boolean) {
        viewModelScope.launch {
            preferencesStore?.setStrictOfflineMode(enabled)
            appContext?.let { ctx ->
                if (enabled) {
                    com.praxis.orbit.modelmanager.BackgroundBrainSyncWorker.cancel(ctx)
                } else if (!_uiState.value.liteRtTaskReady || !_uiState.value.sherpaAsrReady) {
                    com.praxis.orbit.modelmanager.BackgroundBrainSyncWorker.enqueue(
                        ctx,
                        allowCellular = _uiState.value.allowBrainSyncOnCellular
                    )
                }
            }
            _uiState.update {
                it.copy(
                    strictOfflineMode = enabled,
                    hybridStatusMessage = if (enabled) {
                        "Strict Offline Voice is ON — 100% airplane-safe local Whisper active."
                    } else {
                        "Fast streaming speech primary with automatic offline Whisper fallback."
                    }
                )
            }
        }
    }

    fun onToggleAllowBrainSyncOnCellular(allow: Boolean) {
        _uiState.update { it.copy(allowBrainSyncOnCellular = allow) }
        appContext?.let { ctx ->
            if (!_uiState.value.strictOfflineMode && (!_uiState.value.liteRtTaskReady || !_uiState.value.sherpaAsrReady)) {
                com.praxis.orbit.modelmanager.BackgroundBrainSyncWorker.enqueue(ctx, allowCellular = allow)
            }
        }
    }

    fun onUpdateUserName(name: String) {
        val clean = name.trim().take(32)
        if (clean.isBlank()) return
        viewModelScope.launch {
            preferencesStore?.setUserName(clean)
            _uiState.update {
                it.copy(
                    userName = clean,
                    hybridStatusMessage = "Saved! Orbit will call you $clean."
                )
            }
        }
    }

    fun onToggleScheduledCalls(enabled: Boolean) {
        viewModelScope.launch {
            preferencesStore?.setScheduledCallsEnabled(enabled)
            appContext?.let { com.praxis.orbit.call.OrbitCallScheduler.syncDailySchedulesAsync(it) }
            _uiState.update { it.copy(scheduledCallsEnabled = enabled) }
        }
    }

    fun onPrepareOfflineVoiceOrBrain() {
        val ctx = appContext ?: return
        viewModelScope.launch {
            preferencesStore?.setStrictOfflineMode(false)
            _uiState.update {
                it.copy(
                    strictOfflineMode = false,
                    hybridStatusMessage = "Syncing offline voice & Gemma 4 private brain in the background..."
                )
            }
            com.praxis.orbit.modelmanager.BackgroundBrainSyncWorker.enqueue(
                ctx,
                allowCellular = _uiState.value.allowBrainSyncOnCellular,
                replaceExisting = true
            )
        }
    }

    fun onRefreshModelState() {
        val manager = modelManager ?: return
        viewModelScope.launch {
            manager.refreshState()
        }
    }

    fun onRequestModelDownload() {
        val manager = modelManager ?: return
        viewModelScope.launch {
            manager.requestDownloadConfirmation()
        }
    }

    fun onToggleAllowMetered(allow: Boolean) {
        _uiState.update { it.copy(allowMeteredDownload = allow) }
    }

    fun onConfirmModelDownload() {
        val manager = modelManager ?: return
        if (downloadJob?.isActive == true) return
        val allowMetered = _uiState.value.allowMeteredDownload
        // Ensure any previously queued background worker is cancelled before foreground resume
        appContext?.let { com.praxis.orbit.modelmanager.ModelDownloadWorker.cancel(it) }
        downloadJob = viewModelScope.launch {
            // User explicitly tapped Download in Model Setup -> allow verified model download
            preferencesStore?.setStrictOfflineMode(false)
            manager.confirmAndStartDownload(allowMetered = allowMetered)
        }
    }

    fun onCancelModelDownload() {
        appContext?.let { com.praxis.orbit.modelmanager.ModelDownloadWorker.cancel(it) }
        modelManager?.cancelDownload(discardPartial = false)
    }

    fun onScheduleBackgroundModelDownload() {
        val ctx = appContext ?: return
        val selected = _uiState.value.selectedCandidateId?.let { BenchmarkCandidates.findByModelId(it)?.manifest }
            ?: BenchmarkCandidates.primaryCandidate.manifest
        modelManager?.cancelDownload(discardPartial = false)
        downloadJob?.cancel()
        com.praxis.orbit.modelmanager.ModelDownloadWorker.enqueue(ctx, selected, _uiState.value.allowMeteredDownload)
    }

    fun onRequestDeleteModel() {
        _uiState.update { it.copy(showDeleteModelConfirm = true) }
    }

    fun onDismissDeleteModel() {
        _uiState.update { it.copy(showDeleteModelConfirm = false) }
    }

    fun onConfirmDeleteModel() {
        _uiState.update { it.copy(showDeleteModelConfirm = false) }
        val manager = modelManager ?: return
        viewModelScope.launch {
            manager.deleteModel()
        }
    }

    fun onSelectBenchmarkCandidate(modelId: String) {
        val candidate = BenchmarkCandidates.findByModelId(modelId) ?: return
        _uiState.update {
            it.copy(selectedCandidateId = candidate.manifest.modelId)
        }
        val manager = modelManager ?: return
        manager.setCandidateManifest(candidate.manifest)
        viewModelScope.launch {
            manager.refreshState()
        }
    }

    fun onStartDirectCall(
        reason: CallTriggerReason = CallTriggerReason.MANUAL_USER_CALL,
        reminderTitle: String? = null,
        reminderTimeLabel: String? = null,
        contactName: String? = null,
        contactNumber: String? = null
    ) {
        appContext?.let { OrbitIncomingCallReceiver.dismissIncomingNotification(it) }
        _uiState.update { it.copy(currentScreen = OrbitScreen.Call, errorMessage = null) }
        callController?.startDirectCall(reason, reminderTitle, reminderTimeLabel, contactName, contactNumber)
    }

    fun onIncomingOrbitCall(
        reason: CallTriggerReason,
        autoAnswer: Boolean = false,
        reminderTitle: String? = null,
        reminderTimeLabel: String? = null,
        contactName: String? = null,
        contactNumber: String? = null
    ) {
        appContext?.let { OrbitIncomingCallReceiver.dismissIncomingNotification(it) }
        _uiState.update { it.copy(currentScreen = OrbitScreen.Call, errorMessage = null) }
        if (autoAnswer) {
            callController?.startDirectCall(reason, reminderTitle, reminderTimeLabel, contactName, contactNumber)
        } else {
            callController?.startIncomingRing(reason, reminderTitle, reminderTimeLabel, contactName, contactNumber)
        }
    }

    fun onAnswerCall() {
        callController?.answerCall()
    }

    fun onDeclineCall() {
        callController?.declineCall()
        _uiState.update { it.copy(currentScreen = OrbitScreen.Home) }
    }

    fun onInterruptAndListen() {
        callController?.interruptAndListen()
    }

    fun onToggleCallMute() {
        callController?.toggleMute()
    }

    fun onToggleCallSpeaker() {
        callController?.toggleSpeaker()
    }

    fun onToggleCallCaptions() {
        callController?.toggleCaptions()
    }

    fun onSubmitTypedCallTurn(text: String) {
        callController?.submitTypedTurnInCall(text)
    }

    fun onEndCall() {
        callController?.endCall()
    }

    fun onUndoCallMemory(nodeId: String) {
        callController?.undoCapturedMemory(nodeId)
    }

    fun onDismissCallSummary() {
        callController?.dismissCallEndedSummary()
        _uiState.update { it.copy(currentScreen = OrbitScreen.Home) }
    }

    /**
     * Unified Living Orb conversational inference entrypoint.
     * Runs on Dispatchers.Default against the active on-device SLM with rolling history
     * and grounded calendar/memory context, logging exact OrbitEval latency.
     */
    fun noteFastPathExchange(userText: String, assistantReply: String) {
        hybridOrchestrator?.noteExternalExchange(userText, assistantReply)
    }

    fun consumeLastToolPills(): List<com.praxis.orbit.ui.EphemeralPill> =
        hybridOrchestrator?.consumeLastToolPills().orEmpty()

    suspend fun converseForLivingOrb(
        userInput: String,
        conversationHistory: String,
        memoryContext: String,
        streamTts: Boolean = false,
        onPartialUpdate: (String) -> Unit = {}
    ): String = withContext(Dispatchers.Default) {
        val startNs = System.nanoTime()
        val accumulated = StringBuilder()
        var firstSentence = true
        var firstSpeechMs = -1L
        val ttsBuffer = if (streamTts) {
            com.praxis.orbit.voice.StreamingTtsBuffer { sentence ->
                if (firstSpeechMs < 0L) {
                    firstSpeechMs = (System.nanoTime() - startNs) / 1_000_000L
                }
                ttsController?.enqueueStreamedSentence(sentence, flushFirst = firstSentence)
                firstSentence = false
            }
        } else null

        val engine = hybridOrchestrator
        val reply = runCatching {
            if (engine != null) {
                engine.converseStreaming(
                    userInput = userInput,
                    memoryContext = memoryContext,
                    conversationHistory = conversationHistory,
                    onToken = { token ->
                        accumulated.append(token)
                        ttsBuffer?.appendToken(token)
                        onPartialUpdate(accumulated.toString())
                    }
                )
            } else {
                activeEngine.converse(
                    userInput = userInput,
                    memoryContext = memoryContext,
                    conversationHistory = conversationHistory
                )
            }
        }.getOrElse { ex ->
            "I hit a snag thinking about that (${ex.message ?: "error"}). Try again?"
        }
        ttsBuffer?.flushRemaining()
        val ms = (System.nanoTime() - startNs) / 1_000_000L
        // Unify Living Orb turns directly into Brain v9 (sessions, session_turns, AutoGraphLinker)
        appContext?.let { ctx ->
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    val brainDao = TaskDatabase.getInstance(ctx).brainDao()
                    val orbSessionId = "living_orb_session"
                    val now = System.currentTimeMillis()
                    val mood = MoodDetector.detect(userInput).name
                    brainDao.upsertSessionCascadeSafe(
                        BrainSession(
                            id = orbSessionId,
                            channel = BrainSessionChannel.CHAT,
                            title = "Living Orb",
                            summaryText = "User: ${userInput.take(80)} -> Orbit: ${reply.take(80)}",
                            startMood = mood,
                            endMood = mood,
                            emotionalIntensity = 0.5f,
                            linkedEntityIdsJson = "[]",
                            openThreadsJson = "[]",
                            startedAt = now,
                            endedAt = now
                        )
                    )
                    brainDao.insertTurn(
                        BrainSessionTurn(
                            sessionId = orbSessionId,
                            role = "user",
                            content = userInput,
                            detectedMood = mood,
                            timestamp = now
                        )
                    )
                    brainDao.insertTurn(
                        BrainSessionTurn(
                            sessionId = orbSessionId,
                            role = "assistant",
                            content = reply,
                            detectedMood = mood,
                            timestamp = now + 1L
                        )
                    )
                    AutoGraphLinker.processUtterance(
                        text = userInput,
                        sessionId = orbSessionId,
                        brainDao = brainDao,
                        now = now
                    )
                }
            }
        }
        android.util.Log.d(
            "OrbitEval",
            "ORB_SLM | latency=${ms}ms | ttfs=${firstSpeechMs}ms | engine=${engine?.engineName ?: activeEngine.engineName} | input=\"$userInput\" | reply=\"$reply\""
        )
        reply
    }

    fun speakOrbReply(text: String) {
        if (text.isBlank()) {
            (voiceInputController as? com.praxis.orbit.input.HybridVoiceController)?.setThinking(false)
            return
        }
        val hybrid = voiceInputController as? com.praxis.orbit.input.HybridVoiceController
        hybrid?.setOrbitSpeaking(true)
        if (ttsController == null) {
            hybrid?.setOrbitSpeaking(false)
            return
        }
        ttsController.speakWithProsody(
            text = text,
            speechRate = 1.0f,
            pitch = 1.0f,
            onAllDone = { hybrid?.setOrbitSpeaking(false) }
        )
    }

    fun stopOrbSpeech() {
        (voiceInputController as? com.praxis.orbit.input.HybridVoiceController)?.setOrbitSpeaking(false)
        ttsController?.stop()
    }

    override fun onCleared() {
        benchmarkJob?.cancel()
        downloadJob?.cancel()
        modelManager?.cancelDownload(discardPartial = false)
        callController?.release()
        voiceInputController.release()
        ttsController?.release()
        neuralEmbedder?.release()
        slmEngine.release()
        super.onCleared()
    }
}
