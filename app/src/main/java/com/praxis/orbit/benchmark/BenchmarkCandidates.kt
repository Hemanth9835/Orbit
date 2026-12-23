package com.praxis.orbit.benchmark

import com.praxis.orbit.modelmanager.ModelManifest

data class BenchmarkCandidate(
    val manifest: ModelManifest,
    val licenseName: String,
    val useNoThinkTag: Boolean,
    val notes: String
)

/**
 * Single verified local SLM candidate for Orbit: Qwen3 0.6B (Q4_K_M, /no_think).
 * Exact size and SHA-256 hash verified against Hugging Face repository and installed on device.
 */
object BenchmarkCandidates {

    val primaryCandidate: BenchmarkCandidate = BenchmarkCandidate(
        manifest = ModelManifest(
            modelId = "qwen3-0.6b-q4km",
            displayName = "Qwen3 0.6B (Q4_K_M, /no_think)",
            version = "1.0.0",
            runtime = "llama.cpp",
            format = "gguf",
            fileName = "Qwen3-0.6B-Q4_K_M.gguf",
            downloadUrl = "https://huggingface.co/unsloth/Qwen3-0.6B-GGUF/resolve/main/Qwen3-0.6B-Q4_K_M.gguf",
            sizeBytes = 396_705_472L,
            sha256 = "ac2d97712095a558e31573f62f466a3f9d93990898b0ec79d7c974c1780d524a",
            minimumAppVersion = "0.1.0"
        ),
        licenseName = "Apache-2.0",
        useNoThinkTag = true,
        notes = "Primary on-device SLM (378.3 MB, Apache-2.0) running with /no_think for fast local inference."
    )

    val gemma3OneBCandidate: BenchmarkCandidate = BenchmarkCandidate(
        manifest = ModelManifest(
            modelId = "gemma3-1b-it-q4km",
            displayName = "Gemma 3 1B IT (Fast Human Voice • 769 MB)",
            version = "1.0.0",
            runtime = "llama.cpp",
            format = "gguf",
            fileName = "gemma-3-1b-it-Q4_K_M.gguf",
            downloadUrl = "https://huggingface.co/unsloth/gemma-3-1b-it-GGUF/resolve/main/gemma-3-1b-it-Q4_K_M.gguf",
            sizeBytes = 806_058_272L,
            sha256 = "8270790f3ab69fdfe860b7b64008d9a19986d8df7e407bb018184caa08798ebd",
            minimumAppVersion = "0.1.0"
        ),
        licenseName = "Gemma",
        useNoThinkTag = false,
        notes = "Recommended default (769 MB): warm Gemma 3 human tone, ~4x faster than 4B, fits cleanly on 4-12 GB phones."
    )

    val gemma3FourBCandidate: BenchmarkCandidate = BenchmarkCandidate(
        manifest = ModelManifest(
            modelId = "gemma3-4b-it-q4km",
            displayName = "Gemma 3 4B IT (Deep Quality • 2.49 GB)",
            version = "1.0.0",
            runtime = "llama.cpp",
            format = "gguf",
            fileName = "gemma-3-4b-it-Q4_K_M.gguf",
            downloadUrl = "https://huggingface.co/unsloth/gemma-3-4b-it-GGUF/resolve/main/gemma-3-4b-it-Q4_K_M.gguf",
            sizeBytes = 2_489_894_016L,
            sha256 = "04a43a22e8d2003deda5acc262f68ec1005fa76c735a9962a8c77042a74a7d19",
            minimumAppVersion = "0.1.0"
        ),
        licenseName = "Gemma",
        useNoThinkTag = false,
        notes = "High-depth model (2.49 GB, slower on CPU). Best for 12 GB+ flagships."
    )

    val budgetTierCandidates: List<BenchmarkCandidate> = listOf(gemma3OneBCandidate, gemma3FourBCandidate, primaryCandidate)

    fun findByModelId(modelId: String): BenchmarkCandidate? {
        return budgetTierCandidates.firstOrNull { it.manifest.modelId == modelId }
    }
}
