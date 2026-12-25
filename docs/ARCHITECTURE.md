
# Orbit — System Architecture (M0–M5 Baseline & M6–M15 Target)

## Current M0–M5 Architecture
```text
Compose UI (HomeScreen / ModelSetupScreen / TaskPreviewScreen)
       │
       ▼
OrbitViewModel (StateFlow<AppState>)
       │
       ├──► SLMEngine (OnDeviceSLMEngine via llama-android:0.1.1 / MockSLMEngine)
       │         │
       │         ▼
       │    OutputParser + DateTimeResolver (java.time)
       │         │
       │         ▼
       └──► ActionOrchestrator ──► Room (TaskDatabase) & System Intents (CalendarAdapter / AlarmAdapter)
```

## Target M6–M15 Architecture
1. **Interaction Layer:** Compose UI, text, voice (`SpeechRecognizer` + `TextToSpeech`), CameraX, and document picker.
2. **Conversation & Context Manager (M7):** Session state, multi-turn reference resolution, clarification dialogue, bounded context summarization.
3. **Intelligence Layer (M6):** `SLMEngine` abstraction, `SmolLM2 135M Instruct` / evaluated `<100 MB` candidate, versioned prompt templates, strict schema validation, timeout/cancellation, **zero silent mock fallbacks**.
4. **Perception Layer (M10):** CameraX, ML Kit Text Recognition (OCR), PDF text/table extraction, untrusted-input validation.
5. **Deterministic Orchestration Engine (M8):** Capability registry, typed schemas, workflow state machine (`PROPOSED` -> `AWAITING_APPROVAL` -> `HANDED_OFF` -> `COMPLETED`/`FAILED`), idempotency, retries.
6. **Productivity & Knowledge Agents (M9, M11):** Calendar, Alarm, Reminder, Tasks, Notes, Study Planner, Memory, Documents, Search.
7. **Local Data & Storage:** Room + SQLite FTS5, provenance/confidence metadata, DataStore preferences, app-private `files/models/`.
