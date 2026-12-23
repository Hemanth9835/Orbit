package com.praxis.orbit.modelmanager

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

enum class Gemma4GpuTier(
    val displayName: String,
    val shortLabel: String,
    val fileName: String,
    val downloadUrl: String,
    val sizeBytes: Long
) {
    E2B_GPU(
        displayName = "Gemma 4 E2B GPU (2.22 GB · Recommended)",
        shortLabel = "E2B (Fast & Light)",
        fileName = "gemma-4-E2B-it-gpu.litertlm",
        downloadUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it-gpu.litertlm",
        sizeBytes = 2_386_877_044L
    ),
    E4B_GPU(
        displayName = "Gemma 4 E4B GPU (3.12 GB · Deep Brain)",
        shortLabel = "E4B (Full Depth)",
        fileName = "gemma-4-E4B-it-gpu.litertlm",
        downloadUrl = "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/main/gemma-4-E4B-it-gpu.litertlm",
        sizeBytes = 3_357_796_980L
    );

    companion object {
        fun fromId(id: String?): Gemma4GpuTier =
            entries.firstOrNull { it.name.equals(id?.trim(), ignoreCase = true) } ?: E2B_GPU
    }
}

/**
 * 1-Click private downloader for official Apache-2.0 Google LiteRT-LM Gemma 4 GPU models.
 * Zero API keys, zero login, strictly 1 active .litertlm file on disk.
 */
object LiteRtModelDownloader {

    fun activeModelFile(rootDir: File, preferredTier: Gemma4GpuTier? = null): File? {
        if (!rootDir.exists()) return null
        if (preferredTier != null) {
            val preferred = File(rootDir, preferredTier.fileName)
            if (preferred.isFile && preferred.length() > 100_000_000L) {
                return preferred
            }
        }
        return rootDir.listFiles { f ->
            f.isFile && f.extension.equals("litertlm", ignoreCase = true) && f.length() > 100_000_000L
        }?.maxByOrNull { it.lastModified() }
    }

    fun hasTierInstalled(rootDir: File, tier: Gemma4GpuTier): Boolean {
        val f = File(rootDir, tier.fileName)
        return f.isFile && f.length() > 100_000_000L
    }

    suspend fun downloadGemma4Gpu(
        rootDir: File,
        tier: Gemma4GpuTier,
        onProgress: (String) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            rootDir.mkdirs()
            val destination = File(rootDir, tier.fileName)
            val tempFile = File(rootDir, "${tier.fileName}.tmp")

            val client = OkHttpClient.Builder()
                .followRedirects(true)
                .followSslRedirects(true)
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(180, TimeUnit.SECONDS)
                .build()

            onProgress("Connecting to download ${tier.displayName}...")
            val request = Request.Builder().url(tier.downloadUrl).build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    error("Download failed (HTTP ${response.code})")
                }
                val body = response.body ?: error("Empty response body")
                val total = body.contentLength().takeIf { it > 0L } ?: tier.sizeBytes
                var copied = 0L
                var lastPct = -1
                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(128 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            copied += read
                            val pct = ((copied * 100L) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                val mbDone = copied / (1024 * 1024)
                                val mbTotal = total / (1024 * 1024)
                                onProgress("Downloading ${tier.displayName}: $pct% ($mbDone / $mbTotal MB)")
                            }
                        }
                        output.flush()
                    }
                }
            }

            if (tempFile.length() < 100_000_000L) {
                tempFile.delete()
                error("Downloaded file incomplete.")
            }

            // Purge any other .litertlm model so strictly 1 GPU model exists on disk
            rootDir.listFiles { f -> f.isFile && f != tempFile }?.forEach { it.delete() }

            if (!tempFile.renameTo(destination)) {
                tempFile.copyTo(destination, overwrite = true)
                tempFile.delete()
            }
            destination
        }
    }
}
