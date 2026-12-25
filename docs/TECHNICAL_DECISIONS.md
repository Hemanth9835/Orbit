# Orbit — Technical Decisions (M6–M15)

- **TD-001 (M6):** Preserve `llama-android:0.1.1` (`llama.cpp` CPU-only `arm64-v8a`) as the GGUF runtime for M6 evaluation of `SmolLM2 135M Instruct` (`Q3_K_M` / `Q4_K_M`, `<100 MB` target) against `Gemma 3 270M IT`.
- **TD-002 (M6):** Remove silent `MockSLMEngine` fallback from `OnDeviceSLMEngine`; surface real structured error categories when inference or parsing fails.
- **TD-003 (M8/M9):** Use Room + SQLite FTS5 for local knowledge retrieval before considering any vector database.
- **TD-004 (M10):** Use CameraX + ML Kit Text Recognition first; keep any VLM optional and benchmark-gated.
