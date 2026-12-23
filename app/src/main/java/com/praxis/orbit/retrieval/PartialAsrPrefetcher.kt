package com.praxis.orbit.retrieval

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.praxis.orbit.execution.ContactMatch
import com.praxis.orbit.execution.InnerCircleContactCorrector
import com.praxis.orbit.execution.NativeContactsReader
import com.praxis.orbit.execution.NativeNote
import com.praxis.orbit.execution.NativeNotesOrchestrator
import com.praxis.orbit.execution.NativeScheduleItem
import com.praxis.orbit.execution.NativeScheduleReader
import com.praxis.orbit.memory.LocalSemanticEmbedder
import com.praxis.orbit.personalization.OrbitUserPreferences
import com.praxis.orbit.personalization.UserPreferencesStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Chapter 2 Non-Canceling Incremental Scout:
 * - Never cancels in-flight calendar/notes warmups on every ASR partial token
 * - Incrementally scans only newly spoken delta words with Double-Metaphone Phonetic RAC
 * - Pre-warms Calendar, Notes, UserPreferences, and 384-dim MiniLM query vectors before FinalTranscript arrives.
 */
object PartialAsrPrefetcher {

    private const val CALENDAR_CACHE_TTL_MS = 15_000L
    private const val PREFS_CACHE_TTL_MS = 30_000L
    private const val PARTIAL_DEBOUNCE_MS = 240L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var contactsJob: Job? = null

    @Volatile
    private var baselineJob: Job? = null

    @Volatile
    private var embedJob: Job? = null

    @Volatile
    private var lastPartialKey: String = ""

    @Volatile
    private var lastTriggeredAtMs: Long = 0L

    @Volatile
    private var cachedTodayEvents: Pair<Long, List<NativeScheduleItem>>? = null

    @Volatile
    private var cachedTomorrowEvents: Pair<Long, List<NativeScheduleItem>>? = null

    @Volatile
    private var cachedPrefs: Pair<Long, OrbitUserPreferences>? = null

    @Volatile
    private var cachedMatchedContacts: List<ContactMatch> = emptyList()

    private val scannedDeltaTokens: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun shouldPrefetchCalendar(lower: String): Boolean {
        return lower.contains("today") ||
            lower.contains("tomorrow") ||
            lower.contains("schedule") ||
            lower.contains("calendar") ||
            lower.contains("meeting") ||
            lower.contains("presentation") ||
            lower.contains("appointment") ||
            lower.contains("deadline") ||
            lower.contains("remind") ||
            lower.contains("free") ||
            lower.contains("busy") ||
            lower.contains("plan") ||
            lower.contains("brief") ||
            lower.contains("day") ||
            lower.contains("agenda")
    }

    fun shouldPrefetchContacts(lower: String): Boolean {
        return lower.contains("call") ||
            lower.contains("dial") ||
            lower.contains("whatsapp") ||
            lower.contains("text") ||
            lower.contains("message") ||
            lower.contains("number") ||
            lower.contains("contact") ||
            lower.contains("friend") ||
            lower.contains("remind") ||
            lower.contains("not ") ||
            Regex("""\d{5,}""").containsMatchIn(lower)
    }

    fun extractCandidateTokens(text: String): List<String> {
        return text.trim()
            .split(Regex("""\s+"""))
            .map { it.trim('.', ',', '?', '!', '"', '\'') }
            .filter { it.length >= 3 && it.any(Char::isLetter) }
    }

    fun resetTurnState() {
        scannedDeltaTokens.clear()
        lastPartialKey = ""
    }

    fun warmCallBaseline(context: Context) {
        val appCtx = context.applicationContext
        if (baselineJob?.isActive == true) return
        baselineJob = scope.launch {
            if (ContextCompat.checkSelfPermission(appCtx, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED) {
                refreshCalendarCachesLocked(appCtx)
            }
            if (ContextCompat.checkSelfPermission(appCtx, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
                runCatching { InnerCircleContactCorrector.loadPhoneContactsCached(appCtx) }
            }
            runCatching {
                val p = UserPreferencesStore(appCtx).preferencesFlow.first()
                cachedPrefs = System.currentTimeMillis() to p
            }
        }
    }

    fun onPartialTranscript(context: Context, partialText: String) {
        val cleaned = partialText.trim()
        if (cleaned.length < 4) return
        val lower = cleaned.lowercase(Locale.ROOT)
        val now = System.currentTimeMillis()
        if (lower == lastPartialKey || (now - lastTriggeredAtMs) < PARTIAL_DEBOUNCE_MS) return

        val needContacts = shouldPrefetchContacts(lower) || cleaned.length >= 12
        val needCalendar = shouldPrefetchCalendar(lower)
        lastPartialKey = lower
        lastTriggeredAtMs = now
        val appCtx = context.applicationContext

        if (needCalendar && ContextCompat.checkSelfPermission(appCtx, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED) {
            val freshToday = cachedTodayEvents?.let { (now - it.first) < CALENDAR_CACHE_TTL_MS } == true
            if (!freshToday && baselineJob?.isActive != true) {
                baselineJob = scope.launch { refreshCalendarCachesLocked(appCtx) }
            }
        }

        if (needContacts && ContextCompat.checkSelfPermission(appCtx, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
            val tokens = extractCandidateTokens(cleaned)
            val newDelta = tokens.filter { scannedDeltaTokens.add(it.lowercase(Locale.ROOT)) }
            val hasDigits = Regex("""\d{5,}""").containsMatchIn(cleaned)
            if ((newDelta.isNotEmpty() || hasDigits) && contactsJob?.isActive != true) {
                contactsJob = scope.launch {
                    val all = InnerCircleContactCorrector.loadPhoneContactsCached(appCtx)
                    val hits = LinkedHashSet<ContactMatch>(cachedMatchedContacts)
                    for (tok in newDelta) {
                        for (c in all) {
                            val exactSim = NativeContactsReader.contactSimilarityScore(tok, c.displayName)
                            val phoneSim = if (tok.length >= 4) InnerCircleContactCorrector.phoneticSimilarity(tok, c.displayName) else 0.0
                            if (exactSim >= 0.70 || phoneSim >= 0.85) {
                                hits += c
                            }
                        }
                    }
                    Regex("""\d{5,}""").find(cleaned)?.value?.let { digits ->
                        NativeContactsReader.findByPhoneNumber(appCtx, digits)?.let { hit ->
                            hits += hit
                        }
                    }
                    cachedMatchedContacts = hits.toList()
                }
            }
        }

        // Speculative MiniLM embedding warm-up on longer stabilized partials (0ms wait at FinalTranscript)
        if (cleaned.length >= 12 && LocalSemanticEmbedder.isNeuralActive() && embedJob?.isActive != true) {
            embedJob = scope.launch {
                runCatching { LocalSemanticEmbedder.embed(cleaned) }
            }
        }
    }

    suspend fun getPreferencesCached(context: Context): OrbitUserPreferences? {
        val now = System.currentTimeMillis()
        val existing = cachedPrefs
        if (existing != null && (now - existing.first) < PREFS_CACHE_TTL_MS) {
            return existing.second
        }
        val fresh = runCatching { UserPreferencesStore(context.applicationContext).preferencesFlow.first() }.getOrNull()
        if (fresh != null) cachedPrefs = now to fresh
        return fresh
    }

    fun findNotesQuick(context: Context, query: String): List<NativeNote> {
        return runCatching {
            NativeNotesOrchestrator(File(context.applicationContext.filesDir, "orbit_notes")).findMatchingNotes(query)
        }.getOrDefault(emptyList())
    }

    fun getTodayEventsCached(context: Context): List<NativeScheduleItem> {
        val now = System.currentTimeMillis()
        val existing = cachedTodayEvents
        if (existing != null && (now - existing.first) < CALENDAR_CACHE_TTL_MS) {
            return existing.second
        }
        val fresh = NativeScheduleReader.readEventsForDate(context, LocalDate.now())
        cachedTodayEvents = now to fresh
        return fresh
    }

    fun getTomorrowEventsCached(context: Context): List<NativeScheduleItem> {
        val now = System.currentTimeMillis()
        val existing = cachedTomorrowEvents
        if (existing != null && (now - existing.first) < CALENDAR_CACHE_TTL_MS) {
            return existing.second
        }
        val fresh = NativeScheduleReader.readEventsForDate(context, LocalDate.now().plusDays(1))
        cachedTomorrowEvents = now to fresh
        return fresh
    }

    fun getPrefetchedContactsSnapshot(): List<ContactMatch> = cachedMatchedContacts

    private fun refreshCalendarCachesLocked(context: Context) {
        val now = System.currentTimeMillis()
        val todayFresh = NativeScheduleReader.readEventsForDate(context, LocalDate.now())
        cachedTodayEvents = now to todayFresh
        val tomorrowFresh = NativeScheduleReader.readEventsForDate(context, LocalDate.now().plusDays(1))
        cachedTomorrowEvents = now to tomorrowFresh
    }
}
