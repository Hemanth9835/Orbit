package com.praxis.orbit.execution

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class ContactMatch(
    val displayName: String,
    val phoneNumber: String
)

/**
 * Fast (< 25 ms) on-device Android Contacts lookup with exact SQL prefix/substring matching
 * plus offline phonetic & edit-distance fallback (e.g. "Maridul" / "Maritul" -> "Mredhul").
 */
object NativeContactsReader {
    // These patterns are used inside the per-word, per-contact scoring loop.
    private val unreadable = Regex("[^\\p{L}\\p{N}\\s._-]")
    private val spaces = Regex("\\s+")
    private val nameSeparator = Regex("[\\s._-]+")
    private val nonLetters = Regex("[^a-z]")

    fun findContactsMatching(
        context: Context,
        nameQuery: String,
        limit: Int = 3,
        minSimilarity: Double = 0.68
    ): List<ContactMatch> {
        val clean = nameQuery.trim()
        if (clean.length < 2) return emptyList()
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPerm) return emptyList()

        val matches = mutableListOf<ContactMatch>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        val selection = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?"
        val args = arrayOf("%$clean%")

        try {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                selection,
                args,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                while (cursor.moveToNext() && matches.size < limit) {
                    val name = cursor.getString(0)?.trim().orEmpty()
                    val num = cursor.getString(1)?.trim().orEmpty()
                    if (name.isNotBlank() && matches.none { it.displayName.equals(name, ignoreCase = true) }) {
                        matches += ContactMatch(displayName = name, phoneNumber = num)
                    }
                }
            }

            if (matches.size < limit && clean.length >= 4) {
                val scoredCandidates = mutableListOf<Pair<Double, ContactMatch>>()
                val seenNames = matches.map { it.displayName.lowercase(Locale.ROOT) }.toHashSet()
                context.contentResolver.query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    projection,
                    null,
                    null,
                    "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
                )?.use { cursor ->
                    var scanned = 0
                    while (cursor.moveToNext() && scanned < 450) {
                        scanned++
                        val name = cursor.getString(0)?.trim().orEmpty()
                        val num = cursor.getString(1)?.trim().orEmpty()
                        val key = name.lowercase(Locale.ROOT)
                        if (name.isBlank() || key in seenNames) continue
                        seenNames += key
                        val score = contactSimilarityScore(clean, name)
                        if (score >= minSimilarity) {
                            scoredCandidates += score to ContactMatch(displayName = name, phoneNumber = num)
                        }
                    }
                }
                scoredCandidates
                    .sortedByDescending { it.first }
                    .take(limit - matches.size)
                    .forEach { matches += it.second }
            }
        } catch (_: SecurityException) {
            return emptyList()
        }
        return matches
    }

    fun findByPhoneNumber(context: Context, rawNumber: String): ContactMatch? {
        val targetDigits = rawNumber.replace(Regex("[^\\d]"), "")
        if (targetDigits.length < 6) return null
        val tail = targetDigits.takeLast(min(10, targetDigits.length))
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPerm) return null

        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                null
            )?.use { cursor ->
                var scanned = 0
                while (cursor.moveToNext() && scanned < 600) {
                    scanned++
                    val name = cursor.getString(0)?.trim().orEmpty()
                    val num = cursor.getString(1)?.trim().orEmpty()
                    val numDigits = num.replace(Regex("[^\\d]"), "")
                    val nameDigits = name.replace(Regex("[^\\d]"), "")
                    if ((numDigits.length >= 6 && (numDigits.endsWith(tail) || targetDigits.endsWith(numDigits.takeLast(min(8, numDigits.length))))) ||
                        (nameDigits.length >= 6 && (nameDigits.contains(tail) || tail.contains(nameDigits)))
                    ) {
                        return ContactMatch(
                            displayName = cleanReadableName(name).ifBlank { name },
                            phoneNumber = num.ifBlank { rawNumber }
                        )
                    }
                }
            }
        }
        return null
    }

    internal fun cleanReadableName(raw: String): String =
        raw.replace(unreadable, " ")
            .replace(spaces, " ")
            .trim()

    internal fun contactSimilarityScore(query: String, candidateName: String): Double {
        val qClean = normalizeLetters(query)
        if (qClean.length < 2) return 0.0
        val rawTokens = candidateName.split(nameSeparator)
            .map { normalizeLetters(it) }
            .filter { it.length >= 2 }
        val fullLetters = normalizeLetters(candidateName)
        val tokens = if (fullLetters.length >= 2) rawTokens + fullLetters else rawTokens
        if (tokens.isEmpty()) return 0.0

        var best = 0.0
        val qSkeleton = consonantSkeleton(qClean)
        for (token in tokens) {
            if (token.isEmpty()) continue
            if (token == qClean) return 1.0
            if (token.startsWith(qClean) || qClean.startsWith(token)) {
                best = max(best, 0.90)
                continue
            }
            val tSkeleton = consonantSkeleton(token)
            if (qSkeleton.length >= 3 && tSkeleton == qSkeleton) {
                best = max(best, 0.92)
                continue
            }
            if (abs(token.length - qClean.length) > 4) continue
            val maxLen = max(token.length, qClean.length)
            val rawSim = 1.0 - (levenshtein(qClean, token).toDouble() / maxLen)
            val skelMax = max(qSkeleton.length, tSkeleton.length)
            val skelSim = if (skelMax >= 3) 1.0 - (levenshtein(qSkeleton, tSkeleton).toDouble() / skelMax) else 0.0
            val combined = max(rawSim, skelSim * 0.95)
            if (combined > best) best = combined
        }
        return best
    }

    private fun normalizeLetters(raw: String): String =
        raw.lowercase(Locale.ROOT).replace(nonLetters, "")

    private fun consonantSkeleton(letters: String): String {
        if (letters.isEmpty()) return ""
        val simplified = letters
            .replace("ph", "f")
            .replace("dh", "d")
            .replace("th", "t")
            .replace("bh", "b")
            .replace("kh", "k")
            .replace("gh", "g")
            .replace("sh", "s")
            .replace("ch", "c")
            .replace("w", "v")
            .replace("q", "k")
        val sb = StringBuilder(simplified.length)
        simplified.forEachIndexed { idx, ch ->
            val isVowel = ch in charArrayOf('a', 'e', 'i', 'o', 'u', 'y', 'h')
            if (idx == 0 || !isVowel) {
                if (sb.isEmpty() || sb.last() != ch) {
                    sb.append(ch)
                }
            }
        }
        return sb.toString()
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.length]
    }
}
