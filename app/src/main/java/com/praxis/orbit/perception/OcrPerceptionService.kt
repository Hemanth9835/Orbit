package com.praxis.orbit.perception

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeler
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.praxis.orbit.performance.MemoryPressureMonitor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Hardened On-Device Multimodal Perception Service for 4 GB devices:
 * - Dynamically scales PDF bitmap resolution based on available RAM via [MemoryPressureMonitor].
 * - Supports explicit [closeClients] release on OS memory trim / low-memory callbacks.
 */
object OcrPerceptionService {

    @Volatile
    private var recognizerRef: TextRecognizer? = null

    @Volatile
    private var imageLabelerRef: ImageLabeler? = null

    private fun getRecognizer(): TextRecognizer {
        return recognizerRef ?: synchronized(this) {
            recognizerRef ?: TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                .also { recognizerRef = it }
        }
    }

    private fun getImageLabeler(): ImageLabeler {
        return imageLabelerRef ?: synchronized(this) {
            imageLabelerRef ?: ImageLabeling.getClient(
                ImageLabelerOptions.Builder()
                    .setConfidenceThreshold(0.6f)
                    .build()
            ).also { imageLabelerRef = it }
        }
    }

    /**
     * Releases ML Kit native pipelines under OS memory pressure on 4 GB devices.
     */
    fun closeClients() {
        synchronized(this) {
            runCatching { recognizerRef?.close() }
            recognizerRef = null
            runCatching { imageLabelerRef?.close() }
            imageLabelerRef = null
        }
    }

    suspend fun extractImageLabels(context: Context, uri: Uri, maxLabels: Int = 5): List<String> =
        withContext(Dispatchers.IO) {
            val image = InputImage.fromFilePath(context, uri)
            suspendCancellableCoroutine { cont ->
                getImageLabeler().process(image)
                    .addOnSuccessListener { labels ->
                        if (cont.isActive) {
                            cont.resume(labels.take(maxLabels).map { it.text })
                        }
                    }
                    .addOnFailureListener { ex ->
                        if (cont.isActive) cont.resumeWithException(ex)
                    }
            }
        }

    suspend fun extractTextFromImageUri(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        val image = InputImage.fromFilePath(context, uri)
        val raw = recognizeImage(image)
        OcrTextNormalizer.normalize(raw)
    }

    suspend fun extractTextFromPdfUri(
        context: Context,
        uri: Uri,
        maxPages: Int = 5
    ): String = withContext(Dispatchers.IO) {
        val snapshot = MemoryPressureMonitor.capture(context)
        val maxDim = if (snapshot.isLowMemory || snapshot.availableMb < 600L) 1024 else 1600
        val pagesText = StringBuilder()

        context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                val count = renderer.pageCount.coerceAtMost(maxPages)
                for (i in 0 until count) {
                    renderer.openPage(i).use { page ->
                        val targetW = (page.width * 2).coerceIn(1, maxDim)
                        val targetH = (page.height * 2).coerceIn(1, maxDim)
                        val bitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                        try {
                            bitmap.eraseColor(Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            val text = recognizeImage(InputImage.fromBitmap(bitmap, 0))
                            if (text.isNotBlank()) {
                                pagesText.appendLine(text)
                            }
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
            }
        }
        OcrTextNormalizer.normalize(pagesText.toString())
    }

    private suspend fun recognizeImage(image: InputImage): String =
        suspendCancellableCoroutine { cont ->
            getRecognizer().process(image)
                .addOnSuccessListener { visionText ->
                    if (cont.isActive) cont.resume(visionText.text)
                }
                .addOnFailureListener { ex ->
                    if (cont.isActive) cont.resumeWithException(ex)
                }
        }
}
