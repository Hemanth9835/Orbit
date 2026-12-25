package com.praxis.orbit.memory

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class QuantizedEmbedding(
    val vectorInt8: ByteArray,
    val normScale: Float,
    val modelVersion: Int
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is QuantizedEmbedding) return false
        return vectorInt8.contentEquals(other.vectorInt8) &&
            normScale == other.normScale &&
            modelVersion == other.modelVersion
    }

    override fun hashCode(): Int {
        var result = vectorInt8.contentHashCode()
        result = 31 * result + normScale.hashCode()
        result = 31 * result + modelVersion
        return result
    }
}

interface SemanticEmbedder {
    val dimensions: Int
    val modelVersion: Int
    fun embed(text: String): QuantizedEmbedding
    fun cosineSimilarity(a: ByteArray, b: ByteArray): Double
}

/**
 * Unified 384-dim INT8 semantic embedder facade:
 * - Uses [NeuralMiniLmEmbedder] (real ~22.8 MB INT8 `all-MiniLM-L6-v2` via LiteRT, `modelVersion = 2`)
 *   once attached and ready on-device.
 * - Falls back seamlessly to zero-dependency 384-dim heuristic INT8 projection (`modelVersion = 1`)
 *   on JVM tests or before first sync finishes.
 */
object LocalSemanticEmbedder : SemanticEmbedder {

    override val dimensions: Int = 384
    override val modelVersion: Int
        get() = neuralDelegate?.modelVersion ?: 1

    @Volatile
    private var neuralDelegate: SemanticEmbedder? = null

    private val embedCache = java.util.concurrent.ConcurrentHashMap<String, QuantizedEmbedding>()
    private const val MAX_EMBED_CACHE = 16

    fun attachNeuralDelegate(delegate: SemanticEmbedder?) {
        if (neuralDelegate !== delegate) {
            embedCache.clear()
        }
        neuralDelegate = delegate
    }

    fun clearCache() {
        embedCache.clear()
    }

    fun isNeuralActive(): Boolean = neuralDelegate != null

    private val stopWords = setOf(
        "a", "an", "the", "is", "are", "was", "were", "be", "been", "am",
        "i", "me", "my", "mine", "we", "our", "you", "your", "he", "she", "it", "they", "them",
        "of", "to", "in", "on", "at", "for", "with", "from", "by", "about", "as", "into",
        "and", "or", "but", "if", "that", "this", "these", "those", "what", "who", "when", "where", "why", "how",
        "do", "does", "did", "can", "could", "would", "should", "will", "have", "has", "had",
        "tell", "show", "find", "please", "just", "very"
    )

    private val conceptClusters: List<Pair<String, Set<String>>> = listOf(
        "housing" to setOf("rent", "lease", "landlord", "tenancy", "apartment", "flat", "house", "deposit", "broker"),
        "finance" to setOf("bill", "invoice", "receipt", "expense", "paid", "pay", "spent", "spend", "owe", "emi", "upi", "bank", "tax", "gst", "salary", "refund"),
        "health" to setOf("doctor", "hospital", "clinic", "medical", "health", "medicine", "dentist", "pharmacy", "prescription", "checkup", "allergy"),
        "travel" to setOf("flight", "ticket", "boarding", "airport", "travel", "hotel", "train", "irctc", "trip", "vacation", "visa", "passport"),
        "credentials" to setOf("pin", "password", "passcode", "secret", "netbanking", "wifi", "locker", "login", "otp", "pan", "aadhaar"),
        "study" to setOf("exam", "test", "study", "syllabus", "chapter", "revise", "revision", "assignment", "college", "course", "lecture", "notes"),
        "social" to setOf("birthday", "bday", "anniversary", "gift", "present", "friend", "family", "mom", "dad", "sister", "brother", "boss", "colleague"),
        "food" to setOf("dinner", "lunch", "breakfast", "coffee", "cafe", "food", "swiggy", "zomato", "restaurant", "grocery", "groceries", "milk", "vegetables"),
        "work" to setOf("meeting", "standup", "client", "project", "deadline", "office", "presentation", "report", "interview", "manager"),
        "commute" to setOf("uber", "ola", "cab", "taxi", "auto", "metro", "bus", "fuel", "petrol", "diesel", "parking", "car", "bike"),
        "utilities" to setOf("electricity", "water", "gas", "broadband", "internet", "recharge", "mobile", "phone", "maintenance", "subscription"),
        "legal" to setOf("contract", "nda", "advocate", "lawyer", "agreement", "compliance", "notice", "renewal", "insurance", "policy"),
        "schedule" to setOf("alarm", "wake", "reminder", "remind", "calendar", "appointment", "tomorrow", "today", "morning", "evening"),
        "media" to setOf("photo", "pic", "picture", "image", "video", "screenshot", "document", "pdf", "scan", "file")
    )

    fun tokenizeMeaningful(text: String): List<String> {
        return text.lowercase(Locale.ROOT)
            .replace("'", " ")
            .replace(Regex("""[^\p{L}\p{N}\s]"""), " ")
            .split(Regex("""\s+"""))
            .filter { it.length >= 2 && it !in stopWords }
            .map { stem(it) }
    }

    override fun embed(text: String): QuantizedEmbedding {
        val key = "${modelVersion}:${text.trim()}"
        if (text.isNotBlank()) {
            embedCache[key]?.let { return it }
        }
        val computed = neuralDelegate?.let { delegate ->
            delegate.embed(text)
        } ?: embedHeuristicOnly(text)
        if (text.isNotBlank()) {
            if (embedCache.size >= MAX_EMBED_CACHE) {
                embedCache.clear()
            }
            embedCache[key] = computed
        }
        return computed
    }

    fun embedHeuristicOnly(text: String): QuantizedEmbedding {
        val vec = FloatArray(dimensions)
        val tokens = tokenizeMeaningful(text)

        // 1. Stemmed token hashing (weight 2.0)
        for (tok in tokens) {
            addHashedFeature(vec, "tok:$tok", 2.0f)
        }

        // 2. Semantic concept cluster projection (weight 4.0)
        val tokenSet = tokens.toSet()
        for ((clusterName, terms) in conceptClusters) {
            if (tokenSet.any { it in terms }) {
                addHashedFeature(vec, "concept:$clusterName", 4.0f)
            }
        }

        // 3. Word bigrams for phrase fidelity (weight 1.2)
        for (i in 0 until (tokens.size - 1)) {
            addHashedFeature(vec, "bi:${tokens[i]}_${tokens[i + 1]}", 1.2f)
        }

        // 4. Character 3-grams for typo/morphology resilience (weight 0.3)
        val compact = tokens.joinToString(" ")
        if (compact.length >= 3) {
            for (i in 0..(compact.length - 3)) {
                addHashedFeature(vec, "tri:${compact.substring(i, i + 3)}", 0.3f)
            }
        }

        // L2 normalize then quantize to signed INT8 [-127, 127]
        var sumSq = 0.0
        for (v in vec) sumSq += (v * v).toDouble()
        val norm = sqrt(sumSq).toFloat()
        if (norm == 0f) {
            return QuantizedEmbedding(ByteArray(dimensions), normScale = 0f, modelVersion = 1)
        }

        var maxAbs = 0f
        for (i in vec.indices) {
            vec[i] /= norm
            val a = abs(vec[i])
            if (a > maxAbs) maxAbs = a
        }

        val scale = if (maxAbs > 0f) maxAbs / 127f else 1f
        val quantized = ByteArray(dimensions) { i ->
            (vec[i] / scale).roundToInt().coerceIn(-127, 127).toByte()
        }
        return QuantizedEmbedding(quantized, normScale = scale, modelVersion = 1)
    }

    override fun cosineSimilarity(a: ByteArray, b: ByteArray): Double {
        if (a.size != b.size || a.isEmpty()) return 0.0
        var dot = 0L
        var normA = 0L
        var normB = 0L
        for (i in a.indices) {
            val ai = a[i].toLong()
            val bi = b[i].toLong()
            dot += ai * bi
            normA += ai * ai
            normB += bi * bi
        }
        val denom = sqrt(normA.toDouble()) * sqrt(normB.toDouble())
        return if (denom == 0.0) 0.0 else (dot.toDouble() / denom).coerceIn(-1.0, 1.0)
    }

    private fun addHashedFeature(vec: FloatArray, feature: String, weight: Float) {
        val h = fnv1a32(feature)
        val idx = (h and 0x7FFFFFFF) % dimensions
        val sign = if ((h ushr 31) == 0) 1f else -1f
        vec[idx] += sign * weight
    }

    private fun fnv1a32(input: String): Int {
        var hash = 0x811C9DC5.toInt()
        for (ch in input) {
            hash = hash xor ch.code
            hash *= 0x01000193
        }
        return hash
    }

    private fun stem(word: String): String {
        return when {
            word.length > 5 && word.endsWith("ing") -> word.dropLast(3)
            word.length > 4 && word.endsWith("ed") -> word.dropLast(2)
            word.length > 4 && word.endsWith("ies") -> word.dropLast(3) + "y"
            word.length > 4 && word.endsWith("es") -> word.dropLast(2)
            word.length > 3 && word.endsWith("s") && !word.endsWith("ss") -> word.dropLast(1)
            else -> word
        }
    }
}
