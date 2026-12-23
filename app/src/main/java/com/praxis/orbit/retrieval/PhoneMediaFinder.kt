package com.praxis.orbit.retrieval

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.webkit.MimeTypeMap
import java.io.File
import java.util.Locale

enum class PhoneMediaKind {
    PHOTO,
    VIDEO,
    AUDIO,
    FILE
}

data class PhoneMediaHit(
    val id: Long,
    val contentUri: Uri,
    val displayName: String,
    val mimeType: String,
    val folderName: String,
    val kind: PhoneMediaKind
)

/**
 * Full-device zero-duplication local file finder for Photos, Videos, Audio/Sound,
 * PDFs, and Documents — searches across ALL local folders (NOT restricted to Orbit's Vault).
 * Uses MediaStore + tokenized matching + optional direct storage scan when All Files Access
 * (`MANAGE_EXTERNAL_STORAGE`) is granted on sideloaded builds.
 */
object PhoneMediaFinder {

    private val stopWords = setOf(
        "find", "my", "the", "a", "an", "show", "me", "open", "search", "fetch", "get", "look",
        "photo", "photos", "pic", "pics", "picture", "pictures", "image", "images", "screenshot", "screenshots",
        "video", "videos", "clip", "clips", "audio", "sound", "sounds", "recording", "recordings", "voice", "note",
        "song", "songs", "music", "track", "file", "files", "document", "documents", "doc", "docs", "pdf",
        "of", "for", "from", "in", "on", "to", "with", "that", "this", "all", "whole", "gallery", "phone", "device"
    )

    private val DOC_EXTENSIONS = setOf(
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv", "md", "zip", "json"
    )
    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "heic", "gif")
    private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "mov", "avi", "webm", "3gp")
    private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "wav", "aac", "ogg", "opus", "flac", "amr")

    fun hasAllFilesAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { Environment.isExternalStorageManager() }.getOrDefault(false)
        } else {
            true
        }
    }

    fun openAllFilesAccessSettings(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        return runCatching {
            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.recoverCatching {
            val fallback = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(fallback)
        }.isSuccess
    }

    fun extractSearchTokens(rawQuery: String): List<String> {
        return rawQuery.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9\\s._-]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 2 && it !in stopWords }
            .distinct()
    }

    fun extractSearchKeyword(rawQuery: String): String {
        return extractSearchTokens(rawQuery).joinToString(" ").trim()
    }

    fun searchAll(
        context: Context,
        rawQuery: String,
        limit: Int = 8
    ): List<PhoneMediaHit> {
        val out = mutableListOf<PhoneMediaHit>()
        val seen = mutableSetOf<String>()
        for (kind in listOf(PhoneMediaKind.PHOTO, PhoneMediaKind.FILE, PhoneMediaKind.AUDIO, PhoneMediaKind.VIDEO)) {
            if (out.size >= limit) break
            val hits = searchMedia(context, rawQuery, kind, limit = limit)
            for (h in hits) {
                val k = "${h.displayName.lowercase(Locale.ROOT)}:${h.folderName.lowercase(Locale.ROOT)}"
                if (seen.add(k)) {
                    out += h
                    if (out.size >= limit) break
                }
            }
        }
        return out
    }

    fun searchMedia(
        context: Context,
        rawQuery: String,
        kind: PhoneMediaKind,
        limit: Int = 15
    ): List<PhoneMediaHit> {
        val tokens = extractSearchTokens(rawQuery)
        val uri = when (kind) {
            PhoneMediaKind.PHOTO -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            PhoneMediaKind.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            PhoneMediaKind.AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            PhoneMediaKind.FILE -> MediaStore.Files.getContentUri("external")
        }

        val relCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.MediaColumns.RELATIVE_PATH
        } else {
            MediaStore.MediaColumns.DATA
        }
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            relCol
        )

        // Query a bounded recent batch, then match tokens flexibly (fixes "meeting audio" missing "meeting_20.m4a")
        val selection = if (tokens.size == 1) {
            "(${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? OR $relCol LIKE ?)"
        } else null
        val args = if (tokens.size == 1) {
            arrayOf("%${tokens.first()}%", "%${tokens.first()}%")
        } else null

        val hits = mutableListOf<PhoneMediaHit>()
        val seenNames = mutableSetOf<String>()
        try {
            val maxScan = if (tokens.size >= 2) 400 else limit * 2
            context.contentResolver.query(
                uri,
                projection,
                selection,
                args,
                "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                var scanned = 0
                while (cursor.moveToNext() && hits.size < limit && scanned < maxScan) {
                    scanned++
                    val id = cursor.getLong(0)
                    val name = cursor.getString(1) ?: continue
                    val mime = cursor.getString(2) ?: defaultMimeFor(kind, name)
                    val folder = cursor.getString(3).orEmpty().trim('/')
                    if (kind == PhoneMediaKind.FILE && !isLikelyDocumentOrFile(name, mime)) continue
                    if (tokens.isNotEmpty() && !matchesTokens("$name $folder $mime", tokens)) continue
                    val dedup = "${name.lowercase(Locale.ROOT)}:${folder.lowercase(Locale.ROOT)}"
                    if (!seenNames.add(dedup)) continue
                    hits += PhoneMediaHit(
                        id = id,
                        contentUri = ContentUris.withAppendedId(uri, id),
                        displayName = name,
                        mimeType = mime,
                        folderName = folder.substringAfterLast('/').ifBlank { folder },
                        kind = kind
                    )
                }
            }
        } catch (_: SecurityException) {
            // Fall through to direct All-Files scan if granted
        }

        // Direct filesystem fallback when All Files Access (`MANAGE_EXTERNAL_STORAGE`) is granted
        if (hits.size < limit && hasAllFilesAccess()) {
            val fsHits = scanExternalStorageFallback(kind, tokens, limit - hits.size, seenNames)
            hits += fsHits
        }
        return hits
    }

    internal fun matchesTokens(haystack: String, tokens: List<String>): Boolean {
        if (tokens.isEmpty()) return true
        val lower = haystack.lowercase(Locale.ROOT)
        return tokens.any { lower.contains(it) }
    }

    private fun isLikelyDocumentOrFile(name: String, mime: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext in DOC_EXTENSIONS || ext in IMAGE_EXTENSIONS || ext in VIDEO_EXTENSIONS || ext in AUDIO_EXTENSIONS) {
            return true
        }
        return mime.startsWith("application/") || mime.startsWith("text/") ||
            mime.startsWith("image/") || mime.startsWith("video/") || mime.startsWith("audio/")
    }

    private fun defaultMimeFor(kind: PhoneMediaKind, name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
        return when (kind) {
            PhoneMediaKind.PHOTO -> "image/*"
            PhoneMediaKind.VIDEO -> "video/*"
            PhoneMediaKind.AUDIO -> "audio/*"
            PhoneMediaKind.FILE -> "*/*"
        }
    }

    private fun scanExternalStorageFallback(
        kind: PhoneMediaKind,
        tokens: List<String>,
        needed: Int,
        seenNames: MutableSet<String>
    ): List<PhoneMediaHit> {
        if (needed <= 0) return emptyList()
        val root = runCatching { Environment.getExternalStorageDirectory() }.getOrNull() ?: return emptyList()
        val priorityDirs = listOf(
            File(root, "Download"),
            File(root, "Documents"),
            File(root, "Recordings"),
            File(root, "Music"),
            File(root, "DCIM"),
            File(root, "Pictures"),
            File(root, "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Documents"),
            File(root, "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images"),
            File(root, "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Audio"),
            File(root, "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes")
        ).filter { it.exists() && it.isDirectory }

        val allowedExts = when (kind) {
            PhoneMediaKind.PHOTO -> IMAGE_EXTENSIONS
            PhoneMediaKind.VIDEO -> VIDEO_EXTENSIONS
            PhoneMediaKind.AUDIO -> AUDIO_EXTENSIONS
            PhoneMediaKind.FILE -> DOC_EXTENSIONS + IMAGE_EXTENSIONS + AUDIO_EXTENSIONS + VIDEO_EXTENSIONS
        }

        val out = mutableListOf<PhoneMediaHit>()
        var syntheticId = 900_000_000L
        var visited = 0
        for (dir in priorityDirs) {
            if (out.size >= needed || visited > 2500) break
            dir.walkTopDown().maxDepth(3).forEach { file ->
                if (out.size >= needed || visited > 2500) return@forEach
                if (!file.isFile) return@forEach
                visited++
                val ext = file.extension.lowercase(Locale.ROOT)
                if (ext !in allowedExts) return@forEach
                val folder = file.parentFile?.name.orEmpty()
                if (tokens.isNotEmpty() && !matchesTokens("${file.name} $folder", tokens)) return@forEach
                val dedup = "${file.name.lowercase(Locale.ROOT)}:${folder.lowercase(Locale.ROOT)}"
                if (!seenNames.add(dedup)) return@forEach
                out += PhoneMediaHit(
                    id = syntheticId++,
                    contentUri = Uri.fromFile(file),
                    displayName = file.name,
                    mimeType = defaultMimeFor(kind, file.name),
                    folderName = folder,
                    kind = kind
                )
            }
        }
        return out
    }
}
