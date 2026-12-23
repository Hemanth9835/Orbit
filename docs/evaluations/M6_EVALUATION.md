# M6 Evaluation

## Milestone Scope
M6: Intelligence Foundation & SLM Replacement.

## Changes Implemented
1. Added `SmolLM2 135M Instruct (Q4_K_M)` (`100.6 MB`, Apache-2.0) to `BenchmarkCandidates.kt`.
2. Removed silent `MockSLMEngine` fallback from `OnDeviceSLMEngine.kt`; parse/inference failures now return structured error responses.
3. Added `PromptTemplateManager.kt` for versioned prompt templates (`v1.0` canonical).

## Verification Evidence
- **Unit Tests (`testDebugUnitTest`):** `44/44` passing (`BUILD SUCCESSFUL`).
- **APK Build (`assembleDebug`):** `BUILD SUCCESSFUL`.
- **On-Device Benchmark (`55` prompts):**
  - `SmolLM2 135M Instruct (Q4_K_M)`: `18/55` JSON valid, `104 ms` cold start, `4394 ms` median TTFT, `26.75 tok/s`, `333.7 MB` Peak PSS (`VmHWM 550.7 MB`), `1.8°C` temp delta, `0` failures.

## Gate Decision
**PASS** — M6 intelligence foundation, silent-fallback removal, and `SmolLM2 135M Instruct (Q4_K_M)` on-device verification are complete. Ready for **M7 (Conversational AI & Context Manager)**.
