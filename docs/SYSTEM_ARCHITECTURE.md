# ORBIT v2.0.0 — System Architecture

> **Status:** Updated through Redesign Phases 0–4 (`versionName = 2.0.0`, Room DB `v7`, Hilt DI, SQLCipher AES-256).

## 1. High-Level Architecture

ORBIT is an offline-first Android personal assistant engineered for 4 GB budget smartphones (`minSdk = 26`, `targetSdk = 35`, `arm64-v8a`).

1. **Dependency Injection & Process Lifecycle (`OrbitApplication`, `com.praxis.orbit.di`)**
   - `@HiltAndroidApp` root (`OrbitApplication`) configures debug `StrictMode` (disk/network/leak detection), schedules background workers once per process, and monitors `ComponentCallbacks2.onTrimMemory()` / `onLowMemory()` to release both `OnDeviceSLMEngine` GGUF weights and ML Kit `OcrPerceptionService` clients.
   - `DatabaseModule`, `AppModule`, and `DispatchersModule` provide singleton encrypted Room DAOs, repositories, `ModelManager`, `ActionOrchestrator`, and runtime engines.

2. **Cognitive Core (`com.praxis.orbit.intelligence`)**
   - **Unified Temporal & NLU Layer (`ChronosTemporalParser`):** Single source of truth for ordinals (`7th December`), natural time-of-day phrases (`6 in the evening`), dotted meridiems (`p.m.`/`a.m.`), ISO/slash dates, durations, and clean title extraction — shared across `FastIntentRouter`, `DeterministicTaskParser`, `DateTimeResolver`, and `MockSLMEngine`.
   - **Stateful Follow-Ups (`DialogueFrameManager`):** Tracks active session frames and patches changed slots (`"make it 7:30 pm"`, `"actually tomorrow"`) directly without string-concatenation corruption.
   - **Hardened On-Device SLM (`OnDeviceSLMEngine` + `TokenBudgeter`):** Dedicated single-thread native executor (`orbit-llama-native`), mutex-protected `release()` / `unloadIfLoaded()`, dynamic context-window token budgeting, single-pass JSON repair retry, and fast-path routing before loading weights.
   - **Chief-of-Staff Orchestration (`OrbitChiefOfStaff` + `AgentToolRouter`):** Question-safe specialist routing, personal-vault-only Faithfulness Gate (never blocking general world Q&A), and single-pass Q&A optimization.

3. **LifeGraph v2 & Unified Retrieval (`com.praxis.orbit.data.lifegraph`, `com.praxis.orbit.memory`)**
   - **Encrypted SQLCipher Schema (DB v7):** Unified `lg_nodes`, `lg_nodes_fts` (with SQLite sync triggers), `lg_edges`, `lg_embeddings` (384-dim quantized INT8 vectors), and `lg_events` alongside migrated legacy tables (`tasks`, `conversation_sessions/messages`, `memory_entries`, `people`, `person_interactions`, `finance_transactions`, `legal_obligations`, `user_persona_traits`). All parent upserts use cascade-safe in-place `@Transaction` updates (never `ON CONFLICT REPLACE`).
   - **Memory Write-Gate (`MemoryWriteGate`):** Rejects questions, commands, and substring traps before writing; dual-writes verified declarative facts with proper `SensitivityTier` and INT8 embeddings.
   - **4-Channel `LifeGraphRetriever` + `LocalSemanticEmbedder`:** Off-main-thread fusion of stop-word-cleaned OR-relaxed FTS4, INT8 cosine similarity, 1-hop graph neighbor expansion, and cross-domain legacy bridges — strictly excluding `SECRET` nodes/memories unless explicitly requested.

4. **Safe Action Engine & Executors (`com.praxis.orbit.orchestrator`, `com.praxis.orbit.execution`)**
   - **4-Tier `PolicyEngine` & Enforced `WorkflowStateMachine`:** Validates arguments (`validateForProposal`) before UI display and requires explicit user approval (`evaluate`) before execution; failed executions transition cleanly to `FAILED`.
   - **Inline Editable Confirmation Cards:** Rendered directly in the chat stream (`HomeScreen.kt`) with `Confirm ✓`, `Edit`, and `Cancel` controls.
   - **Hardened Executors:** Future-dated `AlarmAdapter` routing to Doze-aware `AlarmManager` (`OrbitReminderAlarmReceiver`), writable UTC `CalendarAdapter`, strict half-open overlap checks in `ExternalCalendarConflictReader`, possessive-stripping `PhoneContactFinder`, and `MainActivity.onNewIntent()` widget/share handling.

5. **Real Security, Egress Firewall & Recoverable Backups (`com.praxis.orbit.security`)**
   - Unconditional `FLAG_SECURE` + `ProcessLifecycleOwner` background relock.
   - Pre-DNS & pre-redirect `NetworkEgressInterceptor` wired to `UserPreferencesStore.strictOfflineMode` on both OkHttp application and network chains.
   - `VaultDatabaseCipherHelper` preserving `PRAGMA encrypted.user_version`.
   - `ORBIT_BACKUP_V2` (`EncryptedBackupManager` + `VaultBackupService`) using user-chosen passphrases, PBKDF2-HMAC-SHA256 (120k) + AES-256-GCM + SHA-256 integrity digest, full 100%-vault export & verified restore UI, and complete wipe with confirmation dialog.
