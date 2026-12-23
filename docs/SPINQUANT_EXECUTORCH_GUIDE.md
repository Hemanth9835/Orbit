# Meta Llama 3.2 1B SpinQuant (`.pte`) Guide for ORBIT (ExecuTorch)

ORBIT supports **PyTorch ExecuTorch (`org.pytorch:executorch-android:1.5.1`)** side-by-side with `llama.cpp` so **6–8 GB+ Android phones** can run Meta's **`Llama-3.2-1B-Instruct-SpinQuant_INT4_EO8`** (~0.3 s TTFT, up to ~50 tok/s on flagship Arm KleidiAI CPUs) while **4 GB (< ₹10,000) phones** remain safely on `Qwen3-0.6B-Q4_K_M.gguf` (~650 MB RAM).

## 1. Export `.pte` from Meta's Official SpinQuant Checkpoint (PC / Colab)
1. Request access to `meta-llama/Llama-3.2-1B-Instruct-SpinQuant_INT4_EO8` on Hugging Face.
2. Install ExecuTorch + Optimum ExecuTorch:
   ```bash
   pip install executorch optimum-executorch huggingface_hub
   huggingface-cli login
   ```
3. Export the XNNPACK + KleidiAI `.pte` binary + tokenizer:
   ```bash
   optimum-cli export executorch \
     --model meta-llama/Llama-3.2-1B-Instruct-SpinQuant_INT4_EO8 \
     --task text-generation \
     --recipe xnnpack \
     --output_dir ./llama32_1b_spinquant_pte
   ```
   This outputs:
   - `model.pte` (~1.08–1.14 GB)
   - `tokenizer.model` (or `tokenizer.json`, ~2.2 MB)

## 2. Import Into ORBIT (Zero Storage Permissions Required)
1. Copy `model.pte` and `tokenizer.model` onto your Android phone (e.g., `Downloads/`).
2. Open **ORBIT → AI Setup** → **Meta SpinQuant (.pte) — PyTorch ExecuTorch**.
3. Tap **Import .pte** and select `model.pte` (ORBIT streams it into private encrypted app storage via a 64 KB buffer).
4. Tap **Import Tokenizer** and select `tokenizer.model`.
5. Tap **Activate ExecuTorch SpinQuant Engine** — ORBIT automatically unloads `llama.cpp` first (so two native runtimes never share RAM) and switches both Chat and **Orbit Calls Me** to ExecuTorch SpinQuant.
