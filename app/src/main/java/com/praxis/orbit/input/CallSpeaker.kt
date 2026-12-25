package com.praxis.orbit.input

import android.content.Context
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig

// One reference per call. Only the model weights live on disk.
internal class CallSpeaker(private val context: Context) {
    private var extractor: SpeakerEmbeddingExtractor? = null
    @Volatile private var reference: FloatArray? = null
    val ready get() = reference != null

    @Synchronized fun clear() {
        reference?.fill(0f)
        reference = null
    }

    @Synchronized fun release() {
        clear()
        extractor?.release()
        extractor = null
    }

    @Synchronized fun verify(pcm: FloatArray, text: String, hits: Int): Pair<String, Double> {
        val ref = reference
        if (ref == null && (!VoiceMatch.enrollment(text) || hits < 12)) return "needs_reference" to -1.0
        if (hits < 4) return "too_short" to -1.0
        val engine = extractor ?: SpeakerEmbeddingExtractor(
            context.assets, SpeakerEmbeddingExtractorConfig("voice_en.onnx", 2, false, "cpu")
        ).also { extractor = it }
        val stream = engine.createStream()
        val vector = try {
            stream.acceptWaveform(pcm, 16000)
            stream.inputFinished()
            if (!engine.isReady(stream)) return "too_short" to -1.0
            engine.compute(stream)
        } finally {
            stream.release()
        }
        if (ref == null) {
            if (VoiceMatch.score(vector, vector) < 0.99) return "invalid" to -1.0
            reference = vector
            return "enrolled" to 1.0
        }
        val similarity = VoiceMatch.score(ref, vector)
        vector.fill(0f)
        return (if (similarity >= VoiceMatch.MIN_SCORE) "accepted" else "other_speaker") to similarity
    }
}
