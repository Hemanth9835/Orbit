# Orbit — Existing Project Audit (Phase 0 Baseline)

**Audit Date:** 2026-12-08  
**Workspace:** `E:\Praxis\ORBIT` (Git `master` / `main` at `d38dd28`)  
**Scope:** M0–M5 implementation audit prior to starting M6–M15.

---

## 1. Existing Implementation Inventory
- **Build & Toolchain:** Gradle Wrapper `8.11.1`, AGP `8.7.3`, Kotlin `2.0.21`, KSP `2.0.21-1.0.27`, Compose BOM `2024.12.01`, `compileSdk 35`, `targetSdk 35`, `minSdk 26`.
- **Package Structure (`com.praxis.orbit`):**
  - `MainActivity.kt` — Single-activity Compose host with `BackHandler` and `RECORD_AUDIO` runtime permission launcher.
  - `ui/` — `HomeScreen.kt`, `ModelSetupScreen.kt`, `TaskPreviewScreen.kt`, `OrbitViewModel.kt`, `components/ModelStatusCard.kt`, `theme/Theme.kt`.
  - `intelligence/` — `SLMEngine.kt`, `MockSLMEngine.kt`, `OnDeviceSLMEngine.kt`, `PromptBuilder.kt`, `OutputParser.kt`, `DateTimeResolver.kt`.
  - `modelmanager/` — `ModelManager.kt`, `ModelManifest.kt`, `ModelDownloader.kt`, `ModelDownloadWorker.kt`, `ModelVerifier.kt`, `ModelStorage.kt`, `ModelPreferencesStore.kt`, `NetworkStatusChecker.kt`.
  - `benchmark/` — `BudgetPhoneProfile.kt`, `BenchmarkCandidates.kt`, `SlmBenchmarkRunner.kt`.
  - `orchestrator/` — `ActionOrchestrator.kt` (`ProposedTaskAction`, `ProposalStatus`).
  - `execution/` — `CalendarAdapter.kt`, `AlarmAdapter.kt`.
  - `data/` — `TaskDatabase.kt` (Room v1), `TaskDao.kt`, `TaskEntity.kt`, `TaskRepository.kt`.
  - `input/` & `permissions/` — `TextInputManager.kt`, `SpeechInputManager.kt`, `PermissionManager.kt`.

---

## 2. M0–M5 Status & Critical Technical Debt
1. **Silent Mock Fallback in `OnDeviceSLMEngine.kt` (Critical for M6):** Currently, when `OutputParser.parse()` returns `Invalid`, `OnDeviceSLMEngine` silently falls back to `MockSLMEngine().extractTasks()`. Per M6.4, production inference must **never** masquerade as real AI when inference fails.
2. **Low `Gemma 3 270M IT` Schema Reliability:** Benchmarked on physical hardware (`Redmi Note 13 Pro+ 5G`, `gpuLayers=0`, `threads=2`, `ctx=768`): `445.8 MB` Peak PSS, `520 ms` cold start, `22.29 tok/s`, **but only `5.5%` v1 schema validity (`3/55`)**. Needs replacement/evaluation against `SmolLM2 135M Instruct` (and `<100 MB` `Q3_K_M`/`Q4_K_M` candidates) or grammar-constrained decoding in M6.
3. **Calendar/Alarm Handoff vs Verified Completion:** `OrbitViewModel.onLaunchCalendar` / `onLaunchAlarm` marks tasks `EXECUTED` immediately when `startActivity()` succeeds, even though the user might cancel inside the external Clock/Calendar app (to be corrected in M8).
4. **Single-Turn Only:** No multi-turn conversation history, reference resolution, or FTS5 long-term memory yet (planned for M7 and M9).
5. **No Automated UI / Instrumented Tests Yet:** Only JVM unit & `MockWebServer` tests exist (`44` tests).
