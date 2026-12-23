# M6 Benchmark Results

## Device & Environment
- **Device:** Redmi Note 13 Pro+ 5G (`23090RA98I`)
- **Engine:** `OnDeviceSLMEngine (llama.cpp CPU)`
- **Profile:** `BudgetPhoneProfile.DEFAULT_4GB_CPU_ONLY` (`threads = 2`, `gpuLayers = 0`, `ctx = 768`)
- **Benchmark Suite:** `orbit_bench_v1.jsonl` (55 prompts)

## Verified Results (`SmolLM2 135M Instruct Q4_K_M`)
- **JSON Valid:** `18/55` (`32.7%`)
- **Cold Start:** `104 ms`
- **Median TTFT:** `4394 ms`
- **Decode Speed:** `26.75 tok/s`
- **Peak PSS:** `333.7 MB`
- **VmHWM:** `550.7 MB`
- **Temp Δ:** `1.8°C`
- **Failures:** `0`
