# M6 Model Evaluation

## Candidate Evaluated
- **Model:** `SmolLM2 135M Instruct (Q4_K_M)` (`SmolLM2-135M-Instruct-Q4_K_M.gguf`)
- **Source:** `bartowski/SmolLM2-135M-Instruct-GGUF`
- **License:** Apache-2.0
- **Size:** `105,454,432` bytes (`100.6 MB`)
- **SHA-256:** `2e8040ceae7815abe0dcb3540b9995eaa1fa0d2ca9e797d0a635ae4433c68c2d`
- **Runtime:** `OnDeviceSLMEngine (llama.cpp CPU)`, `BudgetPhoneProfile.DEFAULT_4GB_CPU_ONLY` (`gpuLayers = 0`, `threads = 2`, `contextSize = 768`)

## Comparison vs. M5 Baseline (`Gemma 3 270M IT Q4_K_M`)
| Metric | Gemma 3 270M IT (Q4_K_M) | SmolLM2 135M Instruct (Q4_K_M) |
| :--- | :--- | :--- |
| **File Size** | `241.4 MB` | `100.6 MB` |
| **JSON Valid (`orbit_bench_v1.jsonl`)** | `3/55` (`5.5%`) | `18/55` (`32.7%`) |
| **Cold Start** | `520 ms` | `104 ms` |
| **Decode Speed** | `22.29 tok/s` | `26.75 tok/s` |
| **Peak PSS** | `445.8 MB` | `333.7 MB` |
| **Failures** | `0` | `0` |

## Assessment
`SmolLM2 135M Instruct (Q4_K_M)` reduces Peak PSS by `112.1 MB`, cuts cold start by `80%` (`104 ms`), increases decode speed to `26.75 tok/s`, and improves v1 schema validity 6x (`18/55` vs `3/55`).
