package com.praxis.orbit.memory

import android.content.Context
import android.util.Log
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.TensorBuffer
import com.google.ai.edge.litert.TensorType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Real ~22.8 MB INT8 quantized `all-MiniLM-L6-v2` dense neural sentence embedder (384-dim)
 * executed on-device through Google LiteRT (`CompiledModel`) with pure-Kotlin WordPiece tokenization.
 *
 * Outputs L2-normalized signed INT8 vectors (`modelVersion = 2`) compatible with `LifeGraphEmbeddingEntity`.
 * Falls back transparently to [LocalSemanticEmbedder] if weights are still syncing or on JVM unit tests.
 */
class NeuralMiniLmEmbedder(
    private val context: Context,
    private val rootDir: File = embedderDir(context.filesDir)
) : SemanticEmbedder {

    override val dimensions: Int = 384
    override val modelVersion: Int = 2

    private enum class InputSchema {
        SERVING_INPUTS_MASK_IDS, // Nihal2000 MiniLM: signature="serving_default", "inputs"=attention_mask, "inputs_1"=input_ids, out="embedding"
        STANDARD_BERT            // Positional/standard: input_ids, attention_mask, [token_type_ids]
    }

    private val lock = Any()
    private var compiledModel: CompiledModel? = null
    private var tokenizer: WordPieceTokenizer? = null
    private var detectedSchema: InputSchema = InputSchema.SERVING_INPUTS_MASK_IDS
    private var activeSeqLen: Int = TARGET_SEQ_LEN

    @Volatile
    private var lastUsedMs: Long = 0L

    @Volatile
    private var pendingUnloadTask: java.util.concurrent.ScheduledFuture<*>? = null

    init {
        registerInstance(this)
    }

    fun isReady(): Boolean = isReady(rootDir)

    fun initializeIfAvailable(): Boolean {
        synchronized(lock) {
            if (compiledModel != null && tokenizer != null) return true
            if (!isReady(rootDir)) return false
            return runCatching {
                val tok = WordPieceTokenizer.fromVocabFile(File(rootDir, VOCAB_FILE)) ?: return false
                val model = CompiledModel.create(
                    File(rootDir, MODEL_FILE).absolutePath,
                    CompiledModel.Options(Accelerator.CPU)
                )
                val isServingPair = runCatching {
                    model.getInputTensorType("inputs", SIGNATURE_DEFAULT)
                    model.getInputTensorType("inputs_1", SIGNATURE_DEFAULT)
                    true
                }.getOrDefault(false)

                detectedSchema = if (isServingPair) {
                    resizeSafe(model, "inputs", intArrayOf(1, TARGET_SEQ_LEN), SIGNATURE_DEFAULT)
                    resizeSafe(model, "inputs_1", intArrayOf(1, TARGET_SEQ_LEN), SIGNATURE_DEFAULT)
                    activeSeqLen = TARGET_SEQ_LEN
                    InputSchema.SERVING_INPUTS_MASK_IDS
                } else {
                    for (name in listOf("input_ids", "attention_mask", "token_type_ids")) {
                        runCatching {
                            model.getInputTensorType(name, SIGNATURE_DEFAULT)
                            resizeSafe(model, name, intArrayOf(1, TARGET_SEQ_LEN), SIGNATURE_DEFAULT)
                        }
                    }
                    activeSeqLen = TARGET_SEQ_LEN
                    InputSchema.STANDARD_BERT
                }
                tokenizer = tok
                compiledModel = model
                scheduleIdleUnload()
                com.praxis.orbit.telemetry.OrbitEvalLogger.log(
                    context,
                    "MINILM_EMBEDDER_READY | model=${MODEL_FILE} | schema=$detectedSchema | seq=$activeSeqLen | dim=$dimensions | v=$modelVersion"
                )
                true
            }.onFailure { err ->
                com.praxis.orbit.telemetry.OrbitEvalLogger.logWarn(context, "MINILM_EMBEDDER_INIT_FALLBACK | ${err.message}")
                closeLocked()
            }.getOrDefault(false)
        }
    }

    override fun embed(text: String): QuantizedEmbedding {
        val cleaned = text.trim()
        if (cleaned.isBlank()) {
            return QuantizedEmbedding(ByteArray(dimensions), normScale = 0f, modelVersion = modelVersion)
        }
        synchronized(lock) {
            if (!initializeIfAvailable()) {
                return LocalSemanticEmbedder.embedHeuristicOnly(cleaned)
            }
            val model = compiledModel ?: return LocalSemanticEmbedder.embedHeuristicOnly(cleaned)
            val tok = tokenizer ?: return LocalSemanticEmbedder.embedHeuristicOnly(cleaned)
            scheduleIdleUnload()

            return if (detectedSchema == InputSchema.SERVING_INPUTS_MASK_IDS) {
                runServingNamedEmbed(model, tok, cleaned)
            } else {
                runPositionalEmbed(model, tok, cleaned)
            } ?: LocalSemanticEmbedder.embedHeuristicOnly(cleaned)
        }
    }

    private fun runServingNamedEmbed(
        model: CompiledModel,
        tok: WordPieceTokenizer,
        cleaned: String
    ): QuantizedEmbedding? {
        var maskBuf: TensorBuffer? = null
        var idsBuf: TensorBuffer? = null
        var outBuf: TensorBuffer? = null
        return try {
            resizeSafe(model, "inputs", intArrayOf(1, activeSeqLen), SIGNATURE_DEFAULT)
            resizeSafe(model, "inputs_1", intArrayOf(1, activeSeqLen), SIGNATURE_DEFAULT)
            maskBuf = model.createInputBuffer("inputs", SIGNATURE_DEFAULT)
            idsBuf = model.createInputBuffer("inputs_1", SIGNATURE_DEFAULT)
            outBuf = model.createOutputBuffer("embedding", SIGNATURE_DEFAULT)

            val maskProbe = probeBufferShape(maskBuf)
            val idsProbe = probeBufferShape(idsBuf)
            if (maskProbe.first < 8 || idsProbe.first < 8) return null
            val seqLen = minOf(maskProbe.first, idsProbe.first).coerceIn(16, 256)
            val encoded = tok.tokenize(cleaned, seqLength = seqLen)

            val maskType = runCatching { model.getInputTensorType("inputs", SIGNATURE_DEFAULT).elementType }.getOrNull()
            val idsType = runCatching { model.getInputTensorType("inputs_1", SIGNATURE_DEFAULT).elementType }.getOrNull()
            writeTokenBuffer(maskBuf, encoded.attentionMask, preferLong = maskType == TensorType.ElementType.INT64 || maskProbe.second)
            writeTokenBuffer(idsBuf, encoded.inputIds, preferLong = idsType == TensorType.ElementType.INT64 || idsProbe.second)

            model.run(
                inputs = mapOf("inputs" to maskBuf, "inputs_1" to idsBuf),
                outputs = mapOf("embedding" to outBuf),
                signature = SIGNATURE_DEFAULT
            )

            val rawFloats = outBuf.readFloat()
            val pooled = extractSentenceEmbedding(rawFloats, encoded.attentionMask, seqLen, dimensions)
                ?: return null
            quantizeL2Normalized(pooled, modelVersion)
        } catch (t: Throwable) {
            com.praxis.orbit.telemetry.OrbitEvalLogger.logWarn(context, "MINILM_EMBED_FALLBACK | ${t.message}")
            null
        } finally {
            runCatching { maskBuf?.close() }
            runCatching { idsBuf?.close() }
            runCatching { outBuf?.close() }
        }
    }

    private fun runPositionalEmbed(
        model: CompiledModel,
        tok: WordPieceTokenizer,
        cleaned: String
    ): QuantizedEmbedding? {
        var inputBufs: List<TensorBuffer> = emptyList()
        var outputBufs: List<TensorBuffer> = emptyList()
        return try {
            inputBufs = model.createInputBuffers()
            outputBufs = model.createOutputBuffers()
            if (inputBufs.isEmpty() || outputBufs.isEmpty()) return null

            val firstProbe = probeBufferShape(inputBufs[0])
            val seqLen = firstProbe.first
            if (seqLen < 8) return null
            val encoded = tok.tokenize(cleaned, seqLength = seqLen)

            writeTokenBuffer(inputBufs[0], encoded.inputIds, preferLong = firstProbe.second)
            if (inputBufs.size >= 2) {
                val p1 = probeBufferShape(inputBufs[1])
                writeTokenBuffer(inputBufs[1], encoded.attentionMask, preferLong = p1.second)
            }
            if (inputBufs.size >= 3) {
                val p2 = probeBufferShape(inputBufs[2])
                writeTokenBuffer(inputBufs[2], encoded.tokenTypeIds, preferLong = p2.second)
            }

            model.run(inputBufs, outputBufs)

            val rawFloats = outputBufs[0].readFloat()
            val pooled = extractSentenceEmbedding(rawFloats, encoded.attentionMask, seqLen, dimensions)
                ?: return null
            quantizeL2Normalized(pooled, modelVersion)
        } catch (t: Throwable) {
            com.praxis.orbit.telemetry.OrbitEvalLogger.logWarn(context, "MINILM_EMBED_FALLBACK | ${t.message}")
            null
        } finally {
            inputBufs.forEach { runCatching { it.close() } }
            outputBufs.forEach { runCatching { it.close() } }
        }
    }

    private fun resizeSafe(model: CompiledModel, inputName: String, dims: IntArray, signature: String) {
        runCatching {
            model.resizeInputTensor(inputName, dims, signature)
        }.onFailure {
            runCatching { model.resizeInputTensorNonStrict(inputName, dims, signature) }
        }
    }

    override fun cosineSimilarity(a: ByteArray, b: ByteArray): Double =
        LocalSemanticEmbedder.cosineSimilarity(a, b)

    private fun probeBufferShape(buf: TensorBuffer): Pair<Int, Boolean> {
        val asInt = runCatching { buf.readInt().size }.getOrNull()
        if (asInt != null && asInt > 0) return asInt to false
        val asLong = runCatching { buf.readLong().size }.getOrNull()
        if (asLong != null && asLong > 0) return asLong to true
        return WordPieceTokenizer.DEFAULT_SEQ_LEN to false
    }

    private fun writeTokenBuffer(buf: TensorBuffer, values: IntArray, preferLong: Boolean) {
        if (preferLong) {
            buf.writeLong(LongArray(values.size) { values[it].toLong() })
        } else {
            runCatching { buf.writeInt(values) }.onFailure {
                buf.writeLong(LongArray(values.size) { i -> values[i].toLong() })
            }
        }
    }

    private fun closeLocked() {
        pendingUnloadTask?.cancel(false)
        pendingUnloadTask = null
        runCatching { compiledModel?.close() }
        compiledModel = null
        tokenizer = null
    }

    private fun scheduleIdleUnload() {
        lastUsedMs = System.currentTimeMillis()
        pendingUnloadTask?.cancel(false)
        val self = java.lang.ref.WeakReference(this)
        pendingUnloadTask = idleScheduler.schedule({
            val inst = self.get() ?: return@schedule
            synchronized(inst.lock) {
                if (inst.compiledModel != null &&
                    (System.currentTimeMillis() - inst.lastUsedMs) >= IDLE_UNLOAD_MS
                ) {
                    inst.closeLocked()
                    com.praxis.orbit.telemetry.OrbitEvalLogger.log(
                        inst.context,
                        "MINILM_EMBEDDER_IDLE_UNLOAD | idleMs=${IDLE_UNLOAD_MS}"
                    )
                }
            }
        }, IDLE_UNLOAD_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    fun release() {
        synchronized(lock) { closeLocked() }
    }

    companion object {
        const val SIGNATURE_DEFAULT = "serving_default"
        const val TARGET_SEQ_LEN = 64
        const val IDLE_UNLOAD_MS = 60_000L
        private val idleScheduler = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "orbit-minilm-idle").apply { isDaemon = true }
        }
        const val MODEL_FILE = "all-MiniLM-L6-v2-quant.tflite"
        const val VOCAB_FILE = "vocab.txt"
        const val MODEL_URL =
            "https://huggingface.co/Nihal2000/all-MiniLM-L6-v2-quant.tflite/resolve/main/all-MiniLM-L6-v2-quant.tflite"
        const val VOCAB_URL =
            "https://huggingface.co/sentence-transformers/all-MiniLM-L6-v2/resolve/main/vocab.txt"

        fun embedderDir(filesDir: File): File = File(filesDir, "orbit_embedder")

        private val activeInstances = java.util.concurrent.CopyOnWriteArrayList<java.lang.ref.WeakReference<NeuralMiniLmEmbedder>>()

        private fun registerInstance(embedder: NeuralMiniLmEmbedder) {
            activeInstances.removeAll { it.get() == null }
            activeInstances.add(java.lang.ref.WeakReference(embedder))
        }

        fun releaseAllActive() {
            activeInstances.forEach { ref -> ref.get()?.release() }
            activeInstances.removeAll { it.get() == null }
        }

        fun isReady(rootDir: File): Boolean {
            val model = File(rootDir, MODEL_FILE)
            val vocab = File(rootDir, VOCAB_FILE)
            return model.exists() && model.length() > 10_000_000L &&
                vocab.exists() && vocab.length() > 50_000L
        }

        suspend fun downloadIfNeeded(
            rootDir: File,
            onProgress: (String) -> Unit = {}
        ): Result<File> = withContext(Dispatchers.IO) {
            runCatching {
                rootDir.mkdirs()
                if (isReady(rootDir)) return@runCatching rootDir

                val client = OkHttpClient.Builder()
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .connectTimeout(30, TimeUnit.SECONDS)
                    .readTimeout(120, TimeUnit.SECONDS)
                    .build()

                val targets = listOf(
                    VOCAB_FILE to VOCAB_URL,
                    MODEL_FILE to MODEL_URL
                )
                for ((fileName, url) in targets) {
                    val dest = File(rootDir, fileName)
                    if (dest.exists() && dest.length() > 1024L) continue
                    val tmp = File(rootDir, "$fileName.tmp")
                    onProgress("Syncing Neural Memory Embedder ($fileName)...")
                    val req = Request.Builder().url(url).build()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) error("HTTP ${resp.code} downloading $fileName")
                        val body = resp.body ?: error("Empty body for $fileName")
                        body.byteStream().use { input ->
                            FileOutputStream(tmp).use { out ->
                                val buf = ByteArray(64 * 1024)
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
                }
                if (!isReady(rootDir)) error("Neural embedder bundle incomplete after download.")
                rootDir
            }
        }

        /**
         * Handles both pre-pooled `[1, 384]` outputs and token-level `[1, seqLen, 384]` outputs
         * with masked mean pooling, testable purely on JVM.
         */
        fun extractSentenceEmbedding(
            rawOutputs: FloatArray,
            attentionMask: IntArray,
            seqLen: Int,
            dim: Int = 384
        ): FloatArray? {
            if (rawOutputs.size == dim) return rawOutputs
            if (rawOutputs.size >= seqLen * dim) {
                val pooled = FloatArray(dim)
                var validTokens = 0f
                for (t in 0 until seqLen) {
                    if (t >= attentionMask.size || attentionMask[t] == 0) continue
                    validTokens += 1f
                    val base = t * dim
                    for (d in 0 until dim) {
                        pooled[d] += rawOutputs[base + d]
                    }
                }
                val denom = if (validTokens > 0f) validTokens else 1f
                for (d in 0 until dim) pooled[d] /= denom
                return pooled
            }
            return null
        }

        fun quantizeL2Normalized(vec: FloatArray, modelVersion: Int = 2): QuantizedEmbedding {
            var sumSq = 0.0
            for (v in vec) sumSq += (v * v).toDouble()
            val norm = sqrt(sumSq).toFloat()
            if (norm == 0f) {
                return QuantizedEmbedding(ByteArray(vec.size), normScale = 0f, modelVersion = modelVersion)
            }
            var maxAbs = 0f
            val normalized = FloatArray(vec.size)
            for (i in vec.indices) {
                val n = vec[i] / norm
                normalized[i] = n
                val a = abs(n)
                if (a > maxAbs) maxAbs = a
            }
            val scale = if (maxAbs > 0f) maxAbs / 127f else 1f
            val quantized = ByteArray(vec.size) { i ->
                (normalized[i] / scale).roundToInt().coerceIn(-127, 127).toByte()
            }
            return QuantizedEmbedding(quantized, normScale = scale, modelVersion = modelVersion)
        }
    }
}
