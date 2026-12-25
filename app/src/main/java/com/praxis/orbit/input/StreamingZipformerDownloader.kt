package com.praxis.orbit.input

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/**
 * Downloads the Stage-1 true-streaming Zipformer EN INT8 pack (~74 MB total)
 * into a dedicated `files/sherpa_asr_stream/` folder so the Stage-2 Whisper Base EN INT8
 * + Silero VAD pack in `files/sherpa_asr/` remains completely untouched.
 */
object StreamingZipformerDownloader {

    private const val BASE_URL =
        "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-2023-06-26/resolve/main"

    const val ENCODER_FILE = "encoder-epoch-99-avg-1-chunk-16-left-128.int8.onnx"
    const val DECODER_FILE = "decoder-epoch-99-avg-1-chunk-16-left-128.onnx"
    const val JOINER_FILE = "joiner-epoch-99-avg-1-chunk-16-left-128.onnx"
    const val TOKENS_FILE = "tokens.txt"

    private val REQUIRED_FILES = listOf(TOKENS_FILE, ENCODER_FILE, DECODER_FILE, JOINER_FILE)

    fun streamDir(filesDir: File): File = File(filesDir, "sherpa_asr_stream")

    fun encoderFile(dir: File): File = File(dir, ENCODER_FILE)
    fun decoderFile(dir: File): File = File(dir, DECODER_FILE)
    fun joinerFile(dir: File): File = File(dir, JOINER_FILE)
    fun tokensFile(dir: File): File = File(dir, TOKENS_FILE)

    fun isReady(dir: File): Boolean {
        if (!dir.exists()) return false
        return encoderFile(dir).let { it.exists() && it.length() > 10_000_000L } &&
            decoderFile(dir).let { it.exists() && it.length() > 500_000L } &&
            joinerFile(dir).let { it.exists() && it.length() > 300_000L } &&
            tokensFile(dir).let { it.exists() && it.length() > 1_000L }
    }

    suspend fun download(
        dir: File,
        onProgress: (String) -> Unit = {}
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            dir.mkdirs()
            val client = OkHttpClient.Builder()
                .followRedirects(true)
                .followSslRedirects(true)
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .build()

            for ((idx, fileName) in REQUIRED_FILES.withIndex()) {
                val dest = File(dir, fileName)
                val tmp = File(dir, "$fileName.tmp")
                onProgress("Downloading Live Voice (${idx + 1}/${REQUIRED_FILES.size}): $fileName...")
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
                                        onProgress("Downloading Live Voice: $pct% (${copied / (1024 * 1024)} / ${total / (1024 * 1024)} MB)")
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
            if (!isReady(dir)) error("Streaming Zipformer files incomplete after download.")
            dir
        }
    }
}
