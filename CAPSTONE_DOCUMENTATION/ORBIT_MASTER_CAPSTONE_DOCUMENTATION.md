# ORBIT — Master Capstone Engineering & Research Documentation (v3.0.0)

> **Project:** ORBIT — Privacy-First, Offline-First On-Device AI Personal Assistant for Android  
> **Owner:** Chirag Kaura  
> **Workspace:** `e:\Praxis\ORBIT` (`com.praxis.orbit`, `versionName = "3.0.0"`, `minSdk = 26`, `targetSdk = 35`, `arm64-v8a`)  
> **Verification Baseline:** `91` unit test suites, `274` tests (`0` failures, `0` errors, `0` skipped) · Debug APK `115,806,884` bytes · Tested on Redmi Note 13 Pro+ 5G (`23090RA98I` / `CUVSROAEIJ4PMRRG`, 12 GB RAM, HyperOS)  
> **Integrity Standard:** Every metric, file path, commit, and failure is grounded in verified repository files, `docs/`, unit tests, `orbit_eval.log`, `dumpsys`, and Antigravity session logs. Unavailable historical fields are marked **`NOT RECORDED`** or **`UNKNOWN`**.

---

## Table of Contents
1. [Executive Summary & Problem Statement](#1-executive-summary--problem-statement)
2. [Evolution Timeline (m0 → v3.0.0)](#2-evolution-timeline-m0--v300)
3. [Final System Architecture](#3-final-system-architecture)
4. [Technology Stack Inventory](#4-technology-stack-inventory)
5. [Module Inventory & Responsibilities](#5-module-inventory--responsibilities)
6. [Master Experiment Register (`EXP-01` – `EXP-13`)](#6-master-experiment-register-exp-01--exp-13)
7. [Master Technical Decision Register (`DEC-01` – `DEC-13`)](#7-master-technical-decision-register-dec-01--dec-13)
8. [Failure & Root Cause Register (`FAIL-01` – `FAIL-16`)](#8-failure--root-cause-register-fail-01--fail-16)
9. [Consolidated Performance Evaluation](#9-consolidated-performance-evaluation)
10. [Unresolved Limitations & Future Scope](#10-unresolved-limitations--future-scope)
11. [Evidence Index](#11-evidence-index)

---

## 1. Executive Summary & Problem Statement

### 1.1 Problem We Intended to Solve
Modern mobile AI assistants upload personal voice recordings, photos, documents, notifications, and schedules to cloud servers for inference and model training. Users who want an intelligent personal assistant—capable of recalling private documents (RC, bike insurance, PDFs), searching personal gallery trips, tracking notification open loops, and holding natural hands-free voice conversations—have no **100% on-device, private** alternative that runs reliably on a smartphone without cloud dependency.

### 1.2 Solution Built
**Orbit (`v3.0.0`)** is a completely offline-capable, privacy-first Android AI personal assistant powered by on-device Small Language Models (**Gemma 4 E2B GPU** default, **E4B GPU** optional), **two-stage full-duplex voice** (`AudioRecord` + `Silero VAD` + `Streaming Zipformer` + `Whisper base.en` + `Sherpa VITS` TTS), **multimodal local retrieval** (`all-MiniLM-L6-v2` + `MobileCLIP-S0` + `OfflineGeoGazetteer` + ML Kit OCR), and an **Edge-First 3-Tier Knowledge Base (`KbV2Engine`)** backed by `SQLCipher`.

---

## 2. Evolution Timeline (m0 → v3.0.0)

| Stage / Date | Milestone | Key Architectural & Research Shift |
| :--- | :--- | :--- |
| **M0–M2** (`7f468b2`–`6289d0e`) | Foundation | Jetpack Compose UI, `MockSLMEngine`, privacy-first `SpeechInputManager`, SHA-256 model downloader (`WorkManager` + `OkHttp`). |
| **M3–M5** (`0462cd6`–`d16bdb3`) | 4 GB CPU GGUF Baseline | `llama-android:0.1.1` (`llama.cpp` CPU), `Gemma 3 270M IT (Q4_K_M)` benchmarked on 55-prompt `orbit_bench_v1.jsonl`; Room DB + `ActionOrchestrator`. |
| **M6** (`docs/M6_*`) | Tiny CPU Model Swap | `SmolLM2 135M Instruct (Q4_K_M)` (`100.6 MB`) evaluated vs `Gemma 3 270M` (`241.4 MB`): `6×` higher JSON validity (`32.7%` vs `5.5%`), `-25.1%` Peak PSS. |
| **v2.0.0** (`2026-12-11`) | Hardening & SQLCipher | `OnDeviceSLMEngine` `release()` SIGSEGV fix, SQLCipher + FTS4 triggers, `NetworkEgressFirewall` 302 bypass fix, `ORBIT_BACKUP_V2` passphrase export. |
| **v3.0.0** (`Dec 15–20, 2026`) | GPU LLM + Vision + Zero-Chrome UI | Replaced `llama.cpp` CPU with **LiteRT-LM GPU** (`Gemma 4 E4B`), added `MiniLM` (`384d`), `MobileCLIP-S0` (`512d`), `Sherpa VITS` TTS, `PA Open Loops`, and zero-chrome `LivingOrbScreen`. |
| **v3.0.0 Voice & KB v2** (`Dec 21, 2026`) | Full-Duplex Voice, E2B & KB v2 | `OrbitLiveVoiceEngine` (Zipformer + immediate-unload Whisper + barge-in), N-best beam reranker, `Gemma 4 E2B GPU` default (`maxTok=2048`), `KbV2Engine` (`≤ 180` tokens), `Content.AudioBytes` hook. |

---

## 3. Final System Architecture

```mermaid
flowchart TD
    UI["Zero-Chrome Living Surface (LivingOrbScreen)<br/>& Night Glass Call Mode (OrbitCallScreen)"] --> VOICE["OrbitLiveVoiceEngine<br/>16 kHz AudioRecord + Silero VAD<br/>Zipformer (Live Captions) + Whisper base.en (Rescue)"]
    VOICE --> NORM["VoiceTranscriptNormalizer (N-Best Reranker)<br/>+ InnerCircleContactCorrector + AsrGerGate"]
    NORM --> ROUTER{"UnifiedTurnRouter<br/>(< 300 ms Fast Paths)"}
    ROUTER -->|"Schedule / Photos / Contacts / Vault / Actions"| FAST["PhoneContextQueryEngine / PhoneActionDispatcher"]
    ROUTER -->|"Open Reasoning / Synthesis"| KB["KbV2Engine (<= 180 tok)<br/>+ PhotoMemoryEngine + LifeDossier"]
    KB --> LLM["LiteRtGpuSLMEngine<br/>Gemma 4 E2B GPU (2048 tok, 1450 rotate)"]
    FAST --> TTS["StreamingTtsBuffer → Sherpa VITS (22050 Hz)"]
    LLM --> TTS
```

---

## 4. Technology Stack Inventory

| Layer | Technology / Library / Model | Where Used | Purpose |
| :--- | :--- | :--- | :--- |
| **UI & App** | Kotlin `2.0.21`, Jetpack Compose (`2024.12.01`), Material 3, Hilt, WorkManager | `ui/`, `di/`, `modelmanager/` | Zero-chrome Living Surface, DI, background sync |
| **On-Device LLM** | `litertlm-android`, `Gemma 4 E2B GPU` (`2.22 GB` default), `E4B GPU` (`3.12 GB` optional) | `intelligence/LiteRtGpuSLMEngine.kt` | Conversational reasoning & tool calling on OpenCL GPU |
| **STT (Ears)** | `sherpa-onnx-2.0.4.aar`, `silero_vad.onnx`, `Zipformer EN INT8` (`74.2 MB`), `Whisper base.en INT8` (`160 MB`) | `input/OrbitLiveVoiceEngine.kt`, `SherpaStreamingVoiceController.kt` | Own-the-mic VAD, live captions, barge-in, Indian-English rescue |
| **TTS (Voice)** | `Sherpa-ONNX` VITS (`vits-vctk.int8.onnx`, `22050 Hz`, `109` speakers) | `voice/TextToSpeechController.kt` | Streaming clause-by-clause neural speech synthesis |
| **Embeddings & Vision** | `LiteRT` (`all-MiniLM-L6-v2-quant.tflite`, `384d`), `onnxruntime-android:1.28.0` (`MobileCLIP-S0 INT8`, `512d`), ML Kit OCR/Labeling | `memory/`, `vault/`, `perception/` | Semantic text search & offline photo/whiteboard/trip search |
| **Storage & Security** | `SQLCipher`, `Room` + `FTS4`, `KbV2Engine` (`orbit_kb_v2.json`), `androidx.biometric`, `FLAG_SECURE`, `NetworkEgressFirewall` | `data/`, `memory/`, `security/` | Encrypted persistence, temporal graph, zero-leak sharing |

---

## 5. Module Inventory & Responsibilities

Orbit's codebase (`app/src/main/java/com/praxis/orbit/`) comprises **27 packages**:
- **Core Intelligence & Routing:** `intelligence/` (`LiteRtGpuSLMEngine`, `UnifiedTurnRouter`, `ReflexRouter`, `PromptTemplateManager`), `agents/`, `orchestrator/`.
- **Voice & Speech:** `input/` (`OrbitLiveVoiceEngine`, `TwoStageEndpointPolicy`, `HybridVoiceController`, `SherpaStreamingVoiceController`, `SpeechInputManager`, `AsrGerGate`, `ContactHotwordsManager`), `voice/` (`VoiceTranscriptNormalizer`, `TextToSpeechController`, `StreamingTtsBuffer`), `call/` (`OrbitCallController`, `OrbitCallAudioManager`).
- **Memory, Knowledge & Retrieval:** `memory/` (`KbV2Engine`, `NeuralMiniLmEmbedder`, `PersonalMemoryLedger`), `data/` (`TaskDatabase`, `BrainDao`, `KnowledgeGraphDao`), `brain/`, `retrieval/` (`PhoneContextQueryEngine`, `ScheduleTemporalEngine`, `PartialAsrPrefetcher`), `repository/`.
- **Vision, Vault & Signals:** `vault/` (`PhotoMemoryEngine`, `VisualClipEngine`, `ClipBpeTokenizer`, `OfflineGeoGazetteer`, `ConfidentialVaultService`, `VaultSafeShareHelper`), `perception/`, `ingestion/` (`OrbitNotificationListenerService`, `CrossAppSignalExtractor`, `WhatsAppChatExportParser`), `companion/` (`PaOpenLoopEngine`, `CounterfactualNightWorker`).
- **Execution, Security & UI:** `execution/` (`InnerCircleContactCorrector`, `PhoneActionDispatcher`, `CalendarAdapter`, `AlarmAdapter`), `security/`, `permissions/`, `personalization/`, `productivity/`, `modelmanager/`, `models/`, `benchmark/`, `performance/`, `telemetry/`, `ui/` (`LivingOrbHost`, `LivingOrbScreen`, `OrbitCallScreen`, `OrbitViewModel`).

---

## 6. Master Experiment Register (`EXP-01` – `EXP-13`)

| ID | Experiment | Module | Outcome | Decision |
| :--- | :--- | :--- | :--- | :--- |
| **EXP-01** | Gemma 3 270M IT Q4_K_M CPU Baseline | `benchmark/`, `intelligence/` | `3/55` (`5.5%`) JSON valid, `445.8 MB` PSS | **Reject / Replace** |
| **EXP-02** | SmolLM2 135M Instruct Q4_K_M CPU Eval | `benchmark/`, `intelligence/` | `18/55` (`32.7%`) JSON valid, `333.7 MB` PSS, `26.75 tok/s` | **Adopt (M6), Later Replace** |
| **EXP-03** | `llama.cpp` CPU → LiteRT-LM GPU Runtime | `intelligence/` | GPU inference active; `OnDeviceSLMEngine.kt` deleted | **Adopt** |
| **EXP-04** | Gemma 4 E4B GPU (`4096`) vs E2B GPU (`2048`) | `modelmanager/`, `intelligence/` | `2.4 GB` PSS, `10.3–12.1 tok/s`, `260–525 ms` Call TTFT | **Modify (E2B Default)** |
| **EXP-05** | LiteRT NPU Auto-Delegate Fallback | `intelligence/` | `NOT_FOUND: TF_LITE_PREFILL_DECODE` → GPU fallback | **Reject (Current Models)** |
| **EXP-06** | `WITH_TOOLS` Rotation & `2048` Token Budgeting | `intelligence/` | `SOFT_ROTATE=1450`, `WITH_TOOLS` `extra=400` chars | **Modify** |
| **EXP-07** | Streaming TTS Waterfall (`StreamingTtsBuffer` + VITS) | `voice/`, `call/` | `CALL_STREAM_TTFS = 1,366–2,536 ms` on E2B | **Adopt** |
| **EXP-08** | Android `SpeechRecognizer` vs Whisper `base.en` | `input/` | Own-the-mic `AudioRecord` + `Silero VAD` + `Whisper` | **Modify (Stage-2 / Fallback)** |
| **EXP-09** | Two-Stage Full-Duplex (`Zipformer` + Lazy `Whisper`) | `input/` | Live captions, `224 ms` barge-in, immediate Whisper unload | **Adopt** |
| **EXP-10** | On-the-Fly N-Best Beam Reranker & Contact Guard | `voice/`, `execution/` | `selectBestBeam` + strict uncued guard | **Adopt** |
| **EXP-11** | `all-MiniLM-L6-v2` + `MobileCLIP-S0` INT8 Visual Search | `memory/`, `vault/` | `883 ms` `MEDIA_SEARCH`, `0` `UnsatisfiedLinkError` | **Adopt** |
| **EXP-12** | Room/Brain v9 → `KbV2Engine` 3-Tier Temporal Graph | `data/`, `memory/` | `100` adversarial scenarios pass (`≤ 180` tokens) | **Adopt** |
| **EXP-13** | Native 2B Audio-Input (`Content.AudioBytes`) Hook | `intelligence/` | Wired with `GEMMA4_AUDIO_FALLBACK_TEXT` | **Defer** |

---

## 7. Master Technical Decision Register (`DEC-01` – `DEC-13`)

- **DEC-01 (M2):** Wi-Fi model download + SHA-256 verification (**Adopted**).
- **DEC-02 (M6):** `SmolLM2 135M` over `Gemma 3 270M` (**Adopted in M6, Later Replaced**).
- **DEC-03 (Post-v2.0.0):** `LiteRT-LM` GPU over `llama.cpp` CPU (**Adopted**, *Uncommitted*).
- **DEC-04 (Dec 21):** `Gemma 4 E2B GPU` (`2048` tokens) as default over `E4B` (`4096`) (**Modified**, *Uncommitted*).
- **DEC-05 (Dec 21):** Reject `NPU_AUTO` on current `.litertlm` files; use GPU (**Rejected**, *Uncommitted*).
- **DEC-06 (Dec 21):** `SOFT_ROTATE=1450` + `400`-char `WITH_TOOLS` cap (**Modified**, *Uncommitted*).
- **DEC-07 (Dec 19–21):** Clause-streaming `StreamingTtsBuffer` + Sherpa VITS (**Adopted**, *Uncommitted*).
- **DEC-08 (Dec 21):** `OrbitLiveVoiceEngine` (Zipformer + immediate-unload Whisper + Ring TTS gate + `src=7→6` recovery) (**Adopted**, *Uncommitted*).
- **DEC-09 (Dec 20–21):** N-best beam reranker + strict uncued contact guard (**Adopted**, *Uncommitted*).
- **DEC-10 (Dec 19–20):** `MiniLM` + `MobileCLIP-S0` + `OfflineGeoGazetteer` (**Adopted**, *Uncommitted*).
- **DEC-11 (Dec 21):** `KbV2Engine` 3-tier temporal graph (`≤ 180` tokens) (**Adopted**, *Uncommitted*).
- **DEC-12 (Dec 20):** Zero-chrome `LivingOrbScreen` + Night Glass `OrbitCallScreen` (**Adopted**, *Uncommitted*).
- **DEC-13 (Dec 21):** Native 2B `Content.AudioBytes` hook (**Deferred**, *Uncommitted*).

---

## 8. Failure & Root Cause Register (`FAIL-01` – `FAIL-16`)

- **Resolved (`A`):** `llama-android` `release()` SIGSEGV (`FAIL-02`), `LOW_MEMORY` `5.4–8.0 GB` PSS kills (`FAIL-03`), `liblitertlm_jni.so` `SIGSEGV` during model sync (`FAIL-04`), `2048` overflow in `WITH_TOOLS` (`FAIL-06`), `SpeechRecognizer` `33 s` hangs & `code=7/11` (`FAIL-08`), `sherpa-onnx` BPE `exit(-1)` (`FAIL-09`), MediaTek `src=7` zero-signal (`FAIL-10`), Ring TTS self-hearing (`FAIL-11`), `"Park"`/`"Matri"` contact hijacking & `(breathing)` noise (`FAIL-12`), duplicate `libonnxruntime.so` & `Base64` JVM crash (`FAIL-13`), SQLCipher/302-firewall/Keystore-backup bugs (`FAIL-15`).
- **Partially Resolved (`B`):** `WITH_TOOLS` rotation latency (`FAIL-07`, `7.9–12 s` on E2B), `ScheduleTemporalEngine` `3:05 AM` `"Already done"` classification (`FAIL-14`).
- **Accepted Limitation (`D`):** NPU `TF_LITE_PREFILL_DECODE` missing (`FAIL-05`), no native audio-to-audio `.litertlm` yet (`FAIL-16`).
- **Abandoned (`E`):** `Gemma 3 270M` (`5.5%` JSON valid, `FAIL-01`).

---

## 9. Consolidated Performance Evaluation

| Metric | M5 (`Gemma 3 270M` CPU) | M6 (`SmolLM2 135M` CPU) | v3.0 (`Gemma 4 E4B` GPU) | v3.0 (`Gemma 4 E2B` GPU) |
| :--- | :--- | :--- | :--- | :--- |
| **Model Size** | `241.4 MB` | `100.6 MB` | `3.12 GB` | `2.22 GB` |
| **Cold Start / Prewarm** | `520 ms` | `104 ms` (`-80.0%`) | `1,351–4,521 ms` | `1,087–4,139 ms` |
| **Warm TTFT** | `NOT RECORDED` | `4,394 ms` | `741–3,914 ms` | `260–525 ms` (Call) |
| **Decode Speed** | `22.29 tok/s` | `26.75 tok/s` (`+20.0%`) | `3.1–5.3 tok/s` | `10.3–12.1 tok/s` (`+166.7%` vs E4B) |
| **Peak PSS / RSS** | `445.8 MB` | `333.7 MB` (`-25.1%`) | `3.5–8.0 GB` | `2.4 GB` PSS (`-55.6%` to `-70.0%` vs E4B) |

- **Fast-Path Latency:** `UnifiedContext_SCHEDULE_LOOKUP` = `275–984 ms`; `UnifiedContext_MEDIA_SEARCH` = `883 ms`.
- **Voice Barge-In:** `224 ms` (`LIVE_BARGE_IN`).
- **Unit Test Suite:** `91` suites, `274` tests, `0` failures, `0` errors, `0` skipped.

---

## 10. Unresolved Limitations & Future Scope

1. **Dynamic Tool-RAG Pruning:** Bind only 1–2 relevant `@Tool` methods per turn instead of all schemas.
2. **Native 2B Audio-Input `.litertlm` (`EXP-13`):** Eliminates `Zipformer` + `Whisper` completely (`~1.5–2.5 s` turn latency).
3. **NPU-Compiled `.litertlm`:** Offload prefill from OpenCL GPU to NPU.
4. **3:05 AM Schedule Fix (`FAIL-14`) & `MobileCLIP-S0` Live Backfill Verification.**
5. **Git Commit & Tagging:** Commit/tag uncommitted `v3.0.0` working-tree changes.

