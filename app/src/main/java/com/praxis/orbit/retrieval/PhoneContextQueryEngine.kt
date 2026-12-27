package com.praxis.orbit.retrieval

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.CallLog
import androidx.core.content.ContextCompat
import com.praxis.orbit.agents.PeopleAgent
import com.praxis.orbit.data.TaskDatabase
import com.praxis.orbit.execution.ActionExecutionResult
import com.praxis.orbit.execution.ExternalAppHandoff
import com.praxis.orbit.execution.NativeScheduleReader
import com.praxis.orbit.ingestion.OrbitNotificationListenerService
import com.praxis.orbit.memory.PersonalMemoryLedger
import com.praxis.orbit.perception.SmsExpenseScanner
import com.praxis.orbit.ui.EphemeralPill
import kotlinx.coroutines.runBlocking
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class PhoneQueryKind {
    NOTIFICATIONS,
    MISSED_CALLS,
    EXPENSES_AND_BILLS,
    MEDIA_SEARCH,
    DAILY_BRIEFING,
    SCHEDULE_LOOKUP,
    UPCOMING_BIRTHDAYS,
    VAULT_SEARCH
}

data class PhoneContextOutcome(
    val kind: PhoneQueryKind,
    val spokenReply: String,
    val missingPermission: String? = null,
    val needsNotificationListenerSetup: Boolean = false,
    val pill: EphemeralPill? = null
)

/**
 * Unified On-Device Personal Context Query Engine (Phase 4):
 * Connects notifications, CallLog missed calls, SMS bills/expenses, MediaStore files,
 * and Daily Morning/Evening briefings into both Living Orb and Call Mode with zero cloud upload.
 */
object PhoneContextQueryEngine {

    // Places and dates narrow an explicit media search. They never start one.
    private val request = Regex("""^(?:hey orbit |orbit )?(?:please )?(?:(?:can|could|would|will) you (?:please )?)?(?:find|show|open|search(?: for)?|grab|fetch|locate|pull up|bring up|look up|display|retrieve|play|let me see)\b|^(?:where (?:is|are) my|where's my|do i have any|i want to see|i'm looking for|can i see)\b""")
    private val media = Regex("""\b(?:photos?|photographs?|pics?|pictures?|images?|videos?|clips?|audio|sounds?|recordings?|voice notes?|songs?|music|mp[34]|m4a|pdfs?|documents?|docs?|downloads?|zip files?|zips?|receipts?|invoices?|aadhaar|tickets?|files?|screenshots?|gallery|albums?)\b""")
    private val blocked = Regex("""\b(?:not|never|don't|do not|without|how to)\b""")

    private val otherTarget = Regex("""\b(?:weather|forecast|temperature|directions|traffic|restaurants?|hotels?|price|prices|camera|map)\b""")
    private val service = Regex("""^(?:frames?|studios?|editors?|editing|tutorials?|shops?|printers?|apps?|sizes?|formats?|storage|prices?)\b""")

    private val revisedRequest = Regex("""\b(?:actually|sorry|instead|i meant|i mean)\s+(?:just\s+)?(?=(?:show|open|find|tell|give|check|what|where|read|play|search|pull|display|look|fetch|bring|can|could|please|weather|directions)\b)""")
    private val figurative = Regex("""\b(?:big|bigger|whole|full)\s+picture\b(?!\s+of\b)""")

    internal fun isMediaRequest(text: String): Boolean {
        val normalized = text.lowercase(Locale.ROOT).replace('\u2019', '\'')
            .replace(Regex("""[,!?]+\s*|\s+"""), " ").trim()
        // A correction can replace the request, or just refine a place or date.
        val query = revisedRequest.split(normalized).last()
        if (!request.containsMatchIn(query) || blocked.containsMatchIn(normalized) ||
            figurative.containsMatchIn(query)) return false
        val item = media.find(query) ?: return false
        val before = query.substring(0, item.range.first)
        val after = query.substring(item.range.last + 1).trimStart()
        return !otherTarget.containsMatchIn(before) && !service.containsMatchIn(after)
    }

    internal fun wantsGalleryContext(text: String): Boolean =
        isMediaRequest(text) && resolveMediaKind(text) in setOf(PhoneMediaKind.PHOTO, PhoneMediaKind.VIDEO)

    fun classifyQuery(utterance: String): PhoneQueryKind? {
        val lower = utterance.trim().lowercase(Locale.ROOT)
        if (lower.isBlank()) return null

        val asksOrbitBriefTime = (lower.contains("what time") || lower.contains("when is") || lower.contains("time for")) &&
            (lower.contains("your morning") || lower.contains("your evening") || lower.contains("morning and evening") || lower.contains("brief for me"))
        if (asksOrbitBriefTime) {
            return null
        }

        val isMutationVerb = Regex("""\b(?:add|create|set|book|make|cancel|delete|remove|update|change|reschedule|postpone|move|shift|remind\s+me)\b""")
            .containsMatchIn(lower)

        val isScheduleOrReminderQuery = (lower.contains("schedule") || lower.contains("agenda") || lower.contains("on my calendar") ||
            lower.contains("free time") || lower.contains("when am i free") || lower.contains("free slot") ||
            lower.contains("what is left") || lower.contains("what's left") || lower.contains("still left for") ||
            Regex("""\breminders?\b""").containsMatchIn(lower) ||
            Regex("""\b(?:my\s+tasks?|pending\s+tasks?|what\s+tasks?|todo|to-do)\b""").containsMatchIn(lower)) &&
            (lower.contains("what") || lower.contains("check") || lower.contains("help me with") ||
                lower.contains("show") || lower.contains("list") || lower.contains("read") ||
                lower.contains("recall") || lower.contains("any ") || lower.contains("do i have") ||
                lower.contains("when") || lower.contains("complete") || lower.contains("full") ||
                lower.contains("left") || lower.contains("remaining") || lower.contains("free") ||
                lower.contains("yesterday") || lower.contains("today") || lower.contains("tomorrow") ||
                lower.contains("for the day") || lower.startsWith("my reminders") || lower.startsWith("reminders")) &&
            !isMutationVerb
        if (isScheduleOrReminderQuery) {
            return PhoneQueryKind.SCHEDULE_LOOKUP
        }

        val isBirthdayQuery = (lower.contains("birthday") || lower.contains("birthdays")) &&
            !Regex("""\b(?:add|create|set|remind(?:er)?|call|wish|message)\b""").containsMatchIn(lower)
        if (isBirthdayQuery) {
            return PhoneQueryKind.UPCOMING_BIRTHDAYS
        }

        // Never intercept reminders/appointments/future call plans being created/modified
        val isSchedulingIntent = Regex("""\b(?:set|schedule|remind\s+me|alarm|by\s+\d|at\s+\d)\b""").containsMatchIn(lower) ||
            (lower.contains("reminder") && isMutationVerb)
        if (isSchedulingIntent && !lower.contains("brief") && !lower.contains("summary")) {
            return null
        }

        return when {
            lower.contains("anything urgent") ||
                lower.contains("unread") ||
                lower.contains("notification") ||
                lower.contains("notifications") ||
                lower.contains("missed message") ||
                lower.contains("did anyone ping") ||
                lower.contains("any update from") ||
                (lower.contains("what did") && (lower.contains("message") || lower.contains("ping") || lower.contains("whatsapp") || lower.contains("email"))) ->
                PhoneQueryKind.NOTIFICATIONS

            lower.contains("missed call") ||
                lower.contains("who called") ||
                lower.contains("recent call") ||
                lower.contains("call log") ->
                PhoneQueryKind.MISSED_CALLS

            lower.contains("spend") ||
                lower.contains("spent") ||
                lower.contains("expense") ||
                lower.contains("expenses") ||
                lower.contains("money went out") ||
                lower.contains("pending bill") ||
                lower.contains("unpaid bill") ||
                lower.contains("bills due") ||
                lower.contains("transactions") ->
                PhoneQueryKind.EXPENSES_AND_BILLS

            isMediaRequest(lower) ->
                PhoneQueryKind.MEDIA_SEARCH

            lower.contains("brief me") ||
                lower.contains("daily briefing") ||
                lower.contains("morning briefing") ||
                lower.contains("evening briefing") ||
                lower.contains("catch me up") ->
                PhoneQueryKind.DAILY_BRIEFING

            lower.contains("wi-fi") ||
                lower.contains("wifi password") ||
                lower.contains("policy number") ||
                lower.contains("insurance") ||
                lower.contains("my vault") ||
                lower.contains("private vault") ||
                lower.contains("check vault") ||
                lower.contains("in my vault") ||
                lower.contains("my nda") ||
                lower.contains("my lease") ||
                lower.contains("my pan") ||
                lower.contains("pan number") ||
                lower.contains("pan card") ||
                lower.contains("my aadhaar") ||
                lower.contains("aadhaar number") ||
                lower.contains("my passport") ||
                lower.contains("passport number") ||
                lower.contains("bank statement") ||
                lower.contains("blood report") ||
                lower.contains("lab report") ||
                lower.contains("medical report") ||
                lower.contains("hba1c") ||
                lower.contains("driving license") ||
                lower.contains("license number") ||
                lower.contains("vehicle no") ||
                lower.contains("chassis") ||
                lower.contains("e-way bill") ||
                lower.contains("eway bill") ||
                lower.contains("last date of") ||
                lower.contains("expiry of") ||
                lower.contains("valid till") ||
                lower.contains("valid until") ||
                lower.contains("valid upto") ||
                Regex("""\bwhen\s+does\b.*\bexpir""").containsMatchIn(lower) ||
                (Regex("""\brc\b""").containsMatchIn(lower) && (lower.contains("image") || lower.contains("photo") || lower.contains("pic") || lower.contains("gallery") || lower.contains("fetch") || lower.contains("find") || lower.contains("show") || lower.contains("open") || lower.contains("paper") || lower.contains("copy") || lower.contains("where") || lower.contains("want") || lower.contains("went"))) ||
                ((lower.contains("explain") || lower.contains("decode") || lower.contains("what is in") || lower.contains("read")) && (lower.contains("screenshot") || lower.contains("image") || lower.contains("photo") || lower.contains("document") || lower.contains("pdf"))) ||
                (lower.contains("find ") && (lower.contains("screenshot") || lower.contains("insurance") || lower.contains("policy") || lower.contains("password") || lower.contains("pan") || lower.contains("rc") || lower.contains("passport") || lower.contains("report"))) ->
                PhoneQueryKind.VAULT_SEARCH

            else -> null
        }
    }

    fun tryAnswer(
        context: Context,
        utterance: String,
        ledger: PersonalMemoryLedger,
        userName: String,
        launchMediaOnHit: Boolean = true
    ): PhoneContextOutcome? {
        val kind = classifyQuery(utterance) ?: return null
        return when (kind) {
            PhoneQueryKind.NOTIFICATIONS -> handleNotificationsQuery(context, utterance)
            PhoneQueryKind.MISSED_CALLS -> handleMissedCallsQuery(context)
            PhoneQueryKind.EXPENSES_AND_BILLS -> handleExpensesQuery(context)
            PhoneQueryKind.MEDIA_SEARCH -> handleMediaSearchQuery(context, utterance, launchMediaOnHit)
            PhoneQueryKind.DAILY_BRIEFING -> PhoneContextOutcome(
                kind = PhoneQueryKind.DAILY_BRIEFING,
                spokenReply = buildDailyBriefingSummary(context, ledger, userName)
            )
            PhoneQueryKind.SCHEDULE_LOOKUP -> handleScheduleLookup(context, utterance, ledger)
            PhoneQueryKind.UPCOMING_BIRTHDAYS -> handleBirthdaysQuery(context)
            PhoneQueryKind.VAULT_SEARCH -> handleVaultSearchQuery(context, utterance)
        }
    }

    private fun handleVaultSearchQuery(context: Context, utterance: String): PhoneContextOutcome {
        val lower = utterance.lowercase(Locale.ROOT)
        val hits = runBlocking {
            com.praxis.orbit.vault.ConfidentialVaultService.search(context, utterance, limit = 5)
        }
        if (hits.isEmpty()) {
            val wantsMedia = lower.contains("image") || lower.contains("photo") || lower.contains("gallery") ||
                lower.contains("screenshot") || lower.contains("pdf") || Regex("""\brc\b""").containsMatchIn(lower)
            val stats = runBlocking {
                runCatching { com.praxis.orbit.vault.ConfidentialVaultService.estimateIndexStats(context) }.getOrNull()
            }
            if (wantsMedia) {
                val mediaHits = PhoneMediaFinder.searchMedia(
                    context = context,
                    rawQuery = utterance,
                    kind = if (lower.contains("pdf")) PhoneMediaKind.FILE else PhoneMediaKind.PHOTO,
                    limit = 5
                )
                if (mediaHits.isNotEmpty()) {
                    val items = mediaHits.map { media ->
                        com.praxis.orbit.ui.VisualMatchCardItem(
                            entityId = "media-${media.contentUri.hashCode()}",
                            displayTitle = media.displayName,
                            subtitle = media.folderName.ifBlank { "Gallery" },
                            sourceUri = media.contentUri.toString(),
                            mimeType = media.mimeType,
                            category = if (lower.contains("pdf")) "PDF" else "Gallery"
                        )
                    }
                    return PhoneContextOutcome(
                        kind = PhoneQueryKind.VAULT_SEARCH,
                        spokenReply = if (items.size == 1) {
                            "Found ${items.first().displayTitle} — tap to open."
                        } else {
                            "Found ${items.size} matches in your gallery — tap to open."
                        },
                        pill = EphemeralPill.VisualMatches(
                            id = "media-strip-${System.currentTimeMillis()}",
                            caption = "${items.size} match(es)",
                            items = items
                        )
                    )
                }
            }
            val indexedNote = stats?.let { "Searched ${it.docCount} indexed text photos & papers" }
                ?: "Searched your indexed vault"
            return PhoneContextOutcome(
                kind = PhoneQueryKind.VAULT_SEARCH,
                spokenReply = "$indexedNote — no clear match yet. Photos without readable text may need a manual share via +."
            )
        }
        val top = hits.first()
        val wantsExpiry = lower.contains("last date") || lower.contains("expir") ||
            lower.contains("valid") || lower.contains("renewal") || lower.contains("when")
        val expiryPair = top.highlights.firstOrNull { (k, _) ->
            k.contains("Expiry", ignoreCase = true) || k.contains("Valid", ignoreCase = true)
        }
        val reply = formatCleanVaultReply(
            hits = hits,
            wantsExpiry = wantsExpiry,
            expiryPair = expiryPair
        )
        val visualItems = hits.map { h ->
            com.praxis.orbit.ui.VisualMatchCardItem(
                entityId = h.entityId,
                displayTitle = h.displayTitle,
                subtitle = h.category,
                sourceUri = h.sourceUri,
                mimeType = h.mimeType,
                fullText = h.fullText,
                highlights = h.highlights,
                category = h.category
            )
        }
        return PhoneContextOutcome(
            kind = PhoneQueryKind.VAULT_SEARCH,
            spokenReply = reply,
            pill = EphemeralPill.VisualMatches(
                id = "vault-strip-${System.currentTimeMillis()}",
                caption = if (hits.size == 1) top.displayTitle else "${hits.size} matches",
                items = visualItems
            )
        )
    }

    internal fun formatCleanVaultReply(
        hits: List<com.praxis.orbit.vault.VaultSearchHit>,
        wantsExpiry: Boolean = false,
        expiryPair: Pair<String, String>? = null
    ): String {
        val top = hits.firstOrNull() ?: return "No matching paper found yet."
        return when {
            wantsExpiry && expiryPair != null ->
                "${top.displayTitle}: ${expiryPair.first.lowercase(Locale.ROOT)} is ${expiryPair.second}."
            hits.size == 1 ->
                "Found ${top.displayTitle} — tap to open or Mask."
            else ->
                "Found ${hits.size} matches — tap any preview to open."
        }
    }

    private fun handleScheduleLookup(
        context: Context,
        utterance: String,
        ledger: PersonalMemoryLedger
    ): PhoneContextOutcome {
        val lower = utterance.lowercase(Locale.ROOT)
        val dayOffset = when {
            lower.contains("yesterday") -> -1L
            lower.contains("tomorrow") -> 1L
            else -> 0L
        }
        val targetDate = LocalDate.now().plusDays(dayOffset)
        val dateMatcherLabel = when (dayOffset) {
            -1L -> "Yesterday"
            1L -> "Tomorrow"
            else -> "Today"
        }

        val events = if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED) {
            NativeScheduleReader.readEventsForDate(context, targetDate)
        } else emptyList()

        val plans = ledger.getCommitments()
            .filterNot { PersonalMemoryLedger.isJunkCommitmentDetail(it.detail) }

        val entries = ScheduleTemporalEngine.buildTemporalEntries(
            events = events,
            commitments = plans,
            dayOffset = dayOffset
        )
        val reply = ScheduleTemporalEngine.formatSpokenScheduleAnswer(
            utterance = utterance,
            entries = entries,
            dayOffset = dayOffset
        )
        val upcomingCount = entries.count { it.status == TemporalStatus.UPCOMING || it.status == TemporalStatus.IN_PROGRESS }
        val doneCount = entries.count { it.status == TemporalStatus.DONE }
        val pillSubtitle = when {
            entries.isEmpty() -> "Clear schedule"
            dayOffset == 0L && doneCount > 0 -> "$doneCount done • $upcomingCount left"
            else -> entries.first().let { "${it.startLabel} ${it.title}".trim() }
        }
        return PhoneContextOutcome(
            kind = PhoneQueryKind.SCHEDULE_LOOKUP,
            spokenReply = reply,
            pill = EphemeralPill.DeviceAction(
                id = "ctx-sched-$dateMatcherLabel",
                badge = "📅 SCHEDULE",
                title = "$dateMatcherLabel (${entries.size})",
                subtitle = pillSubtitle,
                actionLabel = "Done",
                confirmed = true
            )
        )
    }

    private fun handleBirthdaysQuery(context: Context): PhoneContextOutcome {
        val birthdays = runCatching {
            val brainDao = TaskDatabase.getInstance(context).brainDao()
            runBlocking { PeopleAgent(brainDao).getUpcomingBirthdays(daysAhead = 7) }
        }.getOrDefault(emptyList())

        val reply = if (birthdays.isEmpty()) {
            "I don't see any upcoming birthdays in the next 7 days in your personal graph."
        } else {
            val names = birthdays.take(4).joinToString(", ") { p ->
                val datePart = p.birthdayMmDd?.let { " ($it)" }.orEmpty()
                "${p.fullName}$datePart"
            }
            "Upcoming birthdays in the next 7 days: $names."
        }
        return PhoneContextOutcome(
            kind = PhoneQueryKind.UPCOMING_BIRTHDAYS,
            spokenReply = reply
        )
    }

    fun buildDailyBriefingSummary(
        context: Context,
        ledger: PersonalMemoryLedger,
        userName: String
    ): String {
        val namePart = userName.takeIf { it.isNotBlank() && !it.equals("Friend", ignoreCase = true) }
            ?.let { ", $it" }.orEmpty()

        val events = if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED) {
            NativeScheduleReader.readEventsForDate(context, LocalDate.now())
        } else emptyList()

        val plans = ledger.getCommitments().filterNot { PersonalMemoryLedger.isJunkCommitmentDetail(it.detail) }
        val unread = OrbitNotificationListenerService.getUnreadSummaries(limit = 5)
        val urgent = OrbitNotificationListenerService.getUrgentSignals(limit = 1).firstOrNull()
        val expiringDoc = runBlocking {
            com.praxis.orbit.vault.ConfidentialVaultService.findExpiringDocuments(context, withinDays = 30L).firstOrNull()
        }
        val staleContact = runBlocking {
            runCatching {
                val brainDao = TaskDatabase.getInstance(context).brainDao()
                com.praxis.orbit.ingestion.CallLogAnalyzer.findStaleInnerCircleContacts(brainDao, staleAfterDays = 14L).firstOrNull()
            }.getOrNull()
        }
        val missedCalls = countRecentMissedCalls(context)

        val parts = mutableListOf<String>()
        if (events.isNotEmpty()) {
            val first = events.first()
            parts += "${events.size} calendar event${if (events.size > 1) "s" else ""} today (first: ${first.title} at ${first.startTimeLabel})"
        } else if (plans.isNotEmpty()) {
            val first = plans.first()
            val dateBit = if (first.dateLabel.isNotBlank()) "${first.dateLabel} " else ""
            val timeBit = if (first.timeLabel.isNotBlank()) "for ${dateBit}at ${first.timeLabel} " else ""
            parts += "${plans.size} saved plan${if (plans.size > 1) "s" else ""} (${timeBit}${first.detail})"
        }
        if (urgent != null) {
            parts += urgent.summary
        } else if (unread.isNotEmpty()) {
            parts += "${unread.size} recent message${if (unread.size > 1) "s" else ""} from ${unread.first().senderOrTitle}"
        }
        if (expiringDoc != null) {
            val whenLabel = if (expiringDoc.daysRemaining <= 0) "due/expired" else "in ${expiringDoc.daysRemaining}d"
            parts += "${expiringDoc.title} expiring $whenLabel"
        }
        if (staleContact != null) {
            parts += "you haven't called ${staleContact.name} in ${staleContact.daysSinceLastCall} days"
        }
        if (missedCalls > 0) {
            parts += "$missedCalls missed call${if (missedCalls > 1) "s" else ""}"
        }

        return if (parts.isEmpty()) {
            "Hey$namePart — your day looks clear so far. Tell me what you're tackling or ask anything."
        } else {
            "Hey$namePart — you have ${parts.joinToString(", ")}."
        }
    }

    private fun handleNotificationsQuery(context: Context, utterance: String): PhoneContextOutcome {
        if (!OrbitNotificationListenerService.isNotificationAccessEnabled(context)) {
            return PhoneContextOutcome(
                kind = PhoneQueryKind.NOTIFICATIONS,
                spokenReply = "Notification access isn't connected yet. Tap Allow below so I can privately read your WhatsApp and Gmail alerts on-device.",
                needsNotificationListenerSetup = true,
                pill = EphemeralPill.DeviceAction(
                    id = "ctx-notif-perm",
                    badge = "🔔 PERMISSION",
                    title = "Private Notification Access",
                    subtitle = "Zero cloud upload — read unread WhatsApp & Gmail locally",
                    actionLabel = "Allow"
                )
            )
        }
        val senderQuery = Regex("""what did\s+([A-Za-z0-9._-]+)""", RegexOption.IGNORE_CASE)
            .find(utterance)?.groupValues?.getOrNull(1).orEmpty()
        val hits = if (senderQuery.isNotBlank()) {
            OrbitNotificationListenerService.findNotificationsFrom(senderQuery)
        } else {
            OrbitNotificationListenerService.getUnreadSummaries(limit = 4)
        }
        if (hits.isEmpty()) {
            return PhoneContextOutcome(
                kind = PhoneQueryKind.NOTIFICATIONS,
                spokenReply = if (senderQuery.isNotBlank()) {
                    "No recent unread messages from $senderQuery right now."
                } else {
                    "Nothing urgent in your recent notifications right now."
                }
            )
        }
        val summary = hits.take(3).joinToString("; ") { "${it.senderOrTitle} on ${it.appLabel}: ${it.body.take(55)}" }
        val top = hits.first()
        return PhoneContextOutcome(
            kind = PhoneQueryKind.NOTIFICATIONS,
            spokenReply = "Here's what arrived: $summary.",
            pill = EphemeralPill.DeviceAction(
                id = "ctx-notif-${top.timestampMs}",
                badge = "🔔 ${top.appLabel.uppercase(Locale.ROOT)}",
                title = top.senderOrTitle,
                subtitle = top.body.take(70),
                actionLabel = "Seen",
                confirmed = true
            )
        )
    }

    private fun handleMissedCallsQuery(context: Context): PhoneContextOutcome {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            return PhoneContextOutcome(
                kind = PhoneQueryKind.MISSED_CALLS,
                spokenReply = "Allow Call Log access so I can check who called or missed you today.",
                missingPermission = Manifest.permission.READ_CALL_LOG
            )
        }
        val callers = mutableListOf<String>()
        val projection = arrayOf(CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER, CallLog.Calls.TYPE)
        runCatching {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                projection,
                "${CallLog.Calls.TYPE} = ?",
                arrayOf(CallLog.Calls.MISSED_TYPE.toString()),
                "${CallLog.Calls.DATE} DESC"
            )?.use { cursor ->
                while (cursor.moveToNext() && callers.size < 4) {
                    val name = cursor.getString(0)?.trim().orEmpty()
                    val num = cursor.getString(1)?.trim().orEmpty()
                    val display = name.ifBlank { num }
                    if (display.isNotBlank() && display !in callers) {
                        callers += display
                    }
                }
            }
        }
        val reply = if (callers.isEmpty()) {
            "No missed calls found in your recent call log."
        } else {
            "Recent missed calls from: ${callers.joinToString(", ")}."
        }
        return PhoneContextOutcome(
            kind = PhoneQueryKind.MISSED_CALLS,
            spokenReply = reply,
            pill = callers.firstOrNull()?.let { first ->
                EphemeralPill.DeviceAction(
                    id = "ctx-call-${System.currentTimeMillis()}",
                    badge = "📲 MISSED CALLS",
                    title = callers.joinToString(", "),
                    subtitle = "${callers.size} recent caller(s)",
                    actionLabel = "Done",
                    confirmed = true
                )
            }
        )
    }

    private fun handleExpensesQuery(context: Context): PhoneContextOutcome {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            return PhoneContextOutcome(
                kind = PhoneQueryKind.EXPENSES_AND_BILLS,
                spokenReply = "Allow SMS access so I can scan your bank and bill alerts privately on-device.",
                missingPermission = Manifest.permission.READ_SMS
            )
        }
        val txs = SmsExpenseScanner.scanInbox(context, limit = 60)
        if (txs.isEmpty()) {
            return PhoneContextOutcome(
                kind = PhoneQueryKind.EXPENSES_AND_BILLS,
                spokenReply = "I didn't spot recent debit or bill alerts in your last 60 SMS messages."
            )
        }
        val totalMinor = txs.filterNot { it.isPayable }.sumOf { it.amountMinorUnits }
        val payables = txs.filter { it.isPayable }
        val topList = txs.take(3).joinToString(", ") {
            "${it.merchantOrParty} ₹${formatRupees(it.amountMinorUnits)}"
        }
        val pendingText = if (payables.isNotEmpty()) " Plus ${payables.size} pending bill alert(s)." else ""
        return PhoneContextOutcome(
            kind = PhoneQueryKind.EXPENSES_AND_BILLS,
            spokenReply = "Recent SMS expenses total ₹${formatRupees(totalMinor)} ($topList).$pendingText",
            pill = EphemeralPill.DeviceAction(
                id = "ctx-exp-${System.currentTimeMillis()}",
                badge = "💳 EXPENSES",
                title = "₹${formatRupees(totalMinor)} recent spend",
                subtitle = topList,
                actionLabel = "Seen",
                confirmed = true
            )
        )
    }

    internal fun resolveMediaKind(utterance: String): PhoneMediaKind {
        val lower = utterance.lowercase(Locale.ROOT)
        return when {
            lower.contains("audio") || lower.contains("sound") || lower.contains("recording") ||
                lower.contains("voice note") || lower.contains("song") || lower.contains("music") ||
                lower.contains("mp3") || lower.contains("m4a") -> PhoneMediaKind.AUDIO
            lower.contains("video") || lower.contains("clip") || lower.contains("mp4") -> PhoneMediaKind.VIDEO
            lower.contains("pdf") || lower.contains("document") || lower.contains("doc") ||
                lower.contains("file") || lower.contains("download") || lower.contains("zip") ||
                lower.contains("invoice") || lower.contains("receipt") -> PhoneMediaKind.FILE
            else -> PhoneMediaKind.PHOTO
        }
    }

    private fun handleMediaSearchQuery(
        context: Context,
        utterance: String,
        launchMediaOnHit: Boolean
    ): PhoneContextOutcome {
        val kind = resolveMediaKind(utterance)
        val requiredPerm = when {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU -> Manifest.permission.READ_EXTERNAL_STORAGE
            kind == PhoneMediaKind.VIDEO -> Manifest.permission.READ_MEDIA_VIDEO
            kind == PhoneMediaKind.AUDIO -> Manifest.permission.READ_MEDIA_AUDIO
            else -> Manifest.permission.READ_MEDIA_IMAGES
        }
        val permGranted = ContextCompat.checkSelfPermission(context, requiredPerm) == PackageManager.PERMISSION_GRANTED
        if (kind == PhoneMediaKind.FILE && !PhoneMediaFinder.hasAllFilesAccess() && !permGranted) {
            return PhoneContextOutcome(
                kind = PhoneQueryKind.MEDIA_SEARCH,
                spokenReply = "Enable All files access to search PDFs and documents anywhere on your phone.",
                pill = EphemeralPill.DeviceAction(
                    id = "all-files-access",
                    badge = "ACCESS",
                    title = "Allow All Files",
                    subtitle = "Search Downloads, WhatsApp Docs & local folders",
                    actionLabel = "Allow",
                    confirmed = false
                )
            )
        }
        if (!permGranted && !PhoneMediaFinder.hasAllFilesAccess()) {
            val label = when (kind) {
                PhoneMediaKind.AUDIO -> "Audio & Sound"
                PhoneMediaKind.VIDEO -> "Videos"
                else -> "Photos & Media"
            }
            return PhoneContextOutcome(
                kind = PhoneQueryKind.MEDIA_SEARCH,
                spokenReply = "Allow $label access so I can find that on your phone.",
                missingPermission = requiredPerm
            )
        }

        // Layer 1–4: Search PhotoMemoryEngine (Time + EXIF GPS Place + Trip Cluster + Visual Labels + OCR + MobileCLIP + dHash + Sharpness)
        if (kind == PhoneMediaKind.PHOTO || kind == PhoneMediaKind.VIDEO) {
            val memoryRecords = com.praxis.orbit.vault.PhotoMemoryEngine.loadIndex(context)
            val queryClipVec = if (com.praxis.orbit.vault.VisualClipEngine.isReady(context.filesDir)) {
                com.praxis.orbit.vault.VisualClipEngine.encodeText(context, utterance)
            } else null
            val memHits = com.praxis.orbit.vault.PhotoMemoryEngine.searchRecords(
                records = memoryRecords,
                rawQuery = utterance,
                limit = 6,
                queryClipVecBase64 = queryClipVec
            )
            if (memHits.isNotEmpty()) {
                val memItems = memHits.map { rec ->
                    val labelTitle = rec.placeName.ifBlank {
                        rec.displayName.substringBeforeLast('.').replace('_', ' ')
                    }.take(32)
                    com.praxis.orbit.ui.VisualMatchCardItem(
                        entityId = "mem-${rec.mediaId}",
                        displayTitle = labelTitle,
                        subtitle = com.praxis.orbit.vault.PhotoMemoryEngine.formatRecordSubtitle(rec),
                        sourceUri = rec.contentUri,
                        mimeType = rec.mimeType,
                        fullText = rec.ocrSnippet,
                        category = if (rec.isVideo) "Video" else rec.placeName.ifBlank { "Photo" }
                    )
                }
                return PhoneContextOutcome(
                    kind = PhoneQueryKind.MEDIA_SEARCH,
                    spokenReply = if (memItems.size == 1) "Found ${memItems.first().displayTitle}." else "Found ${memItems.size} moments.",
                    pill = EphemeralPill.VisualMatches(
                        id = "mem-strip-${System.currentTimeMillis()}",
                        caption = memItems.first().displayTitle,
                        items = memItems
                    )
                )
            }
        }

        val hits = PhoneMediaFinder.searchMedia(context, utterance, kind, limit = 6)
            .ifEmpty { PhoneMediaFinder.searchAll(context, utterance, limit = 6) }

        if (hits.isEmpty()) {
            if (!PhoneMediaFinder.hasAllFilesAccess() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                return PhoneContextOutcome(
                    kind = PhoneQueryKind.MEDIA_SEARCH,
                    spokenReply = "No match visible yet. Enable All files access to search every folder on your phone.",
                    pill = EphemeralPill.DeviceAction(
                        id = "all-files-access",
                        badge = "ACCESS",
                        title = "Allow All Files",
                        subtitle = "Unlocks hidden PDFs, WhatsApp Docs & recordings",
                        actionLabel = "Allow",
                        confirmed = false
                    )
                )
            }
            return PhoneContextOutcome(
                kind = PhoneQueryKind.MEDIA_SEARCH,
                spokenReply = "No matching file found on your phone."
            )
        }

        val visualItems = hits.map { h ->
            com.praxis.orbit.ui.VisualMatchCardItem(
                entityId = "media-${h.kind.name}-${h.id}",
                displayTitle = h.displayName.substringBeforeLast('.').replace('_', ' ').take(34),
                subtitle = h.folderName.ifBlank { h.kind.name.lowercase(Locale.ROOT) },
                sourceUri = h.contentUri.toString(),
                mimeType = h.mimeType,
                category = when (h.kind) {
                    PhoneMediaKind.AUDIO -> "Audio"
                    PhoneMediaKind.VIDEO -> "Video"
                    PhoneMediaKind.FILE -> h.displayName.substringAfterLast('.', "Doc").uppercase(Locale.ROOT)
                    PhoneMediaKind.PHOTO -> "Photo"
                }
            )
        }
        if (launchMediaOnHit && hits.size == 1) {
            val top = hits.first()
            ExternalAppHandoff.openContentInViewer(context, top.contentUri, top.mimeType)
        }
        return PhoneContextOutcome(
            kind = PhoneQueryKind.MEDIA_SEARCH,
            spokenReply = if (hits.size == 1) "Found ${visualItems.first().displayTitle}." else "Found ${hits.size} local matches.",
            pill = EphemeralPill.VisualMatches(
                id = "media-strip-${System.currentTimeMillis()}",
                caption = if (hits.size == 1) visualItems.first().displayTitle else "${hits.size} items",
                items = visualItems
            )
        )
    }

    private fun countRecentMissedCalls(context: Context): Int {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            return 0
        }
        var count = 0
        val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        runCatching {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls._ID),
                "${CallLog.Calls.TYPE} = ? AND ${CallLog.Calls.DATE} >= ?",
                arrayOf(CallLog.Calls.MISSED_TYPE.toString(), cutoff.toString()),
                null
            )?.use { cursor ->
                count = cursor.count
            }
        }
        return count
    }

    private fun formatRupees(minorUnits: Long): String {
        val major = minorUnits / 100L
        val rem = minorUnits % 100L
        return if (rem == 0L) "$major" else "$major.${rem.toString().padStart(2, '0')}"
    }
}
