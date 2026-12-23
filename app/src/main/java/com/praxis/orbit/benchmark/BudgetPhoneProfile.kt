package com.praxis.orbit.benchmark

/**
 * Constrained runtime configuration mimicking an entry-level ₹5,000–₹6,000 Android phone:
 * - 4 GB total system RAM (~950 MB max safe app PSS ceiling before Android LMKD kills process)
 * - Strictly CPU-only (gpuLayers = 0, no Vulkan/GPU/NPU reliance)
 * - 2 CPU threads + compact 768-token context to minimize KV-cache memory while fitting 1-shot prompts
 */
data class BudgetPhoneProfile(
    val profileName: String = "Budget 4 GB Entry Phone (CPU-Only)",
    val contextSize: Int = 768,
    val threads: Int = 2,
    val gpuLayers: Int = 0,
    val temperature: Float = 0.0f,
    val topP: Float = 1.0f,
    val topK: Int = 1,
    val seed: Int = 42,
    val maxTokens: Int = 220,
    val maxAllowedModelBytes: Long = 400L * 1024L * 1024L,
    val maxAllowedPeakPssMb: Int = 950
) {
    fun isCandidateWithinDownloadBudget(sizeBytes: Long): Boolean {
        return sizeBytes in 1L..maxAllowedModelBytes
    }

    companion object {
        val DEFAULT_4GB_CPU_ONLY = BudgetPhoneProfile()

        val MIDRANGE_8GB_PROFILE = BudgetPhoneProfile(
            profileName = "Midrange 6–8 GB+ Phone (CPU-Fast)",
            contextSize = 2048,
            threads = 6,
            gpuLayers = 0,
            temperature = 0.6f,
            topP = 0.9f,
            topK = 40,
            seed = 42,
            maxTokens = 280,
            maxAllowedModelBytes = 2600L * 1024L * 1024L,
            maxAllowedPeakPssMb = 2200
        )

        /**
         * Hardware-adaptive runtime profile selector:
         * Strictly protects <₹10k 4 GB phones with DEFAULT_4GB_CPU_ONLY while unlocking
         * larger context windows and 4 threads on 6 GB+ devices.
         */
        fun selectForDeviceRam(totalRamMb: Long): BudgetPhoneProfile {
            return if (totalRamMb >= 6000L) MIDRANGE_8GB_PROFILE else DEFAULT_4GB_CPU_ONLY
        }
    }
}
