package com.praxis.orbit.vault

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.util.Locale
import kotlin.math.abs

enum class PhotoMood {
    WHITEBOARD_HIGH_CONTRAST,
    NIGHT,
    WARM_SUNSET,
    DAYLIGHT,
    NEUTRAL
}

enum class PhotoSourceType {
    CAMERA_PHOTO,
    SCREENSHOT,
    WHATSAPP_MEDIA,
    DOWNLOAD,
    OTHER
}

data class PhotoExifMeta(
    val dateTakenMs: Long = 0L,
    val lat: Double? = null,
    val lon: Double? = null,
    val cameraMake: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val durationMs: Long = 0L
)

/**
 * 0 MB-bloat pure-math & Android-builtin visual analyzer:
 * - 64-bit perceptual dHash for near-duplicate & burst stacking
 * - Laplacian sharpness variance + brightness for "Best Shot" ranking
 * - Color/lighting mood classification (whiteboard, night, sunset, daylight)
 * - Took vs. Received classification (Camera vs Screenshot vs WhatsApp vs Download)
 * - EXIF GPS (with Android 10+ `MediaStore.setRequireOriginal`!) + Video metadata/keyframes
 */
object PhotoBrainAnalyzer {

    private val OTP_JUNK_REGEX = Regex(
        """\b(?:otp|one\s+time\s+password|verification\s+code|do\s+not\s+share|login\s+code|passcode\s+is)\b""",
        RegexOption.IGNORE_CASE
    )
    private val SENSITIVE_ID_REGEX = Regex(
        """\b(?:aadhaar|aadhar|uidai|income\s+tax|permanent\s+account\s+number|passport|bank\s+statement|ifsc|cvv|card\s+number|account\s+no)\b|\b[A-Z]{5}\d{4}[A-Z]\b""",
        RegexOption.IGNORE_CASE
    )

    fun computeDHash(bitmap: Bitmap): Long {
        val scaled = Bitmap.createScaledBitmap(bitmap, 9, 8, true)
        var hash = 0L
        var bit = 0
        for (y in 0 until 8) {
            for (x in 0 until 8) {
                val left = grayscale(scaled.getPixel(x, y))
                val right = grayscale(scaled.getPixel(x + 1, y))
                if (left > right) {
                    hash = hash or (1L shl bit)
                }
                bit++
            }
        }
        if (scaled !== bitmap) scaled.recycle()
        return hash
    }

    fun hammingDistance(h1: Long, h2: Long): Int = java.lang.Long.bitCount(h1 xor h2)

    fun areNearDuplicates(h1: Long, h2: Long, maxBits: Int = 6): Boolean =
        h1 != 0L && h2 != 0L && hammingDistance(h1, h2) <= maxBits

    /**
     * Pure pixel math sharpness score (0.0..1.0 normalized variance of Laplacian on a 48x48 sample).
     */
    fun computeSharpnessAndMood(bitmap: Bitmap): Pair<Double, PhotoMood> {
        val w = 48
        val h = 48
        val scaled = Bitmap.createScaledBitmap(bitmap, w, h, true)
        val gray = IntArray(w * h)
        var sumBright = 0.0
        var whitePixels = 0
        var warmPixels = 0
        var darkPixels = 0

        for (y in 0 until h) {
            for (x in 0 until w) {
                val px = scaled.getPixel(x, y)
                val r = Color.red(px)
                val g = Color.green(px)
                val b = Color.blue(px)
                val lum = (0.299 * r + 0.587 * g + 0.114 * b).toInt()
                gray[y * w + x] = lum
                sumBright += lum
                if (lum > 205 && abs(r - g) < 22 && abs(g - b) < 22) whitePixels++
                if (r > g + 25 && r > b + 40 && lum in 90..225) warmPixels++
                if (lum < 55) darkPixels++
            }
        }
        if (scaled !== bitmap) scaled.recycle()

        // Discrete Laplacian variance (higher = crisper edges / sharper shot)
        var sumLap = 0.0
        var sumLapSq = 0.0
        var count = 0
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val c = gray[y * w + x]
                val lap = (4 * c - gray[(y - 1) * w + x] - gray[(y + 1) * w + x] -
                    gray[y * w + (x - 1)] - gray[y * w + (x + 1)]).toDouble()
                sumLap += lap
                sumLapSq += lap * lap
                count++
            }
        }
        val mean = if (count > 0) sumLap / count else 0.0
        val variance = if (count > 0) (sumLapSq / count) - (mean * mean) else 0.0
        val sharpnessNorm = (variance / 1800.0).coerceIn(0.0, 1.0)

        val totalPx = (w * h).toDouble()
        val avgBright = sumBright / totalPx
        val whiteRatio = whitePixels / totalPx
        val warmRatio = warmPixels / totalPx
        val darkRatio = darkPixels / totalPx

        val mood = when {
            whiteRatio >= 0.42 && sharpnessNorm >= 0.14 -> PhotoMood.WHITEBOARD_HIGH_CONTRAST
            avgBright < 72.0 || darkRatio > 0.58 -> PhotoMood.NIGHT
            warmRatio >= 0.24 -> PhotoMood.WARM_SUNSET
            avgBright >= 125.0 -> PhotoMood.DAYLIGHT
            else -> PhotoMood.NEUTRAL
        }
        return sharpnessNorm to mood
    }

    fun classifySourceType(folderPath: String, displayName: String, cameraMake: String): PhotoSourceType {
        val f = folderPath.lowercase(Locale.ROOT)
        val n = displayName.lowercase(Locale.ROOT)
        return when {
            f.contains("screenshot") || n.startsWith("screenshot") -> PhotoSourceType.SCREENSHOT
            f.contains("whatsapp") || n.contains("-wa") -> PhotoSourceType.WHATSAPP_MEDIA
            f.contains("download") -> PhotoSourceType.DOWNLOAD
            cameraMake.isNotBlank() || f.contains("dcim/camera") || n.startsWith("img_") || n.startsWith("pxl_") ->
                PhotoSourceType.CAMERA_PHOTO
            else -> PhotoSourceType.OTHER
        }
    }

    fun isOtpOrJunkScreenshot(sourceType: PhotoSourceType, ocrText: String): Boolean {
        if (ocrText.isBlank()) return false
        return sourceType == PhotoSourceType.SCREENSHOT && OTP_JUNK_REGEX.containsMatchIn(ocrText)
    }

    fun isSensitiveDocument(ocrText: String): Boolean {
        if (ocrText.length < 8) return false
        return SENSITIVE_ID_REGEX.containsMatchIn(ocrText)
    }

    /**
     * Reads original EXIF GPS + timestamp safely. Uses `MediaStore.setRequireOriginal` on API 29+
     * so Android stops silently stripping GPS lat/lon to (0,0) once `ACCESS_MEDIA_LOCATION` is granted.
     */
    fun readImageExif(context: Context, uri: Uri, fallbackDateMs: Long): PhotoExifMeta {
        val targetUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { MediaStore.setRequireOriginal(uri) }.getOrDefault(uri)
        } else uri

        return runCatching {
            val stream = runCatching { context.contentResolver.openInputStream(targetUri) }.getOrNull()
                ?: context.contentResolver.openInputStream(uri)
                ?: return@runCatching PhotoExifMeta(dateTakenMs = fallbackDateMs)
            stream.use { s ->
                val exif = ExifInterface(s)
                val latLong = FloatArray(2)
                val hasGps = exif.getLatLong(latLong)
                val make = exif.getAttribute(ExifInterface.TAG_MAKE).orEmpty().trim()
                val w = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0)
                val h = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0)
                PhotoExifMeta(
                    dateTakenMs = fallbackDateMs,
                    lat = if (hasGps) latLong[0].toDouble() else null,
                    lon = if (hasGps) latLong[1].toDouble() else null,
                    cameraMake = make,
                    width = w,
                    height = h
                )
            }
        }.getOrDefault(PhotoExifMeta(dateTakenMs = fallbackDateMs))
    }

    fun readVideoMetadata(context: Context, uri: Uri, fallbackDateMs: Long): Pair<PhotoExifMeta, Bitmap?> {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val locRaw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION).orEmpty()
            val (lat, lon) = parseIso6709Location(locRaw)
            val midUs = (durationMs * 500L).coerceAtLeast(0L)
            val frame = runCatching { retriever.getFrameAtTime(midUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) }.getOrNull()
            PhotoExifMeta(dateTakenMs = fallbackDateMs, lat = lat, lon = lon, durationMs = durationMs) to frame
        } catch (_: Throwable) {
            PhotoExifMeta(dateTakenMs = fallbackDateMs) to null
        } finally {
            runCatching { retriever.release() }
        }
    }

    internal fun parseIso6709Location(raw: String): Pair<Double?, Double?> {
        val m = Regex("""([+-]\d+(?:\.\d+)?)([+-]\d+(?:\.\d+)?)""").find(raw) ?: return null to null
        return m.groupValues[1].toDoubleOrNull() to m.groupValues[2].toDoubleOrNull()
    }

    private fun grayscale(pixel: Int): Int {
        return (Color.red(pixel) * 299 + Color.green(pixel) * 587 + Color.blue(pixel) * 114) / 1000
    }
}
