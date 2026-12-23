package com.praxis.orbit.ingestion

import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.ZipInputStream

data class WhatsAppParsedMessage(
    val dateHint: String,
    val sender: String,
    val body: String
)

data class WhatsAppImportResult(
    val chatLabel: String,
    val messageCount: Int,
    val signals: List<CrossAppSignal>
)

/**
 * 100% On-Device WhatsApp Export Chat Parser (Zero Root, Zero Cloud):
 * Parses official WhatsApp "Export chat -> Without media" `.zip` or `.txt` files
 * (both Android `dd/mm/yy, hh:mm - Sender: msg` and iOS `[dd/mm/yy, hh:mm:ss] Sender: msg`).
 * Extracts shared links (e.g., LinkedIn job links from a mentor/contact), promises,
 * bills, renewals, and travel PNRs directly into local PA Open Loops + Brain v9.
 */
object WhatsAppChatExportParser {

    private val ANDROID_LINE_REGEX = Regex(
        """^(\d{1,2}[/-]\d{1,2}[/-]\d{2,4}),\s+\d{1,2}:\d{2}(?:\s*[APap][Mm])?\s*[-–]\s*([^:]+):\s*(.*)$"""
    )
    private val IOS_LINE_REGEX = Regex(
        """^\[(\d{1,2}[/-]\d{1,2}[/-]\d{2,4}),\s+\d{1,2}:\d{2}(?::\d{2})?(?:\s*[APap][Mm])?]\s*([^:]+):\s*(.*)$"""
    )
    private val SYSTEM_SKIP_REGEX = Regex(
        """end-to-end encrypted|<media omitted>|this message was deleted|created group|added you|changed the subject""",
        RegexOption.IGNORE_CASE
    )
    private val URL_REGEX = Regex("""https?://[^\s<>"')\]]+""", RegexOption.IGNORE_CASE)

    fun looksLikeWhatsAppExport(text: String): Boolean {
        val sampleLines = text.lineSequence().take(12).toList()
        return sampleLines.any { line ->
            val trimmed = line.trim().removePrefix("\uFEFF")
            ANDROID_LINE_REGEX.matches(trimmed) || IOS_LINE_REGEX.matches(trimmed)
        }
    }

    fun parseZipStream(input: InputStream, fallbackName: String = "WhatsApp Chat"): WhatsAppImportResult {
        var chatText: String? = null
        var entryLabel = fallbackName
        ZipInputStream(input).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (!entry.isDirectory && entry.name.endsWith(".txt", ignoreCase = true)) {
                    entryLabel = entry.name
                        .substringAfterLast('/')
                        .removePrefix("WhatsApp Chat with ")
                        .removeSuffix(".txt")
                        .ifBlank { fallbackName }
                    chatText = zis.readBytes().toString(StandardCharsets.UTF_8)
                    zis.closeEntry()
                    break
                }
                zis.closeEntry()
            }
        }
        return if (chatText.isNullOrBlank()) {
            WhatsAppImportResult(chatLabel = fallbackName, messageCount = 0, signals = emptyList())
        } else {
            parseText(chatText!!, chatLabel = entryLabel)
        }
    }

    fun parseText(
        rawText: String,
        chatLabel: String = "WhatsApp Chat",
        maxSignals: Int = 25,
        nowMs: Long = System.currentTimeMillis()
    ): WhatsAppImportResult {
        val messages = mutableListOf<WhatsAppParsedMessage>()
        var currentDate = ""
        var currentSender = ""
        val currentBody = StringBuilder()

        fun flushCurrent() {
            val body = currentBody.toString().trim()
            if (currentSender.isNotBlank() && body.isNotBlank() && !SYSTEM_SKIP_REGEX.containsMatchIn(body)) {
                messages += WhatsAppParsedMessage(
                    dateHint = currentDate,
                    sender = currentSender.trim().take(40),
                    body = body
                )
            }
            currentBody.setLength(0)
        }

        rawText.lineSequence().forEach { rawLine ->
            val line = rawLine.trimEnd('\r').removePrefix("\uFEFF")
            val m = ANDROID_LINE_REGEX.matchEntire(line) ?: IOS_LINE_REGEX.matchEntire(line)
            if (m != null) {
                flushCurrent()
                currentDate = m.groupValues[1].trim()
                currentSender = m.groupValues[2].trim()
                currentBody.append(m.groupValues[3].trim())
            } else if (currentSender.isNotBlank() && line.isNotBlank()) {
                currentBody.append('\n').append(line.trim())
            }
        }
        flushCurrent()

        val seenKeys = mutableSetOf<String>()
        val extracted = mutableListOf<CrossAppSignal>()
        // Walk newest-first so most recent job links & promises survive the cap
        for (idx in messages.indices.reversed()) {
            val msg = messages[idx]
            val urls = URL_REGEX.findAll(msg.body)
                .map { it.value.trimEnd('.', ',', ';', ')', ']') }
                .distinct()
                .toList()

            if (urls.isNotEmpty()) {
                for (url in urls) {
                    val key = "url:${url.lowercase(Locale.ROOT)}"
                    if (!seenKeys.add(key)) continue
                    val sig = CrossAppSignalExtractor.extract(
                        senderOrTitle = msg.sender,
                        body = msg.body.replace(URL_REGEX, "").trim().let {
                            if (it.isBlank()) url else "$it $url"
                        },
                        appLabel = "WhatsApp",
                        timestampMs = nowMs - (messages.size - idx) * 1000L
                    )?.copy(
                        url = url,
                        dateHint = msg.dateHint.ifBlank { null }
                    ) ?: continue
                    extracted += sig
                    if (extracted.size >= maxSignals) break
                }
            } else {
                val sig = CrossAppSignalExtractor.extract(
                    senderOrTitle = msg.sender,
                    body = msg.body,
                    appLabel = "WhatsApp",
                    timestampMs = nowMs - (messages.size - idx) * 1000L
                )?.copy(dateHint = msg.dateHint.ifBlank { null }) ?: continue
                val key = "${sig.kind}:${sig.senderOrApp.lowercase(Locale.ROOT)}:${sig.summary.take(40).lowercase(Locale.ROOT)}"
                if (seenKeys.add(key)) {
                    extracted += sig
                }
            }
            if (extracted.size >= maxSignals) break
        }

        val resolvedLabel = messages.lastOrNull()?.sender
            ?.takeIf { chatLabel == "WhatsApp Chat" || chatLabel == "_chat" }
            ?: chatLabel.removePrefix("_").ifBlank { "WhatsApp Chat" }

        return WhatsAppImportResult(
            chatLabel = resolvedLabel,
            messageCount = messages.size,
            signals = extracted
        )
    }
}
