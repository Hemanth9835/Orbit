package com.praxis.orbit.input

import android.content.Context
import com.praxis.orbit.execution.ContactMatch
import com.praxis.orbit.execution.InnerCircleContactCorrector
import com.praxis.orbit.execution.NativeContactsReader
import java.io.File
import java.util.Locale

/**
 * Generates dynamic contact-name biasing phrases and Sherpa-ONNX hotwords files from the user's
 * local phonebook so both Android streaming ASR (API 33+) and Sherpa-ONNX Transducer decoders boost
 * real Indian/personal contact names at recognition time.
 */
object ContactHotwordsManager {

    const val HOTWORDS_FILE = "contact_hotwords.txt"
    private const val MAX_BIASING_PHRASES = 64

    val ORBIT_DOMAIN_HOTWORDS = listOf(
        "vault", "gallery", "whiteboard", "transformer", "architecture",
        "Manali", "McLeodganj", "Dharamshala", "insurance", "reminder",
        "screenshot", "schedule", "notifications", "permission", "photos"
    )

    fun extractBiasingTerms(contacts: List<ContactMatch>, maxTerms: Int = MAX_BIASING_PHRASES): List<String> {
        if (contacts.isEmpty()) return emptyList()
        val ordered = linkedSetOf<String>()
        for (contact in contacts) {
            val cleaned = NativeContactsReader.cleanReadableName(contact.displayName)
                .replace(Regex("""[^\p{L}\p{N}\s]"""), " ")
                .replace(Regex("""\s+"""), " ")
                .trim()
            if (cleaned.length < 3 || cleaned.all { it.isDigit() || it.isWhitespace() }) continue

            // Full readable contact name (e.g. "Aman TVS")
            if (ordered.add(cleaned) && ordered.size >= maxTerms) break

            // Individual alphabetic name tokens >= 3 chars (e.g. "Aman", "Mredhul")
            for (token in cleaned.split(' ')) {
                if (token.length >= 3 && token.all { it.isLetter() }) {
                    ordered.add(token)
                    if (ordered.size >= maxTerms) break
                }
            }
            if (ordered.size >= maxTerms) break
        }
        return ordered.toList()
    }

    fun formatSherpaHotwordsLines(terms: List<String>, score: Float = 3.2f): String {
        if (terms.isEmpty()) return ""
        return terms.joinToString("\n") { term ->
            "${term.uppercase(Locale.ROOT)} : $score"
        }
    }

    fun getBiasingStrings(context: Context): ArrayList<String> {
        val contacts = InnerCircleContactCorrector.loadPhoneContactsCached(context)
        return ArrayList(extractBiasingTerms(contacts))
    }

    fun syncHotwordsFile(context: Context, asrDir: File): File? {
        val contacts = InnerCircleContactCorrector.loadPhoneContactsCached(context)
        val terms = (extractBiasingTerms(contacts) + ORBIT_DOMAIN_HOTWORDS).distinct()
        if (terms.isEmpty()) return null
        return runCatching {
            asrDir.mkdirs()
            val outFile = File(asrDir, HOTWORDS_FILE)
            outFile.writeText(formatSherpaHotwordsLines(terms))
            outFile
        }.getOrNull()
    }
}
