package com.praxis.orbit.vault

import android.content.ContentUris
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.praxis.orbit.data.TaskDatabase
import com.praxis.orbit.data.TrustOrigin
import com.praxis.orbit.data.brain.BrainEntityType
import com.praxis.orbit.data.brain.BrainSensitivity
import com.praxis.orbit.perception.OcrPerceptionService
import com.praxis.orbit.repository.BrainRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

data class PhotoMemoryRecord(
    val mediaId: Long,
    val contentUri: String,
    val displayName: String,
    val folder: String,
    val mimeType: String,
    val isVideo: Boolean = false,
    val dateTakenMs: Long,
    val lat: Double? = null,
    val lon: Double? = null,
    val placeName: String = "",
    val placeRegion: String = "",
    val tripClusterId: String = "",
    val dHash: Long = 0L,
    val sharpnessScore: Double = 0.5,
    val mood: PhotoMood = PhotoMood.NEUTRAL,
    val sourceType: PhotoSourceType = PhotoSourceType.OTHER,
    val isSensitive: Boolean = false,
    val isOtpJunk: Boolean = false,
    val ocrSnippet: String = "",
    val visualVecBase64: String? = null
)

data class ParsedPhotoQuery(
    val minDateMs: Long? = null,
    val maxDateMs: Long? = null,
    val placeName: String? = null,
    val placeRegion: String? = null,
    val moodHint: PhotoMood? = null,
    val wantsVideos: Boolean = false,
    val wantsCameraOnly: Boolean = false,
    val wantsOtpJunk: Boolean = false,
    val wantsWhiteboard: Boolean = false,
    val textTokens: List<String> = emptyList()
)

data class PhotoFlashback(
    val title: String,
    val subtitle: String,
    val records: List<PhotoMemoryRecord>
)

/**
 * Batch 1 + Batch 2 Local Photo Memory Brain (Google-Photos-style 4-Layer Funnel, 0 MB APK Bloat):
 * 1) EXIF Date + GPS (`MediaStore.setRequireOriginal`!) -> Offline GeoGazetteer city lookup
 * 2) ±18h Trip / Burst Clustering (propagates place names to non-GPS photos & videos!)
 * 3) Broadened OCR (captures whiteboards, marker notes, slides — not just RC/insurance!)
 * 4) Pure-math `dHash` duplicate collapsing + Laplacian sharpness "Best Shot" + Mood + OTP hygiene
 * 5) Optional `VisualClipEngine` INT8 512-d vector cosine fusion when companion pack is installed
 * Stores ZERO copied photo/video bytes — strictly tiny metadata JSON (`~1 KB/photo`).
 */
object PhotoMemoryEngine {

    private const val INDEX_FILE = "orbit_photo_memory_index.json"
    private const val MAX_RECORDS = 1500
    private const val TRIP_CLUSTER_GAP_MS = 18L * 3_600_000L
    private const val THIRTY_DAYS_MS = 30L * 86_400_000L

    private val QUERY_STOP = setOf(
        "find", "show", "open", "search", "fetch", "give", "tell", "some", "have", "that", "this",
        "with", "from", "about", "there", "near", "nearby", "almost", "back", "went", "trip",
        "image", "images", "photo", "photos", "pic", "pics", "picture", "pictures", "gallery",
        "marker", "written", "notes", "video", "videos", "year", "years", "month", "months",
        "last", "ago", "old", "the", "and", "for", "all", "check", "were", "was", "are", "you"
    )

    fun parsePhotoQuery(
        rawQuery: String,
        today: LocalDate = LocalDate.now(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): ParsedPhotoQuery {
        val lower = rawQuery.lowercase(Locale.ROOT)

        // 1. Fuzzy relative time window ("almost 2 years back", "last year", "last winter", "2024")
        val yearsBack = Regex("""(\d+)\s+years?\s+(?:back|ago)""").find(lower)?.groupValues?.get(1)?.toLongOrNull()
        val monthsBack = Regex("""(\d+)\s+months?\s+(?:back|ago)""").find(lower)?.groupValues?.get(1)?.toLongOrNull()
        val explicitYear = Regex("""\b(20[12]\d)\b""").find(lower)?.groupValues?.get(1)?.toIntOrNull()

        val (minDateMs, maxDateMs) = when {
            yearsBack != null && yearsBack in 1..15 -> {
                val center = today.minusYears(yearsBack)
                center.minusMonths(5).atStartOfDay(zoneId).toInstant().toEpochMilli() to
                    center.plusMonths(5).atStartOfDay(zoneId).toInstant().toEpochMilli()
            }
            monthsBack != null && monthsBack in 1..36 -> {
                val center = today.minusMonths(monthsBack)
                center.minusDays(25).atStartOfDay(zoneId).toInstant().toEpochMilli() to
                    center.plusDays(25).atStartOfDay(zoneId).toInstant().toEpochMilli()
            }
            lower.contains("last year") -> {
                val y = today.year - 1
                LocalDate.of(y, 1, 1).atStartOfDay(zoneId).toInstant().toEpochMilli() to
                    LocalDate.of(y, 12, 31).atStartOfDay(zoneId).toInstant().toEpochMilli()
            }
            lower.contains("last winter") -> {
                val y = today.year - 1
                LocalDate.of(y, 11, 1).atStartOfDay(zoneId).toInstant().toEpochMilli() to
                    LocalDate.of(y + 1, 2, 28).atStartOfDay(zoneId).toInstant().toEpochMilli()
            }
            explicitYear != null -> {
                LocalDate.of(explicitYear, 1, 1).atStartOfDay(zoneId).toInstant().toEpochMilli() to
                    LocalDate.of(explicitYear, 12, 31).atStartOfDay(zoneId).toInstant().toEpochMilli()
            }
            else -> null to null
        }

        // 2. Offline fuzzy place lookup (catches "mclodganj", "mcleodganj", "dharamshala", etc.)
        val place = OfflineGeoGazetteer.findPlaceInQuery(lower)

        // 3. Mood / visual / junk cues
        val wantsWhiteboard = lower.contains("whiteboard") || lower.contains("marker") ||
            lower.contains("blackboard") || lower.contains("handwrit")
        val wantsNight = lower.contains("night") || lower.contains("dark")
        val wantsSunset = lower.contains("sunset") || lower.contains("sunrise") || lower.contains("golden hour")
        val moodHint = when {
            wantsWhiteboard -> PhotoMood.WHITEBOARD_HIGH_CONTRAST
            wantsNight -> PhotoMood.NIGHT
            wantsSunset -> PhotoMood.WARM_SUNSET
            else -> null
        }

        val wantsVideos = lower.contains("video") || lower.contains("clip")
        val wantsCameraOnly = lower.contains("i took") || lower.contains("i clicked") || lower.contains("camera")
        val wantsOtpJunk = lower.contains("otp") || lower.contains("junk screenshot") || lower.contains("old screenshot")

        val placeTokens = place?.let { setOf(it.name.lowercase(Locale.ROOT)) + it.aliases.map { a -> a.lowercase(Locale.ROOT) } }.orEmpty()
        val textTokens = lower
            .replace(Regex("""[^a-z0-9\s]"""), " ")
            .split(Regex("""\s+"""))
            .filter { tok ->
                tok.length >= 3 &&
                    tok !in QUERY_STOP &&
                    tok !in placeTokens &&
                    Regex("""^20[12]\d$""").matches(tok).not()
            }
            .distinct()

        return ParsedPhotoQuery(
            minDateMs = minDateMs,
            maxDateMs = maxDateMs,
            placeName = place?.name,
            placeRegion = place?.region,
            moodHint = moodHint,
            wantsVideos = wantsVideos,
            wantsCameraOnly = wantsCameraOnly,
            wantsOtpJunk = wantsOtpJunk,
            wantsWhiteboard = wantsWhiteboard,
            textTokens = textTokens
        )
    }

    /**
     * Groups photos/videos within ±18 hours into cohesive trips/events and propagates
     * geotagged place names (e.g. McLeodganj) to non-GPS photos & videos taken on the same trip!
     */
    fun assignTripClusters(
        records: List<PhotoMemoryRecord>,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): List<PhotoMemoryRecord> {
        if (records.isEmpty()) return emptyList()
        val sorted = records.sortedBy { it.dateTakenMs }
        val result = mutableListOf<PhotoMemoryRecord>()
        var clusterStart = 0
        var clusterId = 1

        fun flushCluster(start: Int, endInclusive: Int) {
            val slice = sorted.subList(start, endInclusive + 1)
            val dominantPlace = slice
                .filter { it.placeName.isNotBlank() }
                .groupingBy { it.placeName }
                .eachCount()
                .maxByOrNull { it.value }
                ?.key.orEmpty()
            val dominantRegion = slice.firstOrNull { it.placeName == dominantPlace }?.placeRegion.orEmpty()
            val monthTag = Instant.ofEpochMilli(slice.first().dateTakenMs)
                .atZone(zoneId)
                .format(DateTimeFormatter.ofPattern("yyyy_MM", Locale.US))
            val cid = if (dominantPlace.isNotBlank()) {
                "trip_${dominantPlace.lowercase(Locale.ROOT).replace(' ', '_')}_$monthTag"
            } else {
                "burst_${monthTag}_${clusterId++}"
            }
            for (r in slice) {
                result += r.copy(
                    tripClusterId = cid,
                    placeName = r.placeName.ifBlank { dominantPlace },
                    placeRegion = r.placeRegion.ifBlank { dominantRegion }
                )
            }
        }

        for (i in 1 until sorted.size) {
            if (sorted[i].dateTakenMs - sorted[i - 1].dateTakenMs > TRIP_CLUSTER_GAP_MS) {
                flushCluster(clusterStart, i - 1)
                clusterStart = i
            }
        }
        flushCluster(clusterStart, sorted.lastIndex)
        return result.sortedByDescending { it.dateTakenMs }
    }

    /**
     * Hybrid ranking: Time + Place/Trip + OCR + Mood + Optional MobileCLIP vector + Sharpness,
     * with automatic dHash near-duplicate collapsing (keeps the sharpest shot!).
     */
    fun searchRecords(
        records: List<PhotoMemoryRecord>,
        rawQuery: String,
        limit: Int = 6,
        queryClipVecBase64: String? = null,
        today: LocalDate = LocalDate.now()
    ): List<PhotoMemoryRecord> {
        if (records.isEmpty()) return emptyList()
        val parsed = parsePhotoQuery(rawQuery, today)

        val candidates = records.mapNotNull { rec ->
            if (parsed.wantsOtpJunk) {
                if (!rec.isOtpJunk) return@mapNotNull null
                return@mapNotNull rec to 0.9
            }
            if (rec.isOtpJunk) return@mapNotNull null
            if (parsed.wantsVideos && !rec.isVideo) return@mapNotNull null
            if (parsed.wantsCameraOnly && rec.sourceType != PhotoSourceType.CAMERA_PHOTO) return@mapNotNull null

            val dateMatch = if (parsed.minDateMs != null && parsed.maxDateMs != null) {
                rec.dateTakenMs in parsed.minDateMs..parsed.maxDateMs
            } else true

            val placeMatch = if (!parsed.placeName.isNullOrBlank()) {
                rec.placeName.equals(parsed.placeName, ignoreCase = true) ||
                    rec.displayName.contains(parsed.placeName, ignoreCase = true) ||
                    rec.folder.contains(parsed.placeName, ignoreCase = true) ||
                    rec.ocrSnippet.contains(parsed.placeName, ignoreCase = true)
            } else true

            // If user explicitly specified BOTH time & place, require both (or exact place match inside +/-1 yr)
            if (!parsed.placeName.isNullOrBlank() && !placeMatch) return@mapNotNull null
            if (parsed.minDateMs != null && !dateMatch && parsed.placeName == null) return@mapNotNull null

            val hay = "${rec.displayName} ${rec.folder} ${rec.placeName} ${rec.ocrSnippet}".lowercase(Locale.ROOT)
            val textHits = parsed.textTokens.count { hay.contains(it) }
            val textScore = if (parsed.textTokens.isEmpty()) 0.0 else textHits.toDouble() / parsed.textTokens.size.toDouble()

            val moodScore = if (parsed.moodHint != null && rec.mood == parsed.moodHint) 0.35 else 0.0
            val clipScore = if (queryClipVecBase64 != null && rec.visualVecBase64 != null) {
                VisualClipEngine.cosineSimilarityInt8(queryClipVecBase64, rec.visualVecBase64).coerceAtLeast(0.0) * 0.55
            } else 0.0
            val timeBonus = if (parsed.minDateMs != null && dateMatch) 0.35 else 0.0
            val placeBonus = if (!parsed.placeName.isNullOrBlank() && placeMatch) 0.45 else 0.0

            val total = textScore * 0.55 + moodScore + clipScore + timeBonus + placeBonus + (rec.sharpnessScore * 0.12)
            val hasMeaningfulSignal = placeBonus > 0.0 || timeBonus > 0.0 || textHits > 0 || moodScore > 0.0 || clipScore > 0.18
            if (!hasMeaningfulSignal) return@mapNotNull null

            // Prefer exact text match for whiteboard+topic queries, keep whiteboard shots as fallback
            val finalScore = if (parsed.wantsWhiteboard && textHits == 0 && rec.mood == PhotoMood.WHITEBOARD_HIGH_CONTRAST) {
                total * 0.65
            } else total
            rec to finalScore
        }.sortedByDescending { it.second }

        // Collapse near-duplicate bursts (dHash Hamming <= 6), keeping the highest-ranked / sharpest shot
        val deduped = mutableListOf<PhotoMemoryRecord>()
        for ((rec, _) in candidates) {
            val isDup = deduped.any { existing -> PhotoBrainAnalyzer.areNearDuplicates(existing.dHash, rec.dHash) }
            if (!isDup) {
                deduped += rec
                if (deduped.size >= limit) break
            }
        }
        return deduped
    }

    /**
     * Rare, human Living Ring flashback: triggers ONLY for real anniversaries (1–5 yrs ago ±4 days)
     * with >= 5 sharp, non-sensitive, non-junk photos!
     */
    fun findFlashback(
        records: List<PhotoMemoryRecord>,
        today: LocalDate = LocalDate.now(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): PhotoFlashback? {
        val clean = records.filter { !it.isSensitive && !it.isOtpJunk && !it.isVideo }
        for (yearsAgo in 1..5) {
            val targetDate = today.minusYears(yearsAgo.toLong())
            val startMs = targetDate.minusDays(4).atStartOfDay(zoneId).toInstant().toEpochMilli()
            val endMs = targetDate.plusDays(4).atStartOfDay(zoneId).toInstant().toEpochMilli()
            val matches = clean
                .filter { it.dateTakenMs in startMs..endMs && it.sharpnessScore >= 0.12 }
                .sortedByDescending { it.sharpnessScore }
            if (matches.size >= 5) {
                val place = matches.firstOrNull { it.placeName.isNotBlank() }?.placeName.orEmpty()
                val yrLabel = if (yearsAgo == 1) "1 year ago" else "$yearsAgo years ago"
                val title = if (place.isNotBlank()) "$yrLabel · $place" else yrLabel
                return PhotoFlashback(
                    title = title,
                    subtitle = "${matches.size} sharp moments",
                    records = matches.take(5)
                )
            }
        }
        return null
    }

    fun countOldOtpScreenshots(
        records: List<PhotoMemoryRecord>,
        nowMs: Long = System.currentTimeMillis()
    ): Int = records.count { it.isOtpJunk && (nowMs - it.dateTakenMs) >= THIRTY_DAYS_MS }

    fun formatRecordSubtitle(rec: PhotoMemoryRecord, zoneId: ZoneId = ZoneId.systemDefault()): String {
        val dateStr = Instant.ofEpochMilli(rec.dateTakenMs)
            .atZone(zoneId)
            .format(DateTimeFormatter.ofPattern("MMM yyyy", Locale.US))
        return when {
            rec.placeName.isNotBlank() -> "${rec.placeName} · $dateStr"
            rec.mood == PhotoMood.WHITEBOARD_HIGH_CONTRAST -> "Whiteboard · $dateStr"
            rec.isVideo -> "Video · $dateStr"
            else -> dateStr
        }
    }

    // ---- Android Incremental Indexer & Persistence ----

    fun loadIndex(context: Context): List<PhotoMemoryRecord> {
        val file = File(context.filesDir, INDEX_FILE)
        if (!file.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                PhotoMemoryRecord(
                    mediaId = o.optLong("id"),
                    contentUri = o.optString("uri"),
                    displayName = o.optString("name"),
                    folder = o.optString("folder"),
                    mimeType = o.optString("mime", "image/*"),
                    isVideo = o.optBoolean("video", false),
                    dateTakenMs = o.optLong("ts"),
                    lat = if (o.has("lat")) o.optDouble("lat") else null,
                    lon = if (o.has("lon")) o.optDouble("lon") else null,
                    placeName = o.optString("place"),
                    placeRegion = o.optString("region"),
                    tripClusterId = o.optString("trip"),
                    dHash = o.optLong("dhash"),
                    sharpnessScore = o.optDouble("sharp", 0.5),
                    mood = runCatching { PhotoMood.valueOf(o.optString("mood", "NEUTRAL")) }
                        .getOrDefault(PhotoMood.NEUTRAL),
                    sourceType = runCatching { PhotoSourceType.valueOf(o.optString("src", "OTHER")) }
                        .getOrDefault(PhotoSourceType.OTHER),
                    isSensitive = o.optBoolean("sens", false),
                    isOtpJunk = o.optBoolean("otp", false),
                    ocrSnippet = o.optString("ocr"),
                    visualVecBase64 = o.optString("vec").takeIf { it.isNotBlank() }
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun saveIndex(context: Context, records: List<PhotoMemoryRecord>) {
        val arr = JSONArray()
        for (r in records.take(MAX_RECORDS)) {
            arr.put(
                JSONObject().apply {
                    put("id", r.mediaId)
                    put("uri", r.contentUri)
                    put("name", r.displayName)
                    put("folder", r.folder)
                    put("mime", r.mimeType)
                    put("video", r.isVideo)
                    put("ts", r.dateTakenMs)
                    r.lat?.let { put("lat", it) }
                    r.lon?.let { put("lon", it) }
                    if (r.placeName.isNotBlank()) put("place", r.placeName)
                    if (r.placeRegion.isNotBlank()) put("region", r.placeRegion)
                    if (r.tripClusterId.isNotBlank()) put("trip", r.tripClusterId)
                    put("dhash", r.dHash)
                    put("sharp", r.sharpnessScore)
                    put("mood", r.mood.name)
                    put("src", r.sourceType.name)
                    if (r.isSensitive) put("sens", true)
                    if (r.isOtpJunk) put("otp", true)
                    if (r.ocrSnippet.isNotBlank()) put("ocr", r.ocrSnippet.take(280))
                    r.visualVecBase64?.let { put("vec", it) }
                }
            )
        }
        File(context.filesDir, INDEX_FILE).writeText(arr.toString())
    }

    /**
     * Incremental, RAM-safe indexing pass over recent Photos + Videos:
     * - Reads EXIF GPS (`MediaStore.setRequireOriginal`), `dHash`, sharpness, mood, source
     * - Broadly extracts OCR text on high-contrast whiteboards, notes, and screenshots (NOT just RC/insurance!)
     * - Assigns Trip Clusters (±18h) and syncs Trip nodes into Brain v9!
     */
    suspend fun indexRecentMemories(
        context: Context,
        maxNewItems: Int = 35
    ): Int = withContext(Dispatchers.IO) {
        if (!GalleryDocumentIndexer.hasMediaPermission(context)) return@withContext 0
        val existing = loadIndex(context).associateBy { "${if (it.isVideo) "v" else "i"}:${it.mediaId}" }.toMutableMap()
        val relCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.MediaColumns.RELATIVE_PATH
        } else MediaStore.MediaColumns.DATA

        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            relCol,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.DATE_MODIFIED
        )

        var added = 0
        // 1. Photos
        runCatching {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                while (cursor.moveToNext() && added < maxNewItems) {
                    val id = cursor.getLong(0)
                    val key = "i:$id"
                    if (existing.containsKey(key)) continue
                    val name = cursor.getString(1).orEmpty()
                    val mime = cursor.getString(2).orEmpty().ifBlank { "image/*" }
                    val folder = cursor.getString(3).orEmpty().trim('/')
                    val fallbackMs = (cursor.getLong(4).takeIf { it > 0L } ?: cursor.getLong(5)) * 1000L
                    val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)

                    val exif = PhotoBrainAnalyzer.readImageExif(context, uri, fallbackMs)
                    val city = if (exif.lat != null && exif.lon != null) {
                        OfflineGeoGazetteer.reverseGeocode(exif.lat, exif.lon)
                    } else null
                    val source = PhotoBrainAnalyzer.classifySourceType(folder, name, exif.cameraMake)

                    val bmp = runCatching {
                        val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
                        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                    }.getOrNull()
                    val dHash = bmp?.let { PhotoBrainAnalyzer.computeDHash(it) } ?: 0L
                    val (sharp, mood) = bmp?.let { PhotoBrainAnalyzer.computeSharpnessAndMood(it) } ?: (0.5 to PhotoMood.NEUTRAL)
                    bmp?.recycle()

                    // Real 0 MB on-device visual labels (already bundled in OcrPerceptionService!)
                    // e.g. "Whiteboard", "Mountain", "Dog", "Food", "Receipt", "Room", "Screenshot"
                    val visualLabels = runCatching {
                        OcrPerceptionService.extractImageLabels(context, uri, maxLabels = 5)
                    }.getOrDefault(emptyList())

                    // Broadened OCR: run on screenshots, whiteboards, high-contrast images, and documents (zero DOC_KEYWORDS gate!)
                    val ocrSnippet = if (source == PhotoSourceType.SCREENSHOT ||
                        mood == PhotoMood.WHITEBOARD_HIGH_CONTRAST ||
                        source == PhotoSourceType.DOWNLOAD ||
                        folder.lowercase(Locale.ROOT).contains("whatsapp") ||
                        visualLabels.any { it.contains("text", true) || it.contains("board", true) || it.contains("paper", true) || it.contains("document", true) }
                    ) {
                        runCatching { OcrPerceptionService.extractTextFromImageUri(context, uri) }
                            .getOrDefault("")
                            .replace(Regex("""\s+"""), " ")
                            .trim()
                            .take(220)
                    } else ""

                    val combinedSearchText = listOfNotNull(
                        visualLabels.takeIf { it.isNotEmpty() }?.joinToString(" "),
                        ocrSnippet.takeIf { it.isNotBlank() }
                    ).joinToString(" • ").take(280)

                    val isOtp = PhotoBrainAnalyzer.isOtpOrJunkScreenshot(source, ocrSnippet)
                    val isSens = PhotoBrainAnalyzer.isSensitiveDocument(ocrSnippet)
                    val visualVec = if (VisualClipEngine.isReady(context.filesDir) && !isOtp) {
                        VisualClipEngine.encodeImageUri(context, uri)
                    } else null

                    existing[key] = PhotoMemoryRecord(
                        mediaId = id,
                        contentUri = uri.toString(),
                        displayName = name,
                        folder = folder,
                        mimeType = mime,
                        isVideo = false,
                        dateTakenMs = if (exif.dateTakenMs > 0L) exif.dateTakenMs else System.currentTimeMillis(),
                        lat = exif.lat,
                        lon = exif.lon,
                        placeName = city?.name.orEmpty(),
                        placeRegion = city?.region.orEmpty(),
                        dHash = dHash,
                        sharpnessScore = sharp,
                        mood = mood,
                        sourceType = source,
                        isSensitive = isSens,
                        isOtpJunk = isOtp,
                        ocrSnippet = combinedSearchText,
                        visualVecBase64 = visualVec
                    )
                    added++
                }
            }
        }

        // 2. Videos (0 MB MediaMetadataRetriever!)
        val maxVids = (maxNewItems / 3).coerceAtLeast(4)
        var addedVids = 0
        runCatching {
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                while (cursor.moveToNext() && addedVids < maxVids) {
                    val id = cursor.getLong(0)
                    val key = "v:$id"
                    if (existing.containsKey(key)) continue
                    val name = cursor.getString(1).orEmpty()
                    val mime = cursor.getString(2).orEmpty().ifBlank { "video/*" }
                    val folder = cursor.getString(3).orEmpty().trim('/')
                    val fallbackMs = (cursor.getLong(4).takeIf { it > 0L } ?: cursor.getLong(5)) * 1000L
                    val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)

                    val (vMeta, frame) = PhotoBrainAnalyzer.readVideoMetadata(context, uri, fallbackMs)
                    val city = if (vMeta.lat != null && vMeta.lon != null) {
                        OfflineGeoGazetteer.reverseGeocode(vMeta.lat, vMeta.lon)
                    } else null
                    val dHash = frame?.let { PhotoBrainAnalyzer.computeDHash(it) } ?: 0L
                    val (sharp, mood) = frame?.let { PhotoBrainAnalyzer.computeSharpnessAndMood(it) } ?: (0.5 to PhotoMood.NEUTRAL)
                    val vidVec = if (frame != null && VisualClipEngine.isReady(context.filesDir)) {
                        VisualClipEngine.encodeBitmap(context, frame)
                    } else null
                    frame?.recycle()

                    existing[key] = PhotoMemoryRecord(
                        mediaId = id,
                        contentUri = uri.toString(),
                        displayName = name,
                        folder = folder,
                        mimeType = mime,
                        isVideo = true,
                        dateTakenMs = if (vMeta.dateTakenMs > 0L) vMeta.dateTakenMs else System.currentTimeMillis(),
                        lat = vMeta.lat,
                        lon = vMeta.lon,
                        placeName = city?.name.orEmpty(),
                        placeRegion = city?.region.orEmpty(),
                        dHash = dHash,
                        sharpnessScore = sharp,
                        mood = mood,
                        sourceType = PhotoBrainAnalyzer.classifySourceType(folder, name, ""),
                        visualVecBase64 = vidVec
                    )
                    addedVids++
                }
            }
        }

        val totalAdded = added + addedVids
        if (totalAdded > 0) {
            val clustered = assignTripClusters(existing.values.toList())
            saveIndex(context, clustered)
            // Sync discovered Trips into Brain v9 as lived-memory FACT nodes!
            syncTripNodesToBrain(context, clustered)
        }
        runCatching { OcrPerceptionService.closeClients() }
        totalAdded
    }

    /**
     * Incrementally fills real 512-dim MobileCLIP-S0 vectors on already-indexed photos/videos
     * once the Wi-Fi companion pack is present on device.
     */
    suspend fun backfillVisualVectors(
        context: Context,
        maxItems: Int = 20
    ): Int = withContext(Dispatchers.IO) {
        if (!VisualClipEngine.isReady(context.filesDir)) return@withContext 0
        val current = loadIndex(context)
        if (current.isEmpty()) return@withContext 0
        var updated = 0
        val next = current.map { rec ->
            if (updated >= maxItems || rec.visualVecBase64 != null || rec.isOtpJunk || rec.isVideo) {
                rec
            } else {
                val vec = runCatching { VisualClipEngine.encodeImageUri(context, Uri.parse(rec.contentUri)) }.getOrNull()
                if (vec != null) {
                    updated++
                    rec.copy(visualVecBase64 = vec)
                } else rec
            }
        }
        if (updated > 0) {
            saveIndex(context, next)
            com.praxis.orbit.telemetry.OrbitEvalLogger.log(
                context,
                "VISUAL_CLIP_BACKFILL | embedded=$updated | total=${next.size}"
            )
        }
        updated
    }

    private suspend fun syncTripNodesToBrain(context: Context, records: List<PhotoMemoryRecord>) {
        val trips = records
            .filter { it.placeName.isNotBlank() && !it.isSensitive && !it.isOtpJunk }
            .groupBy { it.tripClusterId }
            .filter { (_, list) -> list.size >= 3 }
        if (trips.isEmpty()) return
        val repo = BrainRepository(TaskDatabase.getInstance(context).brainDao())
        trips.entries.take(10).forEach { (_, list) ->
            val place = list.first().placeName
            val monthStr = Instant.ofEpochMilli(list.first().dateTakenMs)
                .atZone(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("MMM yyyy", Locale.US))
            val vidCount = list.count { it.isVideo }
            val photoCount = list.size - vidCount
            val summary = "$photoCount photo(s)${if (vidCount > 0) ", $vidCount video(s)" else ""} in $place ($monthStr)."
            runCatching {
                repo.upsertEntityWithEmbedding(
                    type = BrainEntityType.FACT,
                    title = "$place Trip · $monthStr",
                    summary = summary,
                    attributesJson = """{"source":"photo_trip_cluster","place":"$place"}""",
                    importance = 0.74f,
                    sensitivity = BrainSensitivity.PRIVATE,
                    trustOrigin = TrustOrigin.USER_DIRECT,
                    now = list.maxOf { it.dateTakenMs }
                )
            }
        }
    }
}
