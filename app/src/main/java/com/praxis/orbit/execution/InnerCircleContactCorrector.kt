package com.praxis.orbit.execution

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import java.util.Locale

data class ContactCorrectionResult(
    val correctedText: String,
    val resolvedContacts: List<ContactMatch>,
    val phoneticHints: List<ContactMatch> = emptyList()
)

/**
 * Inner-Circle Phonetic Contact Dictionary (Phase 2):
 * Resolves phonetic ASR misses on real contact names (e.g. "Riddell" / "Maridul" / "Maritul" -> "Mredhul")
 * before routing to Confirm-Once actions or Gemma 4.
 */
object InnerCircleContactCorrector {

    private const val CACHE_TTL_MS = 5 * 60_000L

    private val NAME_CUES = setOf("call", "calling", "friend", "named", "contact", "message", "text", "whatsapp", "dial")
    private val TO_PERSON_PRECEEDING = setOf("talk", "speak", "write", "send", "message", "text", "reply", "listen")
    private val TRAVEL_VERBS = setOf("went", "go", "going", "travel", "travelled", "traveled", "fly", "flew", "drive", "drove", "moved", "heading")
    private val spaces = Regex("\\s+")
    private val nonLetters = Regex("[^a-z]")

    private fun isDestination(words: List<String>, index: Int): Boolean =
        index >= 2 && words[index - 1].equals("to", ignoreCase = true) &&
            words[index - 2].lowercase(Locale.ROOT) in TRAVEL_VERBS
    private val NON_NAME_WORDS = setOf(
        "call", "calling", "whom", "home", "dial", "asked", "ask", "connect", "online", "know", "need",
        "friend", "number", "whose", "what", "even", "saying", "only", "able", "here", "schedule",
        "meeting", "teammates", "improvement", "platform", "groceries", "tomatoes", "potatoes",
        "dinner", "lunch", "breakfast", "morning", "evening", "afternoon", "tonight", "today",
        "tomorrow", "yesterday", "alarm", "calendar", "reminder", "notes", "office",
        "home", "work", "music", "weather", "when", "where", "which", "would", "could",
        "should", "please", "someone", "myself", "everyone", "minutes", "hours",
        "nearby", "contacts", "names", "that", "this", "there", "well", "good", "okay",
        "send", "sent", "sending", "proceed", "receive", "received", "setting", "loop", "game",
        "abhi", "nahin", "nahi", "bola", "maine", "kaun", "kya", "hain", "haan", "pata",
        "bevkuf", "bewakoof", "peacefully", "gallery", "image", "images", "insurance", "bike", "screenshot",
        "park", "matri", "matrix", "delhi", "world", "click", "clicked", "exercise", "accessories",
        "days", "back", "none", "match", "matches", "whiteboard", "marker", "transformer", "transformers",
        "manali", "mcleodganj", "dharamshala", "camera", "photos", "photographs", "vault", "daily",
        "access", "permission", "location", "trip", "architecture", "usually", "write", "chalo", "theek"
    )

    @Volatile
    private var cachedContacts: List<ContactMatch> = emptyList()

    @Volatile
    private var cachedAtMs: Long = 0L

    fun invalidateCache() {
        cachedContacts = emptyList()
        cachedAtMs = 0L
    }

    fun loadPhoneContactsCached(context: Context): List<ContactMatch> {
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPerm) return emptyList()

        val now = System.currentTimeMillis()
        val existing = cachedContacts
        if (existing.isNotEmpty() && (now - cachedAtMs) < CACHE_TTL_MS) {
            return existing
        }

        val loaded = mutableListOf<ContactMatch>()
        val seen = HashSet<String>()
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
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                while (cursor.moveToNext() && loaded.size < 450) {
                    val name = cursor.getString(0)?.trim().orEmpty()
                    val num = cursor.getString(1)?.trim().orEmpty()
                    val key = name.lowercase(Locale.ROOT)
                    if (name.isNotBlank() && seen.add(key)) {
                        loaded += ContactMatch(displayName = name, phoneNumber = num)
                    }
                }
            }
        }
        if (loaded.isNotEmpty()) {
            cachedContacts = loaded
            cachedAtMs = now
        }
        return loaded
    }

    fun correctTranscript(
        context: Context,
        transcript: String,
        alternatives: List<String> = emptyList()
    ): ContactCorrectionResult {
        val contacts = loadPhoneContactsCached(context)
        if (contacts.isEmpty()) return ContactCorrectionResult(transcript, emptyList(), emptyList())
        return correctTranscriptWithContacts(transcript, contacts, alternatives)
    }

    /**
     * Pure-Kotlin helper testable without Android Context.
     * Combines exact cue-slot rewrite (`>= 0.70` or strong Indian phonetic match) with
     * cue-agnostic Double-Metaphone Retrieval-Augmented Candidates (`phoneticHints`) across
     * primary + N-best ASR beams.
     */
    fun correctTranscriptWithContacts(
        transcript: String,
        knownContacts: List<ContactMatch>,
        alternatives: List<String> = emptyList()
    ): ContactCorrectionResult {
        if (transcript.isBlank() || knownContacts.isEmpty()) {
            return ContactCorrectionResult(transcript, emptyList(), emptyList())
        }
        val words = transcript.split(spaces).toMutableList()
        val resolved = linkedMapOf<String, ContactMatch>()
        val hints = linkedMapOf<String, ContactMatch>()

        for (i in words.indices) {
            // A city stored in a contact label is not evidence of a person being addressed.
            if (isDestination(words, i)) continue
            val rawWord = words[i]
            val clean = rawWord.trim('.', ',', '?', '!', '"', '\'', ':', ';')
            if (clean.length < 4 || !clean.all { it.isLetter() }) continue
            val lower = clean.lowercase(Locale.ROOT)
            if (lower in NON_NAME_WORDS || lower in COMMON_ENGLISH_NON_NAMES) continue

            val prevClean = words.getOrNull(i - 1)
                ?.trim('.', ',', '?', '!')
                ?.lowercase(Locale.ROOT)
                .orEmpty()
            val prev2Clean = words.getOrNull(i - 2)
                ?.trim('.', ',', '?', '!')
                ?.lowercase(Locale.ROOT)
                .orEmpty()
            val isCueSlot = prevClean in NAME_CUES ||
                (prevClean == "to" && prev2Clean in TO_PERSON_PRECEEDING)
            val isMidSentenceCapitalized = i > 0 && clean.first().isUpperCase()

            var bestMatch: ContactMatch? = null
            var bestScore = 0.0
            var bestRawSim = 0.0
            var bestPhoneticScore = 0.0
            for (contact in knownContacts) {
                val score = NativeContactsReader.contactSimilarityScore(clean, contact.displayName)
                val pScore = phoneticSimilarity(clean, contact.displayName)
                val effective = maxOf(score, pScore * 0.88)
                if (effective > bestScore) {
                    bestScore = effective
                    bestRawSim = score
                    bestPhoneticScore = pScore
                    bestMatch = contact
                }
            }

            // Cued slots ("call Riddell", "send to Vinayak") allow phonetic >= 0.70 rewrites.
            // Never expand an uncued word into a multi-word address book label.
            val shouldRewriteCued = isCueSlot && bestScore >= 0.70
            val shouldRewriteUncuedCapitalized = !isCueSlot && isMidSentenceCapitalized &&
                clean.length >= 5 && bestMatch != null && bestMatch.displayName.all { it.isLetter() } &&
                (bestRawSim >= 0.78 || (bestPhoneticScore >= 0.92 &&
                    bestTokenCharSimilarity(clean, bestMatch.displayName) >= 0.65))

            if (bestMatch != null && (shouldRewriteCued || shouldRewriteUncuedCapitalized)) {
                val preferredFirstToken = NativeContactsReader.cleanReadableName(bestMatch.displayName)
                    .ifBlank { bestMatch.displayName.trim() }
                val trailingPunct = rawWord.substring(rawWord.indexOf(clean) + clean.length)
                words[i] = "$preferredFirstToken$trailingPunct"
                val key = "${bestMatch.displayName}|${bestMatch.phoneNumber}"
                resolved.putIfAbsent(key, bestMatch)
                hints.putIfAbsent(key, bestMatch)
            } else if (bestMatch != null && (bestScore >= 0.72 || bestPhoneticScore >= 0.88) &&
                (isCueSlot || clean.length >= 7 || bestTokenCharSimilarity(clean, bestMatch.displayName) >= 0.60)) {
                val key = "${bestMatch.displayName}|${bestMatch.phoneNumber}"
                hints.putIfAbsent(key, bestMatch)
            }
        }

        // Also scan N-best alternative beams so contacts dropped from beam #1 still surface as hints
        for (alt in alternatives) {
            if (alt.isBlank() || alt == transcript) continue
            val altWords = alt.split(spaces)
            for ((index, token) in altWords.withIndex()) {
                if (isDestination(altWords, index)) continue
                val clean = token.trim('.', ',', '?', '!', '"', '\'', ':', ';')
                val lower = clean.lowercase(Locale.ROOT)
                if (clean.length < 4 || !clean.all { it.isLetter() } || lower in NON_NAME_WORDS || lower in COMMON_ENGLISH_NON_NAMES) continue
                for (contact in knownContacts) {
                    val sim = NativeContactsReader.contactSimilarityScore(clean, contact.displayName)
                    val pSim = phoneticSimilarity(clean, contact.displayName)
                    if (sim >= 0.74 || pSim >= 0.88) {
                        val key = "${contact.displayName}|${contact.phoneNumber}"
                        hints.putIfAbsent(key, contact)
                    }
                }
            }
        }

        return ContactCorrectionResult(
            correctedText = words.joinToString(" "),
            resolvedContacts = resolved.values.toList(),
            phoneticHints = hints.values.take(4).toList()
        )
    }

    /**
     * Consonant-skeleton encoder tuned for Indian-English / Hinglish ASR shifts
     * (e.g., "puffineet" <-> "Bhavneet", "maridul" <-> "Mredhul", "anill" <-> "Anil").
     */
    internal fun indianPhoneticSkeleton(raw: String): String {
        val cleaned = raw.lowercase(Locale.ROOT).replace(nonLetters, "")
        if (cleaned.length < 3) return cleaned
        val replaced = cleaned
            .replace("bh", "P")
            .replace("ph", "P")
            .replace("dh", "T")
            .replace("th", "T")
            .replace("sh", "S")
            .replace("ch", "C")
            .replace("kh", "K")
            .replace("gh", "K")
            .replace("zh", "J")
            .replace("ee", "i")
            .replace("oo", "u")
            .replace("aa", "a")
        val out = StringBuilder()
        var last = '\u0000'
        for ((idx, ch) in replaced.withIndex()) {
            val mapped = when (ch) {
                'b', 'p', 'f', 'v', 'w', 'P' -> 'P'
                'd', 't', 'T' -> 'T'
                'g', 'k', 'q', 'K' -> 'K'
                's', 'z', 'S' -> 'S'
                'j', 'C' -> 'J'
                'c' -> 'K'
                'm' -> 'M'
                'n' -> 'N'
                'r' -> 'R'
                'l' -> 'L'
                'y' -> 'Y'
                'h' -> if (idx == 0) 'H' else '\u0000'
                'a', 'e', 'i', 'o', 'u' -> if (idx == 0) 'A' else '\u0000'
                else -> ch
            }
            if (mapped != '\u0000' && mapped != last) {
                out.append(mapped)
                last = mapped
            }
        }
        return out.toString()
    }

    internal fun phoneticSimilarity(token: String, contactDisplayName: String): Double {
        val readable = NativeContactsReader.cleanReadableName(contactDisplayName)
        if (readable.isBlank() || readable.none { it.isLetter() }) return 0.0
        val tokenSkel = indianPhoneticSkeleton(token)
        if (tokenSkel.length < 3) return 0.0

        var best = 0.0
        for (part in readable.split(spaces)) {
            val partSkel = indianPhoneticSkeleton(part)
            if (partSkel.length < 3) continue
            val minLen = minOf(tokenSkel.length, partSkel.length).toDouble()
            val maxLen = maxOf(tokenSkel.length, partSkel.length).toDouble()
            if (minLen / maxLen < 0.60) continue
            if (tokenSkel == partSkel) return 0.96
            val dist = levenshtein(tokenSkel, partSkel)
            val ratio = (1.0 - dist.toDouble() / maxLen).coerceIn(0.0, 1.0)
            if (ratio > best) best = ratio
        }
        return best
    }

    private fun bestTokenCharSimilarity(token: String, contactDisplayName: String): Double {
        val readable = NativeContactsReader.cleanReadableName(contactDisplayName)
        if (readable.isBlank()) return 0.0
        val lowToken = token.lowercase(Locale.ROOT)
        var best = 0.0
        for (part in readable.split(spaces)) {
            val lowPart = part.lowercase(Locale.ROOT).replace(nonLetters, "")
            if (lowPart.length < 3) continue
            val maxLen = maxOf(lowToken.length, lowPart.length).toDouble()
            val dist = levenshtein(lowToken, lowPart)
            val sim = (1.0 - dist.toDouble() / maxLen).coerceIn(0.0, 1.0)
            if (sim > best) best = sim
        }
        return best
    }

    private fun levenshtein(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = i - 1
            dp[0] = i
            for (j in 1..b.length) {
                val cur = dp[j]
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + cost)
                prev = cur
            }
        }
        return dp[b.length]
    }

    private val COMMON_ENGLISH_NON_NAMES = setOf(
        "about", "after", "again", "already", "also", "another", "apart", "around", "asking",
        "because", "before", "being", "better", "between", "brief", "building", "business",
        "change", "check", "could", "current", "details", "doing", "during", "either", "every",
        "first", "forget", "found", "getting", "going", "great", "having", "hello", "helps",
        "improvement", "improvements", "instead", "insurance", "keep", "later", "listen", "little",
        "looks", "making", "maybe", "means", "never", "night", "nothing", "number", "online",
        "orbit", "other", "papers", "paper", "part", "people", "phone", "plant", "please",
        "presentation", "proactive", "process", "quite", "reach", "ready", "really", "reason",
        "remember", "remind", "reply", "right", "schedule", "scheduled", "second", "serious",
        "should", "since", "something", "sorry", "speak", "start", "still", "summarize", "summary",
        "support", "taking", "talk", "talking", "telling", "thank", "thanks", "their", "them", "these", "thing",
        "things", "think", "thinking", "those", "though", "through", "time", "today", "tomorrow", "trying",
        "understand", "until", "update", "updates", "using", "waiting", "wants", "water", "weather", "weeks",
        "weird", "what", "when", "where", "which", "while", "whole", "whose", "will", "without",
        "words", "working", "would", "wrong", "yeah", "year", "years", "yesterday", "your", "previous", "conversation",
        "present", "respond", "response", "sister", "brother", "father", "mother",
        "then", "than", "dinner", "lunch", "hall", "friends", "plans", "plants", "free", "peacefully",
        "recent", "place", "around", "similar", "somehow", "looking", "learn", "learning", "python",
        "interview", "roles", "deep", "slides", "share", "notes", "notice", "card", "files", "audio",
        "video", "sound", "record", "recording", "setting", "settings", "month", "months", "week",
        "earlier", "almost", "already", "actually", "basically", "clearly", "simply", "direct", "directly"
    )
}
