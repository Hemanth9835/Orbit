# Orbit — Risk Register (M6–M15)

| ID | Risk | Severity | Mitigation |
|---|---|---|---|
| R1 | Sub-150M SLMs (`SmolLM2 135M`) may struggle with multi-task JSON reliability | High | Benchmark `Q3_K_M` & `Q4_K_M` on 55+ prompts; keep deterministic Kotlin `OutputParser` + `DateTimeResolver` as authority |
| R2 | 4 GB RAM phones killed by `lmkd` during model + OCR | High | Enforce `<= 100 MB` target model, `gpuLayers=0`, sequential model loading, `<= 950 MB` PSS ceiling |
| R3 | Offline `SpeechRecognizer` unavailable on some OEMs | Medium | Runtime `isOnDeviceRecognitionAvailable` check + graceful text fallback; never silently upload audio |
| R4 | Room schema migrations breaking existing M5 `tasks` table | Medium | Use explicit Room `Migration(1, 2)` paths; never use `fallbackToDestructiveMigration()` |
| R5 | Prompt injection via untrusted PDFs/OCR text | High | Treat all extracted text as untrusted data; require explicit user confirmation before agent execution |
