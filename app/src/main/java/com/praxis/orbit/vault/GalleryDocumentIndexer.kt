package com.praxis.orbit.vault

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.praxis.orbit.data.TaskDatabase
import com.praxis.orbit.data.brain.BrainEntityType
import com.praxis.orbit.perception.OcrPerceptionService
import com.praxis.orbit.performance.MemoryPressureMonitor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Zero-Duplication, 100% On-Device Gallery Screenshot & PDF Folder Sync + Delete Reconciliation:
 * - Scans recent Gallery images (prioritizing Screenshots, WhatsApp Images, Documents, Downloads)
 * - Scans a permanently granted SAF PDF folder (`Downloads/` or `WhatsApp Documents/`)
 * - Reconciles deleted photos & deleted PDFs by soft-deleting stale Brain v9 entries automatically
 * - Stores ZERO copied image/PDF bytes on disk (~5 KB indexed text + vector per document)
 */
class GalleryDocumentIndexerWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        runCatching {
            GalleryDocumentIndexer.reconcileDeletedGalleryDocs(applicationContext)
            GalleryDocumentIndexer.indexRecentGalleryDocuments(applicationContext, maxNewImages = 20)
            GalleryDocumentIndexer.indexGrantedPdfFolder(applicationContext, maxNewPdfs = 15)
            PhotoMemoryEngine.indexRecentMemories(applicationContext, maxNewItems = 35)
        }
        return Result.success()
    }
}

object GalleryDocumentIndexer {

    private const val WORK_NAME = "orbit_gallery_ocr_indexer"
    private const val PREFS_NAME = "orbit_gallery_ocr_index_prefs"
    private const val KEY_INDEXED_IDS = "indexed_media_keys"
    private const val KEY_INDEXED_PDF_IDS = "indexed_pdf_keys"
    private const val KEY_PDF_TREE_URI = "granted_pdf_tree_uri"
    private const val MAX_TRACKED_KEYS = 1200

    private val DOC_KEYWORDS = listOf(
        "registration", "certificate", "rc", "chassis", "engine", "regn", "vehicle",
        "insurance", "policy", "idv", "premium", "own damage", "third party", "hypothecation",
        "e-way bill", "eway bill", "gstin", "invoice", "tax", "bill", "receipt", "amount",
        "valid till", "valid until", "valid upto", "validity", "expiry", "renewal",
        "pan", "aadhaar", "passport", "driving licence", "license",
        "wi-fi", "wifi", "ssid", "password",
        "prescription", "hba1c", "hemoglobin", "patient", "diagnosis",
        "agreement", "lease", "contract", "nda", "clause",
        "pnr", "boarding", "ticket", "flight", "train"
    )

    private val PRIORITY_FOLDERS = listOf("screenshot", "whatsapp images", "document", "download", "scan", "camscanner")

    fun hasMediaPermission(context: Context): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_IMAGES
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

    fun savePdfTreeUri(context: Context, treeUri: Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PDF_TREE_URI, treeUri.toString())
            .apply()
    }

    fun getPdfTreeUri(context: Context): Uri? {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PDF_TREE_URI, null)
            ?.takeIf { it.isNotBlank() } ?: return null
        return runCatching { Uri.parse(raw) }.getOrNull()
    }

    fun hasPdfTreePermission(context: Context): Boolean {
        val uri = getPdfTreeUri(context) ?: return false
        return context.contentResolver.persistedUriPermissions.any { p ->
            p.uri == uri && p.isReadPermission
        }
    }

    internal fun looksLikeDocumentText(text: String): Boolean {
        val clean = text.trim()
        if (clean.length < 28) return false
        val lower = clean.lowercase(Locale.ROOT)
        if (DOC_KEYWORDS.any { lower.contains(it) }) return true
        return clean.length >= 140
    }

    internal fun selectBatchLimit(availableMb: Long, isLowMemory: Boolean, requestedMax: Int = 20): Int {
        if (isLowMemory || availableMb < 700L) return 0
        if (availableMb < 1200L) return requestedMax.coerceAtMost(10)
        return requestedMax
    }

    /**
     * Reconciles Brain v9 `Gallery` documents against live MediaStore IDs.
     * Any photo deleted from the user's Gallery is immediately soft-deleted from Orbit's index.
     */
    suspend fun reconcileDeletedGalleryDocs(context: Context): Int = withContext(Dispatchers.IO) {
        if (!hasMediaPermission(context)) return@withContext 0
        val dao = TaskDatabase.getInstance(context).brainDao()
        val docs = runCatching { dao.getEntitiesByType(BrainEntityType.DOCUMENT) }.getOrDefault(emptyList())
        if (docs.isEmpty()) return@withContext 0

        val liveUris = HashSet<String>()
        runCatching {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.MediaColumns._ID),
                null,
                null,
                null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    liveUris += ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id).toString()
                }
            }
        }
        // Safety guard: never wipe everything if MediaStore returns empty unexpectedly due to OS glitch
        if (liveUris.isEmpty()) return@withContext 0

        val staleIds = ConfidentialVaultService.findDeletedDocIds(docs, sourceLabelFilter = "Gallery", liveUris = liveUris)
        for (id in staleIds) {
            dao.softDeleteEntity(id)
        }
        staleIds.size
    }

    suspend fun indexRecentGalleryDocuments(
        context: Context,
        maxNewImages: Int = 20
    ): Int = withContext(Dispatchers.IO) {
        if (!hasMediaPermission(context)) return@withContext 0
        val mem = MemoryPressureMonitor.capture(context)
        val batchLimit = selectBatchLimit(mem.availableMb, mem.isLowMemory, maxNewImages)
        if (batchLimit <= 0) return@withContext 0

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val seenKeys = prefs.getStringSet(KEY_INDEXED_IDS, emptySet())
            ?.toMutableSet()
            ?: mutableSetOf()

        val relCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.MediaColumns.RELATIVE_PATH
        } else {
            MediaStore.MediaColumns.DATA
        }
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            relCol
        )

        data class Candidate(val id: Long, val name: String, val mime: String, val modified: Long, val folder: String)

        val candidates = mutableListOf<Candidate>()
        runCatching {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                var scanned = 0
                while (cursor.moveToNext() && scanned < 150) {
                    scanned++
                    val id = cursor.getLong(0)
                    val name = cursor.getString(1)?.takeIf { it.isNotBlank() } ?: continue
                    val mime = cursor.getString(2)?.takeIf { it.isNotBlank() } ?: "image/*"
                    val modified = cursor.getLong(3)
                    val folder = cursor.getString(4).orEmpty()
                    val key = "$id:$modified"
                    if (key !in seenKeys) {
                        candidates += Candidate(id, name, mime, modified, folder)
                    }
                }
            }
        }

        if (candidates.isEmpty()) return@withContext 0

        val prioritized = candidates.sortedByDescending { c ->
            val fl = c.folder.lowercase(Locale.ROOT)
            val nl = c.name.lowercase(Locale.ROOT)
            if (PRIORITY_FOLDERS.any { fl.contains(it) || nl.contains(it) }) 1 else 0
        }.take(batchLimit)

        var indexedCount = 0
        try {
            for (item in prioritized) {
                val loopMem = MemoryPressureMonitor.capture(context)
                if (loopMem.isLowMemory || loopMem.availableMb < 650L) break
                val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, item.id)
                val key = "${item.id}:${item.modified}"
                val text = runCatching {
                    OcrPerceptionService.extractTextFromImageUri(context, uri)
                }.getOrNull().orEmpty().trim()
                seenKeys += key
                if (looksLikeDocumentText(text)) {
                    runCatching {
                        ConfidentialVaultService.ingestRawText(
                            context = context,
                            title = item.name,
                            rawText = text,
                            sourceLabel = "Gallery",
                            sourceUri = uri.toString(),
                            mimeType = item.mime
                        )
                        indexedCount++
                    }
                }
            }
        } finally {
            OcrPerceptionService.closeClients()
        }

        val trimmedKeys = if (seenKeys.size > MAX_TRACKED_KEYS) {
            seenKeys.toList().takeLast(MAX_TRACKED_KEYS).toSet()
        } else {
            seenKeys
        }
        prefs.edit().putStringSet(KEY_INDEXED_IDS, trimmedKeys).apply()
        indexedCount
    }

    /**
     * Permanently syncs & reconciles PDFs inside a user-granted folder (`ACTION_OPEN_DOCUMENT_TREE`,
     * e.g. Downloads or WhatsApp Documents). Stores ZERO copied PDFs — only encrypted index text.
     */
    suspend fun indexGrantedPdfFolder(
        context: Context,
        maxNewPdfs: Int = 15
    ): Int = withContext(Dispatchers.IO) {
        val treeUri = getPdfTreeUri(context) ?: return@withContext 0
        if (!hasPdfTreePermission(context)) return@withContext 0

        val mem = MemoryPressureMonitor.capture(context)
        val batchLimit = selectBatchLimit(mem.availableMb, mem.isLowMemory, maxNewPdfs)
        if (batchLimit <= 0) return@withContext 0

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val seenKeys = prefs.getStringSet(KEY_INDEXED_PDF_IDS, emptySet())
            ?.toMutableSet()
            ?: mutableSetOf()

        val parentDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return@withContext 0
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )

        data class PdfItem(val uri: Uri, val name: String, val key: String)

        val liveUris = HashSet<String>()
        val newPdfs = mutableListOf<PdfItem>()
        runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val docId = cursor.getString(0) ?: continue
                    val name = cursor.getString(1)?.takeIf { it.isNotBlank() } ?: continue
                    val mime = cursor.getString(2).orEmpty()
                    val modified = cursor.getLong(3)
                    val isPdf = mime == "application/pdf" || name.endsWith(".pdf", ignoreCase = true)
                    if (!isPdf) continue
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    liveUris += docUri.toString()
                    val key = "$docId:$modified"
                    if (key !in seenKeys) {
                        newPdfs += PdfItem(docUri, name, key)
                    }
                }
            }
        }

        // Reconcile deleted PDFs (only when folder read returned something, avoiding accidental wipe if SD card unmounted)
        if (liveUris.isNotEmpty()) {
            val dao = TaskDatabase.getInstance(context).brainDao()
            val docs = runCatching { dao.getEntitiesByType(BrainEntityType.DOCUMENT) }.getOrDefault(emptyList())
            val staleIds = ConfidentialVaultService.findDeletedDocIds(docs, sourceLabelFilter = "PDF Folder", liveUris = liveUris)
            for (id in staleIds) {
                dao.softDeleteEntity(id)
            }
        }

        var indexed = 0
        try {
            for (pdf in newPdfs.take(batchLimit)) {
                val loopMem = MemoryPressureMonitor.capture(context)
                if (loopMem.isLowMemory || loopMem.availableMb < 650L) break
                val text = runCatching {
                    OcrPerceptionService.extractTextFromPdfUri(context, pdf.uri, maxPages = 5)
                }.getOrNull().orEmpty().trim()
                seenKeys += pdf.key
                if (text.length >= 24) {
                    runCatching {
                        ConfidentialVaultService.ingestRawText(
                            context = context,
                            title = pdf.name,
                            rawText = text,
                            sourceLabel = "PDF Folder",
                            sourceUri = pdf.uri.toString(),
                            mimeType = "application/pdf"
                        )
                        indexed++
                    }
                }
            }
        } finally {
            OcrPerceptionService.closeClients()
        }

        val trimmed = if (seenKeys.size > MAX_TRACKED_KEYS) {
            seenKeys.toList().takeLast(MAX_TRACKED_KEYS).toSet()
        } else {
            seenKeys
        }
        prefs.edit().putStringSet(KEY_INDEXED_PDF_IDS, trimmed).apply()
        indexed
    }

    fun schedulePeriodic(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiresBatteryNotLow(true)
            .build()
        val request = PeriodicWorkRequestBuilder<GalleryDocumentIndexerWorker>(6, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    fun runOnce(context: Context) {
        if (!hasMediaPermission(context) && !hasPdfTreePermission(context)) return
        WorkManager.getInstance(context.applicationContext)
            .enqueue(OneTimeWorkRequestBuilder<GalleryDocumentIndexerWorker>().build())
    }
}
