package com.praxis.orbit.call

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.provider.MediaStore
import com.praxis.orbit.retrieval.PhoneContextQueryEngine
import com.praxis.orbit.retrieval.PhoneQueryKind
import com.praxis.orbit.vault.PhotoMemoryEngine
import java.io.File

internal enum class RestrictedRoute { CHAT, PHOTOS, BLOCKED }
internal data class RestrictedReply(
    val text: String, val images: List<Bitmap> = emptyList(), val generated: Boolean = false,
    val shownIds: Set<Long> = emptySet()
)

internal object RestrictedSession {
    fun enabled(context: Context) = context.packageName == "com.praxis.orbit.stt" &&
        File(context.filesDir, "restricted_voice_test").isFile

    private val action = Regex("""(?i)\b(?:send|forward|share|post|publish|upload|delete|erase|remove|rename|move|copy|edit|save|schedule|remind|book|dial|purchase|pay|email|message|text|set an? alarm)\b|^(?:(?:please|can you|could you)\s+)?call\b""")
    private val picture = Regex("""(?i)\b(?:photos?|photographs?|pictures?|pics?|images?|gallery|albums?)\b""")
    private val recent = Regex("""(?i)^(?:please )?(?:show|open|find)(?: me)?(?: my| the)?(?: most)?(?: recent| latest| newest| last)? (?:photos|pictures|gallery|images|pics)[.!?]*$""")

    fun route(input: String): RestrictedRoute {
        val text = input.trim()
        if (action.containsMatchIn(text)) return RestrictedRoute.BLOCKED
        if (PhoneContextQueryEngine.classifyQuery(text) == PhoneQueryKind.MEDIA_SEARCH) {
            if (picture.containsMatchIn(text) && PhoneContextQueryEngine.wantsGalleryContext(text))
                return RestrictedRoute.PHOTOS
            return RestrictedRoute.BLOCKED
        }
        return RestrictedRoute.CHAT
    }

    private val more = Regex("""(?i)^(?:please )?(?:(?:can|could) you )?(?:show|find)(?: me)? (?:some )?(?:more|other|different)(?: photos| pictures| images| pics)?[.!?]*$""")
    fun resolveFollowUp(input: String, previous: String?): String =
        if (previous != null && more.matches(input.trim())) previous else input

    fun remaining(records: List<com.praxis.orbit.vault.PhotoMemoryRecord>, seen: Set<Long>) =
        records.filterNot { it.mediaId in seen }.distinctBy { it.mediaId }

    fun photos(context: Context, input: String, seen: Set<Long>): RestrictedReply {
        check(enabled(context) && route(input) == RestrictedRoute.PHOTOS)
        val records = PhotoMemoryEngine.loadIndex(context).filter {
            !it.isVideo && !it.isSensitive && !it.isOtpJunk && it.mimeType.startsWith("image/") &&
                it.mediaId > 0 && it.contentUri == ContentUris.withAppendedId(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it.mediaId).toString()
        }
        if (records.isEmpty()) return RestrictedReply("No eligible photos are available in the local index.")
        fun matches(items: List<com.praxis.orbit.vault.PhotoMemoryRecord>) =
            if (recent.matches(input.trim())) items.sortedByDescending { it.dateTakenMs }.take(12)
            else PhotoMemoryEngine.searchRecords(items, input, limit = 12)
        val found = matches(remaining(records, seen))
        if (found.isEmpty()) {
            val exhausted = seen.isNotEmpty() && matches(records.filter { it.mediaId in seen }).isNotEmpty()
            return RestrictedReply(if (exhausted) "There are no more matching photos in the local index."
                else "I couldn't find a matching photo in the local index.")
        }
        val seenNow = mutableSetOf<Long>()
        val resolver = context.contentResolver
        val images = found.asSequence().mapNotNull { record ->
            val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, record.mediaId)
            runCatching {
                if (android.os.Build.VERSION.SDK_INT >= 29)
                    resolver.loadThumbnail(uri, android.util.Size(384,384), null)
                else @Suppress("DEPRECATION") MediaStore.Images.Thumbnails.getThumbnail(
                    resolver, record.mediaId, MediaStore.Images.Thumbnails.MINI_KIND, null)
            }.getOrNull()?.also { seenNow.add(record.mediaId) }
        }.take(3).toList()
        val label = when (images.size) {
            0 -> "I couldn't read the matching photos. Check photo access."
            1 -> "Here is one matching photo."
            else -> "Here are ${images.size} matching photos."
        }
        return RestrictedReply(label, images, shownIds = seenNow)
    }
}
