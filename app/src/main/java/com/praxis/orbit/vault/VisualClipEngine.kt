package com.praxis.orbit.vault

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

data class VisualClipFileSpec(
    val fileName: String,
    val url: String,
    val expectedBytes: Long
)

data class VisualClipPackStatus(
    val installed: Boolean,
    val packName: String,
    val approxSizeLabel: String,
    val modelDirPath: String,
    val totalBytesOnDisk: Long = 0L
)

/**
 * Batch 2 — Live On-Device `Xenova/mobileclip_s0` INT8 Vision-Language Engine:
 * - Zero APK model bloat (`filesDir/orbit_visual_clip/`, 54.23 MiB total).
 * - Uses `com.microsoft.onnxruntime:onnxruntime-android:1.28.0` Java bindings sharing
 *   `sherpa-onnx`'s `libonnxruntime.so` (`1.28.2`) via `pickFirsts`!
 * - Vision preprocessing strictly matches `preprocessor_config.json`:
 *   center-crop -> 256×256 RGB float32 `[0.0, 1.0]` NCHW `[1, 3, 256, 256]` (`do_normalize = false`).
 * - Text encoding uses pure-Kotlin [ClipBpeTokenizer] -> `[1, 77]` int64.
 * - Outputs L2-normalized signed INT8 Base64 512-dim vectors for [PhotoMemoryEngine].
 */
object VisualClipEngine {

    private const val DIR_NAME = "orbit_visual_clip"
    const val IMAGE_ENCODER_FILE = "vision_model_int8.onnx"
    const val TEXT_ENCODER_FILE = "text_model_int8.onnx"
    const val TOKENIZER_FILE = "tokenizer.json"
    private const val PACK_NAME = "MobileCLIP-S0 INT8"
    private const val APPROX_SIZE = "54.2 MiB Wi-Fi pack"
    private const val IMAGE_SIZE = 256

    val PACK_FILES: List<VisualClipFileSpec> = listOf(
        VisualClipFileSpec(
            fileName = IMAGE_ENCODER_FILE,
            url = "https://huggingface.co/Xenova/mobileclip_s0/resolve/main/onnx/vision_model_int8.onnx",
            expectedBytes = 11_846_808L
        ),
        VisualClipFileSpec(
            fileName = TEXT_ENCODER_FILE,
            url = "https://huggingface.co/Xenova/mobileclip_s0/resolve/main/onnx/text_model_int8.onnx",
            expectedBytes = 42_799_230L
        ),
        VisualClipFileSpec(
            fileName = TOKENIZER_FILE,
            url = "https://huggingface.co/Xenova/mobileclip_s0/resolve/main/tokenizer.json",
            expectedBytes = 2_224_081L
        )
    )

    val TOTAL_EXPECTED_BYTES: Long = PACK_FILES.sumOf { it.expectedBytes }

    private val sessionLock = Any()

    @Volatile
    private var ortEnv: OrtEnvironment? = null

    @Volatile
    private var visionSession: OrtSession? = null

    @Volatile
    private var textSession: OrtSession? = null

    @Volatile
    private var clipTokenizer: ClipBpeTokenizer? = null

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun modelDir(filesDir: File): File = File(filesDir, DIR_NAME)

    fun isReady(filesDir: File): Boolean {
        val dir = modelDir(filesDir)
        return PACK_FILES.all { spec ->
            val f = File(dir, spec.fileName)
            f.exists() && f.length() >= (spec.expectedBytes * 0.98).toLong()
        }
    }

    fun totalBytesOnDisk(filesDir: File): Long {
        val dir = modelDir(filesDir)
        return PACK_FILES.sumOf { File(dir, it.fileName).takeIf { f -> f.exists() }?.length() ?: 0L }
    }

    fun status(context: Context): VisualClipPackStatus {
        val dir = modelDir(context.filesDir)
        return VisualClipPackStatus(
            installed = isReady(context.filesDir),
            packName = PACK_NAME,
            approxSizeLabel = APPROX_SIZE,
            modelDirPath = dir.absolutePath,
            totalBytesOnDisk = totalBytesOnDisk(context.filesDir)
        )
    }

    fun isUnmeteredWifi(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    fun closeSessions() {
        synchronized(sessionLock) {
            runCatching { visionSession?.close() }
            runCatching { textSession?.close() }
            visionSession = null
            textSession = null
            clipTokenizer = null
        }
    }

    private fun ensureEnvAndTokenizer(context: Context): Pair<OrtEnvironment, ClipBpeTokenizer>? {
        synchronized(sessionLock) {
            if (!isReady(context.filesDir)) return null
            val env = ortEnv ?: runCatching { OrtEnvironment.getEnvironment() }.getOrNull()?.also { ortEnv = it }
                ?: return null
            val tok = clipTokenizer ?: ClipBpeTokenizer.fromTokenizerJsonFile(
                File(modelDir(context.filesDir), TOKENIZER_FILE)
            )?.also { clipTokenizer = it } ?: return null
            return env to tok
        }
    }

    private fun getOrCreateVisionSession(context: Context): Pair<OrtEnvironment, OrtSession>? {
        synchronized(sessionLock) {
            if (!isReady(context.filesDir)) return null
            val env = ortEnv ?: runCatching { OrtEnvironment.getEnvironment() }.getOrNull()?.also { ortEnv = it }
                ?: return null
            val existing = visionSession
            if (existing != null) return env to existing
            val modelPath = File(modelDir(context.filesDir), IMAGE_ENCODER_FILE).absolutePath
            return runCatching {
                val opts = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(2)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                }
                val session = env.createSession(modelPath, opts)
                visionSession = session
                com.praxis.orbit.telemetry.OrbitEvalLogger.log(
                    context,
                    "VISUAL_CLIP_VISION_READY | inputs=${session.inputNames} | outputs=${session.outputNames}"
                )
                env to session
            }.onFailure { err ->
                com.praxis.orbit.telemetry.OrbitEvalLogger.logWarn(context, "VISUAL_CLIP_VISION_INIT_ERR | ${err.message}")
            }.getOrNull()
        }
    }

    private fun getOrCreateTextSession(context: Context): Triple<OrtEnvironment, OrtSession, ClipBpeTokenizer>? {
        synchronized(sessionLock) {
            val (env, tok) = ensureEnvAndTokenizer(context) ?: return null
            val existing = textSession
            if (existing != null) return Triple(env, existing, tok)
            val modelPath = File(modelDir(context.filesDir), TEXT_ENCODER_FILE).absolutePath
            return runCatching {
                val opts = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(2)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                }
                val session = env.createSession(modelPath, opts)
                textSession = session
                com.praxis.orbit.telemetry.OrbitEvalLogger.log(
                    context,
                    "VISUAL_CLIP_TEXT_READY | inputs=${session.inputNames} | outputs=${session.outputNames}"
                )
                Triple(env, session, tok)
            }.onFailure { err ->
                com.praxis.orbit.telemetry.OrbitEvalLogger.logWarn(context, "VISUAL_CLIP_TEXT_INIT_ERR | ${err.message}")
            }.getOrNull()
        }
    }

    /**
     * Runs real `vision_model_int8.onnx` on a Bitmap -> 512-dim L2-normalized INT8 Base64 vector.
     */
    fun encodeBitmap(context: Context, bitmap: Bitmap): String? {
        val (env, session) = getOrCreateVisionSession(context) ?: return null
        val chw = bitmapToNchwFloatBuffer(bitmap, IMAGE_SIZE)
        val inputName = session.inputNames.firstOrNull { it.contains("pixel", true) }
            ?: session.inputNames.firstOrNull()
            ?: return null
        return synchronized(sessionLock) {
            runCatching {
                OnnxTensor.createTensor(env, chw, longArrayOf(1L, 3L, IMAGE_SIZE.toLong(), IMAGE_SIZE.toLong())).use { tensor ->
                    session.run(mapOf(inputName to tensor)).use { result ->
                        val emb = extractFirstFloatEmbedding(result) ?: return@use null
                        encodeInt8Vector(emb)
                    }
                }
            }.onFailure { err ->
                com.praxis.orbit.telemetry.OrbitEvalLogger.logWarn(context, "VISUAL_CLIP_VISION_RUN_ERR | ${err.message}")
            }.getOrNull()
        }
    }

    fun encodeImageUri(context: Context, uri: Uri): String? {
        if (!isReady(context.filesDir)) return null
        val bmp = runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val minSide = minOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
            var sample = 1
            while (minSide / (sample * 2) >= IMAGE_SIZE) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        }.getOrNull() ?: return null
        return try {
            encodeBitmap(context, bmp)
        } finally {
            bmp.recycle()
        }
    }

    /**
     * Runs real `text_model_int8.onnx` on a query -> 512-dim L2-normalized INT8 Base64 vector.
     */
    fun encodeText(context: Context, query: String): String? {
        val clean = query.trim()
        if (clean.length < 2) return null
        val (env, session, tok) = getOrCreateTextSession(context) ?: return null
        val ids = tok.encode(clean)
        val mask = tok.buildAttentionMask(ids)
        return synchronized(sessionLock) {
            runCatching {
                val feeds = LinkedHashMap<String, OnnxTensor>()
                try {
                    val shape = longArrayOf(1L, ids.size.toLong())
                    val idInput = session.inputNames.firstOrNull { it.contains("input", true) || it.contains("id", true) }
                        ?: session.inputNames.firstOrNull()
                        ?: return@runCatching null
                    feeds[idInput] = OnnxTensor.createTensor(env, LongBuffer.wrap(ids), shape)
                    val maskInput = session.inputNames.firstOrNull { it.contains("mask", true) }
                    if (maskInput != null) {
                        feeds[maskInput] = OnnxTensor.createTensor(env, LongBuffer.wrap(mask), shape)
                    }
                    session.run(feeds).use { result ->
                        val emb = extractFirstFloatEmbedding(result) ?: return@use null
                        encodeInt8Vector(emb)
                    }
                } finally {
                    feeds.values.forEach { runCatching { it.close() } }
                }
            }.onFailure { err ->
                com.praxis.orbit.telemetry.OrbitEvalLogger.logWarn(context, "VISUAL_CLIP_TEXT_RUN_ERR | ${err.message}")
            }.getOrNull()
        }
    }

    private fun extractFirstFloatEmbedding(result: OrtSession.Result): FloatArray? {
        val first = result.get(0)?.value ?: return null
        return when (first) {
            is Array<*> -> (first.firstOrNull() as? FloatArray)
            is FloatArray -> first
            else -> null
        }?.takeIf { it.isNotEmpty() }
    }

    private fun bitmapToNchwFloatBuffer(src: Bitmap, targetSize: Int): FloatBuffer {
        val w = src.width.coerceAtLeast(1)
        val h = src.height.coerceAtLeast(1)
        val cropSide = minOf(w, h)
        val cropX = (w - cropSide) / 2
        val cropY = (h - cropSide) / 2
        val cropped = Bitmap.createBitmap(src, cropX, cropY, cropSide, cropSide)
        val resized = if (cropped.width != targetSize || cropped.height != targetSize) {
            Bitmap.createScaledBitmap(cropped, targetSize, targetSize, true)
        } else cropped

        val pixels = IntArray(targetSize * targetSize)
        resized.getPixels(pixels, 0, targetSize, 0, 0, targetSize, targetSize)
        if (resized !== cropped && resized !== src) resized.recycle()
        if (cropped !== src) cropped.recycle()

        val plane = targetSize * targetSize
        val buf = FloatBuffer.allocate(3 * plane)
        val scale = 1f / 255f
        for (i in 0 until plane) {
            val px = pixels[i]
            buf.put(i, Color.red(px) * scale)
            buf.put(plane + i, Color.green(px) * scale)
            buf.put(2 * plane + i, Color.blue(px) * scale)
        }
        buf.rewind()
        return buf
    }

    suspend fun downloadPack(
        context: Context,
        requireWifi: Boolean = true,
        onProgress: suspend (percent: Int, label: String) -> Unit = { _, _ -> }
    ): Result<VisualClipPackStatus> = withContext(Dispatchers.IO) {
        if (isReady(context.filesDir)) {
            onProgress(100, "Ready")
            return@withContext Result.success(status(context))
        }
        if (requireWifi && !isUnmeteredWifi(context)) {
            return@withContext Result.failure(IllegalStateException("Connect to Wi-Fi to download $APPROX_SIZE."))
        }

        val dir = modelDir(context.filesDir).apply { mkdirs() }
        runCatching {
            var completedBytes = 0L
            for (spec in PACK_FILES) {
                val target = File(dir, spec.fileName)
                if (target.exists() && target.length() >= (spec.expectedBytes * 0.98).toLong()) {
                    completedBytes += target.length()
                    continue
                }
                val tmp = File(dir, "${spec.fileName}.tmp")
                val req = Request.Builder().url(spec.url).build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("Download failed (${resp.code}) for ${spec.fileName}")
                    }
                    val body = resp.body ?: throw IllegalStateException("Empty response for ${spec.fileName}")
                    val buf = ByteArray(64 * 1024)
                    var fileBytes = 0L
                    FileOutputStream(tmp).use { out ->
                        body.byteStream().use { input ->
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                out.write(buf, 0, read)
                                fileBytes += read
                                val pct = (((completedBytes + fileBytes) * 100L) / TOTAL_EXPECTED_BYTES)
                                    .toInt().coerceIn(0, 99)
                                onProgress(pct, "Downloading ${spec.fileName} ($pct%)")
                            }
                        }
                    }
                    if (fileBytes < (spec.expectedBytes * 0.98).toLong()) {
                        tmp.delete()
                        throw IllegalStateException("Incomplete download for ${spec.fileName}: $fileBytes bytes")
                    }
                    if (target.exists()) target.delete()
                    if (!tmp.renameTo(target)) {
                        tmp.copyTo(target, overwrite = true)
                        tmp.delete()
                    }
                    completedBytes += fileBytes
                }
            }
            onProgress(100, "Ready")
            status(context)
        }
    }

    fun encodeInt8Vector(floatVec: FloatArray): String {
        val norm = sqrt(floatVec.fold(0.0) { acc, v -> acc + v * v }).toFloat().coerceAtLeast(1e-6f)
        val bytes = ByteArray(floatVec.size) { i ->
            ((floatVec[i] / norm) * 127f).toInt().coerceIn(-127, 127).toByte()
        }
        return Base64.getEncoder().encodeToString(bytes)
    }

    fun cosineSimilarityInt8(aBase64: String?, bBase64: String?): Double {
        if (aBase64.isNullOrBlank() || bBase64.isNullOrBlank()) return 0.0
        val a = runCatching { Base64.getDecoder().decode(aBase64) }.getOrNull() ?: return 0.0
        val b = runCatching { Base64.getDecoder().decode(bBase64) }.getOrNull() ?: return 0.0
        if (a.isEmpty() || a.size != b.size) return 0.0
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in a.indices) {
            val av = a[i].toDouble()
            val bv = b[i].toDouble()
            dot += av * bv
            normA += av * av
            normB += bv * bv
        }
        val denom = sqrt(normA) * sqrt(normB)
        return if (denom > 1e-6) (dot / denom).coerceIn(-1.0, 1.0) else 0.0
    }
}
