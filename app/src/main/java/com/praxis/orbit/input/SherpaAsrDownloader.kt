package com.praxis.orbit.input

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/**
 * 1-Click downloader for Sherpa-ONNX Whisper Base EN INT8 (~153 MB total).
 * Trained on 680k hours of global/Indian English speech with proper punctuation & capitalization.
 * Automatically purges old Zipformer files to keep storage lean.
 */
object SherpaAsrDownloader {

    private const val BASE_URL =
        "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base.en/resolve/main"
    const val SILERO_VAD_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"

    const val ENCODER_FILE = "base.en-encoder.int8.onnx"
    const val DECODER_FILE = "base.en-decoder.int8.onnx"
    const val TOKENS_FILE = "base.en-tokens.txt"
    const val SILERO_VAD_FILE = "silero_vad.onnx"

    private val REQUIRED_FILES = listOf(TOKENS_FILE, ENCODER_FILE, DECODER_FILE)
    private val PRESERVED_FILES = setOf(
        TOKENS_FILE,
        ENCODER_FILE,
        DECODER_FILE,
        SILERO_VAD_FILE,
        ContactHotwordsManager.HOTWORDS_FILE
    )

    fun asrDir(filesDir: File): File = File(filesDir, "sherpa_asr")

    fun sileroVadFile(rootDir: File): File = File(rootDir, SILERO_VAD_FILE)

    fun hasSileroVad(rootDir: File): Boolean {
        val f = sileroVadFile(rootDir)
        return f.exists() && f.length() > 100_000L
    }

    fun isReady(rootDir: File): Boolean {
        if (!rootDir.exists()) return false
        return REQUIRED_FILES.all { name ->
            val f = File(rootDir, name)
            f.exists() && f.length() > 1024L
        }
    }

    suspend fun ensureSileroVad(
        rootDir: File,
        onProgress: (String) -> Unit = {}
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            rootDir.mkdirs()
            val dest = sileroVadFile(rootDir)
            if (hasSileroVad(rootDir)) return@runCatching dest

            onProgress("Downloading Silero Neural VAD (~640 KB)...")
            val client = OkHttpClient.Builder()
                .followRedirects(true)
                .followSslRedirects(true)
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .build()
            val tmp = File(rootDir, "$SILERO_VAD_FILE.tmp")
            val req = Request.Builder().url(SILERO_VAD_URL).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code} downloading $SILERO_VAD_FILE")
                val body = resp.body ?: error("Empty body for $SILERO_VAD_FILE")
                body.byteStream().use { input ->
                    FileOutputStream(tmp).use { out ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            val r = input.read(buf)
                            if (r <= 0) break
                            out.write(buf, 0, r)
                        }
                        out.flush()
                    }
                }
            }
            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            if (!hasSileroVad(rootDir)) error("Silero VAD file incomplete after download.")
            dest
        }
    }

    suspend fun downloadZipformerEn(
        rootDir: File,
        onProgress: (String) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            rootDir.mkdirs()
            val client = OkHttpClient.Builder()
                .followRedirects(true)
                .followSslRedirects(true)
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .build()

            for ((idx, fileName) in REQUIRED_FILES.withIndex()) {
                val dest = File(rootDir, fileName)
                val tmp = File(rootDir, "$fileName.tmp")
                onProgress("Downloading Whisper Voice (${idx + 1}/3): $fileName...")
                val req = Request.Builder().url("$BASE_URL/$fileName").build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code} downloading $fileName")
                    val body = resp.body ?: error("Empty body for $fileName")
                    val total = body.contentLength()
                    var copied = 0L
                    var lastPct = -1
                    body.byteStream().use { input ->
                        FileOutputStream(tmp).use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val r = input.read(buf)
                                if (r <= 0) break
                                out.write(buf, 0, r)
                                copied += r
                                if (total > 5_000_000L) {
                                    val pct = ((copied * 100L) / total).toInt().coerceIn(0, 100)
                                    if (pct != lastPct) {
                                        lastPct = pct
                                        onProgress("Downloading Whisper Base Voice: $pct% (${copied / (1024 * 1024)} / ${total / (1024 * 1024)} MB)")
                                    }
                                }
                            }
                            out.flush()
                        }
                    }
                }
                if (dest.exists()) dest.delete()
                if (!tmp.renameTo(dest)) {
                    tmp.copyTo(dest, overwrite = true)
                    tmp.delete()
                }
            }
            // Purge any legacy Zipformer files while preserving Whisper, Silero VAD, and contact hotwords
            rootDir.listFiles { f -> f.isFile && f.name !in PRESERVED_FILES }?.forEach { it.delete() }
            ensureSileroVad(rootDir, onProgress)
            if (!isReady(rootDir)) error("Whisper voice files incomplete after download.")
            rootDir
        }
    }
}
