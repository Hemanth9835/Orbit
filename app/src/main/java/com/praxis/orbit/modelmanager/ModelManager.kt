package com.praxis.orbit.modelmanager

import com.praxis.orbit.security.NetworkPolicyMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File

enum class ModelErrorType {
    INVALID_MANIFEST,
    OFFLINE,
    METERED_CONFIRMATION_REQUIRED,
    INSUFFICIENT_STORAGE,
    DOWNLOAD_FAILED,
    VERIFICATION_FAILED,
    INSTALLATION_FAILED
}

sealed interface ModelInstallState {
    data class NoManifestConfigured(
        val networkType: NetworkType,
        val availableStorageBytes: Long
    ) : ModelInstallState

    data class NotInstalled(
        val manifest: ModelManifest,
        val existingPartialBytes: Long,
        val networkType: NetworkType,
        val availableStorageBytes: Long
    ) : ModelInstallState

    data class AwaitingUserConfirmation(
        val manifest: ModelManifest,
        val networkType: NetworkType,
        val isUpdate: Boolean,
        val installedVersion: String?,
        val existingPartialBytes: Long
    ) : ModelInstallState

    data class Downloading(
        val manifest: ModelManifest,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val attempt: Int
    ) : ModelInstallState

    data class Verifying(
        val manifest: ModelManifest
    ) : ModelInstallState

    data class Installed(
        val manifest: ModelManifest,
        val modelFile: File,
        val isOffline: Boolean,
        val updateAvailable: ModelManifest? = null
    ) : ModelInstallState

    data class Paused(
        val manifest: ModelManifest,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val reason: String
    ) : ModelInstallState

    data class Error(
        val manifest: ModelManifest?,
        val errorType: ModelErrorType,
        val message: String,
        val resumableBytes: Long = 0L,
        val retryable: Boolean = false
    ) : ModelInstallState
}

/**
 * Coordinates Option B model setup, explicit user download/update approval,
 * connection checks, resumable HTTPS downloads, SHA-256 verification, and atomic install.
 */
class ModelManager(
    private val storage: ModelStorage,
    private val downloader: ModelDownloader,
    private val verifier: ModelVerifier,
    private val networkMonitor: NetworkMonitor,
    private val metadataStore: ModelMetadataStore,
    private val appVersion: String,
    private val allowLoopbackHttpForTests: Boolean = false,
    private val strictOfflineProvider: suspend () -> Boolean = { false },
    private val clockMillis: () -> Long = { System.currentTimeMillis() }
) {
    private var candidateManifest: ModelManifest? = null

    private val _state = MutableStateFlow<ModelInstallState>(
        ModelInstallState.NoManifestConfigured(
            networkType = networkMonitor.currentNetworkType(),
            availableStorageBytes = storage.availableStorageBytes()
        )
    )
    val state: StateFlow<ModelInstallState> = _state.asStateFlow()

    fun setCandidateManifest(manifest: ModelManifest?) {
        candidateManifest = manifest
    }

    /**
     * Inspects local storage, DataStore metadata, and current network without triggering any download.
     */
    suspend fun refreshState(): ModelInstallState {
        val networkType = networkMonitor.currentNetworkType()
        val installedManifest = storage.readInstalledManifest()
        val activeFile = installedManifest?.let { storage.getActiveModelFile(it) }

        if (installedManifest != null && activeFile != null) {
            val record = metadataStore.readRecord()
            if (record.installedVersion != installedManifest.version ||
                record.installedSha256 != installedManifest.sha256
            ) {
                metadataStore.saveInstalledModel(installedManifest, clockMillis())
            }

            val candidate = candidateManifest
            val pendingUpdate = if (candidate != null && isDifferentVersion(installedManifest, candidate)) {
                candidate
            } else {
                null
            }

            val next = ModelInstallState.Installed(
                manifest = installedManifest,
                modelFile = activeFile,
                isOffline = networkType == NetworkType.OFFLINE,
                updateAvailable = pendingUpdate
            )
            _state.value = next
            return next
        }

        val candidate = candidateManifest
        val next = if (candidate == null) {
            ModelInstallState.NoManifestConfigured(
                networkType = networkType,
                availableStorageBytes = storage.availableStorageBytes()
            )
        } else {
            val validation = ModelManifestValidator.validate(
                manifest = candidate,
                currentAppVersion = appVersion,
                allowLoopbackHttpForTests = allowLoopbackHttpForTests
            )
            if (validation is ManifestValidationResult.Invalid) {
                ModelInstallState.Error(
                    manifest = candidate,
                    errorType = ModelErrorType.INVALID_MANIFEST,
                    message = validation.reason
                )
            } else {
                ModelInstallState.NotInstalled(
                    manifest = candidate,
                    existingPartialBytes = storage.existingPartialBytesFor(candidate),
                    networkType = networkType,
                    availableStorageBytes = storage.availableStorageBytes()
                )
            }
        }

        _state.value = next
        return next
    }

    /**
     * Moves to explicit user-approval confirmation state without starting any network I/O.
     */
    suspend fun requestDownloadConfirmation(): ModelInstallState {
        val candidate = candidateManifest
        if (candidate == null) {
            val noManifest = ModelInstallState.NoManifestConfigured(
                networkType = networkMonitor.currentNetworkType(),
                availableStorageBytes = storage.availableStorageBytes()
            )
            _state.value = noManifest
            return noManifest
        }

        val validation = ModelManifestValidator.validate(
            manifest = candidate,
            currentAppVersion = appVersion,
            allowLoopbackHttpForTests = allowLoopbackHttpForTests
        )
        if (validation is ManifestValidationResult.Invalid) {
            val err = ModelInstallState.Error(
                manifest = candidate,
                errorType = ModelErrorType.INVALID_MANIFEST,
                message = validation.reason
            )
            _state.value = err
            return err
        }

        val installed = storage.readInstalledManifest()
        val isUpdate = installed != null &&
            storage.getActiveModelFile(installed) != null &&
            isDifferentVersion(installed, candidate)

        val confirmState = ModelInstallState.AwaitingUserConfirmation(
            manifest = candidate,
            networkType = networkMonitor.currentNetworkType(),
            isUpdate = isUpdate,
            installedVersion = installed?.version,
            existingPartialBytes = storage.existingPartialBytesFor(candidate)
        )
        _state.value = confirmState
        return confirmState
    }

    /**
     * Executes download -> SHA-256 verification -> atomic installation ONLY after explicit user consent.
     */
    suspend fun confirmAndStartDownload(allowMetered: Boolean): ModelInstallState {
        val candidate = candidateManifest
            ?: return refreshState()

        val validation = ModelManifestValidator.validate(
            manifest = candidate,
            currentAppVersion = appVersion,
            allowLoopbackHttpForTests = allowLoopbackHttpForTests
        )
        if (validation is ManifestValidationResult.Invalid) {
            val err = ModelInstallState.Error(
                manifest = candidate,
                errorType = ModelErrorType.INVALID_MANIFEST,
                message = validation.reason
            )
            _state.value = err
            return err
        }

        if (strictOfflineProvider()) {
            val err = ModelInstallState.Error(
                manifest = candidate,
                errorType = ModelErrorType.OFFLINE,
                message = "Strict Offline Mode is enabled. Disable it in You -> Privacy to download models.",
                resumableBytes = withContext(Dispatchers.IO) { storage.existingPartialBytesFor(candidate) },
                retryable = false
            )
            _state.value = err
            return err
        }

        val networkType = networkMonitor.currentNetworkType()
        if (networkType == NetworkType.OFFLINE) {
            val err = ModelInstallState.Error(
                manifest = candidate,
                errorType = ModelErrorType.OFFLINE,
                message = "No internet connection. Connect to Wi-Fi or cellular to download the model.",
                resumableBytes = withContext(Dispatchers.IO) { storage.existingPartialBytesFor(candidate) },
                retryable = true
            )
            _state.value = err
            return err
        }

        if (networkType == NetworkType.METERED_OR_CELLULAR && !allowMetered) {
            val err = ModelInstallState.Error(
                manifest = candidate,
                errorType = ModelErrorType.METERED_CONFIRMATION_REQUIRED,
                message = "Metered connection detected. Confirm cellular/metered download to continue.",
                resumableBytes = withContext(Dispatchers.IO) { storage.existingPartialBytesFor(candidate) },
                retryable = false
            )
            _state.value = err
            return err
        }

        val (partialFile, hasSpace) = withContext(Dispatchers.IO) {
            val file = storage.preparePartialFileForManifest(candidate)
            val remainingBytes = (candidate.sizeBytes - file.length()).coerceAtLeast(0L)
            val hasExistingModel = storage.readInstalledManifest() != null
            val requiredBytes = if (hasExistingModel) remainingBytes + candidate.sizeBytes else remainingBytes
            file to storage.hasSufficientStorage(requiredBytes)
        }
        if (!hasSpace) {
            val err = ModelInstallState.Error(
                manifest = candidate,
                errorType = ModelErrorType.INSUFFICIENT_STORAGE,
                message = "Not enough private storage space for ${candidate.displayName}.",
                resumableBytes = partialFile.takeIf { it.exists() }?.length() ?: 0L,
                retryable = false
            )
            _state.value = err
            return err
        }

        return try {
            val policyMode = if (strictOfflineProvider()) {
                NetworkPolicyMode.STRICT_OFFLINE
            } else {
                NetworkPolicyMode.MODEL_DOWNLOAD_ONLY
            }
            val outcome = downloader.download(candidate, partialFile, policyMode) { progress ->
                _state.value = ModelInstallState.Downloading(
                    manifest = candidate,
                    downloadedBytes = progress.downloadedBytes,
                    totalBytes = progress.totalBytes,
                    attempt = progress.attempt
                )
            }

            when (outcome) {
                is DownloadOutcome.Cancelled -> {
                    val paused = ModelInstallState.Paused(
                        manifest = candidate,
                        downloadedBytes = outcome.partialBytes,
                        totalBytes = candidate.sizeBytes,
                        reason = "Download paused by user."
                    )
                    _state.value = paused
                    paused
                }

                is DownloadOutcome.Failed -> {
                    val err = ModelInstallState.Error(
                        manifest = candidate,
                        errorType = ModelErrorType.DOWNLOAD_FAILED,
                        message = outcome.reason,
                        resumableBytes = outcome.partialBytes,
                        retryable = outcome.retryable
                    )
                    _state.value = err
                    err
                }

                is DownloadOutcome.Completed -> {
                    verifyAndInstall(candidate, outcome.file)
                }
            }
        } catch (ce: CancellationException) {
            val pausedBytes = storage.existingPartialBytesFor(candidate)
            val paused = ModelInstallState.Paused(
                manifest = candidate,
                downloadedBytes = pausedBytes,
                totalBytes = candidate.sizeBytes,
                reason = "Download paused."
            )
            _state.value = paused
            throw ce
        }
    }

    fun cancelDownload(discardPartial: Boolean = false) {
        downloader.cancelActiveDownload()
        if (discardPartial) {
            storage.clearTemporaryDownloads()
        }
    }

    suspend fun deleteModel(): ModelInstallState {
        downloader.cancelActiveDownload()
        withContext(Dispatchers.IO) {
            storage.deleteInstalledModel()
            storage.clearTemporaryDownloads()
        }
        metadataStore.clearInstalledModel()
        return refreshState()
    }

    private suspend fun verifyAndInstall(
        manifest: ModelManifest,
        partialFile: File
    ): ModelInstallState {
        _state.value = ModelInstallState.Verifying(manifest)

        val verification = withContext(Dispatchers.IO) {
            verifier.verifyModelFile(
                file = partialFile,
                expectedSizeBytes = manifest.sizeBytes,
                expectedSha256 = manifest.sha256
            )
        }

        if (verification !is VerificationResult.Valid) {
            // Never keep a corrupt or size-mismatched partial file for resume.
            withContext(Dispatchers.IO) {
                storage.clearTemporaryDownloads()
            }
            val message = when (verification) {
                is VerificationResult.MissingFile -> "Downloaded file is missing."
                is VerificationResult.SizeMismatch ->
                    "Incomplete download (${verification.actualBytes} of ${verification.expectedBytes} bytes)."
                is VerificationResult.HashMismatch ->
                    "SHA-256 verification failed. Corrupt download was discarded."
                is VerificationResult.Valid -> ""
            }
            val err = ModelInstallState.Error(
                manifest = manifest,
                errorType = ModelErrorType.VERIFICATION_FAILED,
                message = message,
                resumableBytes = 0L,
                retryable = true
            )
            _state.value = err
            return err
        }

        val installResult = withContext(Dispatchers.IO) {
            storage.installVerifiedModelAtomically(partialFile, manifest)
        }
        return installResult.fold(
            onSuccess = { activeFile ->
                metadataStore.saveInstalledModel(manifest, clockMillis())
                val installed = ModelInstallState.Installed(
                    manifest = manifest,
                    modelFile = activeFile,
                    isOffline = networkMonitor.currentNetworkType() == NetworkType.OFFLINE,
                    updateAvailable = null
                )
                _state.value = installed
                installed
            },
            onFailure = { ex ->
                storage.clearTemporaryDownloads()
                val err = ModelInstallState.Error(
                    manifest = manifest,
                    errorType = ModelErrorType.INSTALLATION_FAILED,
                    message = "Failed to install verified model: ${ex.message ?: "I/O error"}",
                    retryable = true
                )
                _state.value = err
                err
            }
        )
    }

    private fun isDifferentVersion(installed: ModelManifest, candidate: ModelManifest): Boolean {
        return installed.modelId != candidate.modelId ||
            installed.version != candidate.version ||
            !installed.sha256.equals(candidate.sha256, ignoreCase = true)
    }
}
