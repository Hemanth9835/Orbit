package com.praxis.orbit.models

import com.praxis.orbit.data.TaskEntity
import com.praxis.orbit.intelligence.ProcessingState
import com.praxis.orbit.modelmanager.ModelInstallState
import com.praxis.orbit.models.TaskResponse
import com.praxis.orbit.orchestrator.ProposedTaskAction

enum class ModelStatus {
    NOT_INSTALLED,
    MOCK_READY,
    INITIALIZING,
    READY,
    ERROR
}

enum class InputMode {
    TEXT,
    VOICE
}

enum class VoiceRecognitionState {
    IDLE,
    LISTENING,
    PROCESSING,
    UNAVAILABLE_OFFLINE,
    PERMISSION_DENIED,
    ERROR
}

sealed interface OrbitScreen {
    data object Onboarding : OrbitScreen
    data object Home : OrbitScreen
    data object BrainPrivacy : OrbitScreen
    data object TaskPreview : OrbitScreen
    data object Call : OrbitScreen
}

/**
 * Reactive UI state for Orbit.
 */
data class AppState(
    val currentScreen: OrbitScreen = OrbitScreen.Home,
    val inputMode: InputMode = InputMode.TEXT,
    val inputText: String = "",
    val partialTranscript: String = "",
    val lastFinalAlternatives: List<String> = emptyList(),
    val lastFinalConfidence: Float? = null,
    val voiceState: VoiceRecognitionState = VoiceRecognitionState.IDLE,
    val voiceStatusMessage: String? = null,
    val micPermissionGranted: Boolean = false,
    val micPermissionRationaleNeeded: Boolean = false,
    val modelStatus: ModelStatus = ModelStatus.NOT_INSTALLED,
    val activeEngineName: String = "Mock SLM Engine (M1 Preview)",
    val modelInstallState: ModelInstallState? = null,
    val selectedCandidateId: String? = "gemma3-1b-it-q4km",
    val allowMeteredDownload: Boolean = false,
    val showDeleteModelConfirm: Boolean = false,
    val isUnderstanding: Boolean = false,
    val lastTaskResponse: TaskResponse? = null,
    val proposedActions: List<ProposedTaskAction> = emptyList(),
    val actionStatusMessage: String? = null,
    val errorMessage: String? = null,
    val isVaultLocked: Boolean = false,
    val biometricLockEnabled: Boolean = false,
    val vaultLockError: String? = null,
    val byokEnabled: Boolean = false,
    val byokKeySaved: Boolean = false,
    val liteRtTaskReady: Boolean = false,
    val sherpaAsrReady: Boolean = false,
    val hybridStatusMessage: String? = null,
    val brainSyncProgressPct: Int? = null,
    val brainSyncStatusText: String? = null,
    val allowBrainSyncOnCellular: Boolean = false,
    val userName: String = "Friend",
    val hasCompletedOnboarding: Boolean = true,
    val strictOfflineMode: Boolean = false,
    val voiceAmplitude: Float = 0f,
    val scheduledCallsEnabled: Boolean = false,
    val morningCallHour: Int = 8,
    val morningCallMinute: Int = 30,
    val preferredBackend: String = "GPU",
    val speculativeDecodingEnabled: Boolean = false,
    val preferredModelTier: String = "E2B_GPU",
    val tasks: List<TaskEntity> = emptyList(),
    val processingState: ProcessingState = ProcessingState.IDLE,
    val processingMessage: String? = null
) {
    /**
     * Live preview text shown to the user before submitting for task extraction.
     */
    val previewText: String
        get() = when {
            voiceState == VoiceRecognitionState.LISTENING && partialTranscript.isNotBlank() ->
                listOf(inputText.trim(), partialTranscript.trim())
                    .filter { it.isNotEmpty() }
                    .joinToString(" ")
            else -> inputText
        }
}
