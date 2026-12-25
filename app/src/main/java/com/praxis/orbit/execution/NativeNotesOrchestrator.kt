package com.praxis.orbit.execution

import android.content.Intent
import java.io.File

data class NativeNote(
    val id: String,
    val title: String,
    val body: String,
    val filePath: String,
    val lastModifiedMs: Long
)

/**
 * Phase 2: Native Notes Orchestrator.
 * - Maintains a clean local Markdown mirror (Documents/Orbit/) so Orbit has instant < 10 ms
 *   2-way read/write access and any external Notes/Markdown app can open them directly.
 * - Builds native Android share/create intents to push dictated notes straight into
 *   Google Keep, Samsung Notes, Obsidian, or the user's preferred Notes app.
 */
class NativeNotesOrchestrator(private val notesDir: File) {

    fun saveNote(title: String, body: String): NativeNote {
        if (!notesDir.exists()) notesDir.mkdirs()
        val safeTitle = title.trim().ifBlank { "Quick Note" }
        val slug = safeTitle.lowercase()
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .ifBlank { "note" }
        val id = "${slug}-${System.currentTimeMillis()}"
        val file = File(notesDir, "$id.md")
        val content = "# $safeTitle\n\n${body.trim()}\n"
        file.writeText(content)
        return NativeNote(
            id = id,
            title = safeTitle,
            body = body.trim(),
            filePath = file.absolutePath,
            lastModifiedMs = file.lastModified()
        )
    }

    fun findMatchingNotes(queryTopic: String, limit: Int = 3): List<NativeNote> {
        val tokens = queryTopic.lowercase()
            .split(Regex("\\s+"))
            .map { it.trim() }
            .filter { it.length >= 2 && it !in STOP_WORDS }
        if (tokens.isEmpty() || !notesDir.exists()) return emptyList()

        return notesDir.listFiles { f -> f.isFile && f.extension.equals("md", ignoreCase = true) }
            .orEmpty()
            .mapNotNull { file ->
                val raw = runCatching { file.readText() }.getOrNull() ?: return@mapNotNull null
                val lines = raw.lines()
                val title = lines.firstOrNull { it.startsWith("# ") }?.removePrefix("# ")?.trim()
                    ?: file.nameWithoutExtension
                val body = lines.dropWhile { it.startsWith("# ") || it.isBlank() }.joinToString("\n").trim()
                val haystack = "$title $body".lowercase()
                val score = tokens.count { haystack.contains(it) }
                if (score > 0) {
                    score to NativeNote(
                        id = file.nameWithoutExtension,
                        title = title,
                        body = body,
                        filePath = file.absolutePath,
                        lastModifiedMs = file.lastModified()
                    )
                } else null
            }
            .sortedWith(compareByDescending<Pair<Int, NativeNote>> { it.first }.thenByDescending { it.second.lastModifiedMs })
            .take(limit)
            .map { it.second }
    }

    fun buildPushToNotesAppIntent(title: String, body: String): Intent {
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TEXT, "$title\n\n$body")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private companion object {
        val STOP_WORDS = setOf("the", "my", "about", "for", "on", "to", "a", "an", "in", "of")
    }
}
