# Phase A Evaluation — Encrypted Knowledge Graph, Biometric Vault & Unified Repository Spine

## Scope
Phase A: Encrypted Personal Knowledge Graph (`v4`), Hardware Keystore + SQLCipher Upgrade (`v3 -> v4`), Biometric/PIN App Lock, Protective Ingestion & Egress Firewall, Offline Encrypted Backup, and Unified ViewModel/Repository Binding.

## Implemented Artifacts
- **Dependencies:** `net.zetetic:sqlcipher-android:4.6.1`, `androidx.sqlite:sqlite-ktx:2.4.0`, `androidx.biometric:biometric:1.1.0`, `androidx.lifecycle:lifecycle-process:2.8.7` (`gradle/libs.versions.toml`, `app/build.gradle.kts`).
- **Encrypted Knowledge Graph (`v4`):**
  - `KnowledgeGraphEntities.kt` & `KnowledgeGraphDao.kt` (`people`, `person_interactions`, `finance_transactions`, `legal_obligations`).
  - `MemoryEntities.kt` & `MemoryDao.kt` (added `sensitivityTier`, `trustOrigin`, `linkedPersonId`, `expiresAtEpochMs`, `isDeleted`, soft-delete/restore, and backup export query).
  - `TaskEntity.kt` (added `sourceCalendarEventId`, `conflictStatus`).
  - `TaskDatabase.kt` (`version = 4`, `MIGRATION_3_4`, opened via SQLCipher `SupportOpenHelperFactory`).
- **Security & Protective Layer:**
  - `VaultKeyManager.kt`: 256-bit DB passphrase wrapped by `AndroidKeyStore` AES-GCM master key.
  - `VaultDatabaseCipherHelper.kt`: Zero-data-loss `sqlcipher_export` upgrade for existing plaintext `v3` databases on device.
  - `VaultSecurityManager.kt`: `BiometricPrompt` authentication helper (`FragmentActivity`), `FLAG_SECURE` window protection, `60s` background relock timer, and full key/DB wipe.
  - `NetworkEgressFirewall.kt` & `ModelDownloader.kt`: Enforces `STRICT_OFFLINE`, `MODEL_DOWNLOAD_ONLY`, and `READ_ONLY_INGESTION` (`GET/HEAD` only, zero body egress).
  - `IngestionTrustBoundary.kt`: Strips prompt-injection patterns from untrusted external feeds.
  - `EncryptedBackupManager.kt`: Offline PBKDF2WithHmacSHA256 + AES-256-GCM `.orbitbackup` serializer.
- **Unified Bindings:**
  - `KnowledgeVaultRepository.kt` wired into `OrbitViewModel.Factory`.
  - `ActionOrchestrator.kt` wired to `CapabilityRegistry`, `PolicyEngine`, and `WorkflowStateMachine`.
  - `TextToSpeechController.kt` refactored to a single lifecycle-managed instance in `OrbitViewModel` with init queueing.
  - `MainActivity.kt` switched to `FragmentActivity` with `BiometricLockOverlay`, background relock observer, and `FLAG_SECURE`.
  - `HomeScreen.kt` updated with `Biometric Vault Lock` toggle and SQLCipher status.

## Test & Build Status
- **JVM Unit Tests (`testDebugUnitTest`):** `68/68` passing across `28` test suites (`0` failures, `0` skipped), including `6` new tests in `PhaseASecurityAndGraphTest`.
- **APK & Test APK Build (`assembleDebug`, `assembleDebugAndroidTest`):** `BUILD SUCCESSFUL in 4m 18s`.
- **On-Device Instrumented Migration (`VaultMigrationInstrumentedTest`) & Biometric Test:** Pending device connection (`adb devices` currently empty).
