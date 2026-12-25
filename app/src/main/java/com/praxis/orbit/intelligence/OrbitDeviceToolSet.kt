package com.praxis.orbit.intelligence

import android.content.Context
import android.util.Log
import com.google.ai.edge.litertlm.Tool
import com.google.ai.edge.litertlm.ToolParam
import com.google.ai.edge.litertlm.ToolSet
import com.praxis.orbit.call.OrbitCallScheduler
import com.praxis.orbit.data.TaskDatabase
import com.praxis.orbit.data.TrustOrigin
import com.praxis.orbit.data.brain.BrainEntityType
import com.praxis.orbit.data.brain.BrainSensitivity
import com.praxis.orbit.repository.BrainRepository
import com.praxis.orbit.execution.ActionExecutionResult
import com.praxis.orbit.execution.AlarmAdapter
import com.praxis.orbit.execution.CalendarAdapter
import com.praxis.orbit.execution.ContactMatch
import com.praxis.orbit.execution.InnerCircleContactCorrector
import com.praxis.orbit.execution.MessageChannel
import com.praxis.orbit.execution.NativeContactsReader
import com.praxis.orbit.execution.NativeNotesOrchestrator
import com.praxis.orbit.execution.ParsedPhoneAction
import com.praxis.orbit.execution.PhoneActionDispatcher
import com.praxis.orbit.memory.LocalSemanticEmbedder
import com.praxis.orbit.memory.PersonalMemoryLedger
import com.praxis.orbit.models.ExtractedTask
import com.praxis.orbit.models.TaskActionType
import com.praxis.orbit.orchestrator.ProposedTaskAction
import com.praxis.orbit.personalization.UserPreferencesStore
import com.praxis.orbit.retrieval.PartialAsrPrefetcher
import com.praxis.orbit.retrieval.PhoneContextQueryEngine
import com.praxis.orbit.ui.EphemeralPill
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * LiteRT-LM Native ToolSet (`@Tool` / `@ToolParam`) bridging Gemma 4 E4B directly to Orbit's
 * real on-device phone capabilities: Dialer, WhatsApp/SMS, Alarm, Proactive Reminder Call,
 * Maps/Media/App Launch, and Personal Phone Context Lookup.
 */
class OrbitDeviceToolSet(
    private val context: Context
) : ToolSet {

    private val ledger: PersonalMemoryLedger
        get() = PersonalMemoryLedger.shared(context)
    private val notes by lazy {
        NativeNotesOrchestrator(File(context.filesDir, "orbit_notes"))
    }
    private val preferencesStore by lazy { UserPreferencesStore(context.applicationContext) }

    private val turnPills = mutableListOf<EphemeralPill>()
    private val turnExecutedKeys = HashSet<String>()

    @Volatile
    private var lastResolvedContact: ContactMatch? = null

    fun resetTurnState() {
        synchronized(turnPills) {
            turnPills.clear()
            turnExecutedKeys.clear()
        }
    }

    fun consumeTurnPills(): List<EphemeralPill> = synchronized(turnPills) {
        val copy = turnPills.toList()
        turnPills.clear()
        copy
    }

    private fun recordPill(pill: EphemeralPill?) {
        if (pill == null) return
        synchronized(turnPills) {
            if (turnPills.size < 4) turnPills += pill
        }
    }

    private fun loadContacts(): List<ContactMatch> {
        val prefetched = PartialAsrPrefetcher.getPrefetchedContactsSnapshot()
        val cached = InnerCircleContactCorrector.loadPhoneContactsCached(context)
        return if (prefetched.isNotEmpty()) (prefetched + cached).distinctBy { "${it.displayName}|${it.phoneNumber}" } else cached
    }

    @Tool(description = "Dial contact or number.")
    fun dialContact(
        @ToolParam(description = "Name or digits") target: String
    ): Map<String, Any> {
        val contacts = loadContacts()
        val digitsOnly = target.replace(Regex("[^+\\d]"), "")
        val resolved = PhoneActionDispatcher.resolveBestContactMatch(target, contacts)
        val number = resolved?.phoneNumber?.takeIf { it.isNotBlank() } ?: digitsOnly
        val action = ParsedPhoneAction.Dial(resolved?.displayName ?: target.trim(), number)
        val outcome = PhoneActionDispatcher.executeParsed(context, action, contacts, lastResolvedContact, launchImmediately = true)
        outcome.resolvedContact?.let { lastResolvedContact = it }
        recordPill(outcome.pill)
        logTool("dial_contact", target, outcome.spokenReply)
        return mapOf(
            "status" to if (number.isNotBlank()) "opened_dialer" else "missing_number",
            "contact" to (resolved?.displayName ?: target),
            "summary" to outcome.spokenReply
        )
    }

    @Tool(description = "Prefill WhatsApp or SMS.")
    fun sendMessage(
        @ToolParam(description = "whatsapp|sms") channel: String,
        @ToolParam(description = "Contact name") recipient: String,
        @ToolParam(description = "Body") messageBody: String
    ): Map<String, Any> {
        val contacts = loadContacts()
        val ch = if (channel.contains("sms", ignoreCase = true) || channel.contains("text", ignoreCase = true)) {
            MessageChannel.SMS
        } else {
            MessageChannel.WHATSAPP
        }
        val resolved = PhoneActionDispatcher.resolveBestContactMatch(recipient, contacts)
        val action = ParsedPhoneAction.Message(
            channel = ch,
            contactName = resolved?.displayName ?: recipient.trim(),
            phoneNumber = resolved?.phoneNumber,
            body = messageBody.trim()
        )
        val outcome = PhoneActionDispatcher.executeParsed(context, action, contacts, lastResolvedContact, launchImmediately = true)
        outcome.resolvedContact?.let { lastResolvedContact = it }
        recordPill(outcome.pill)
        logTool("send_message", "$ch->$recipient", outcome.spokenReply)
        return mapOf("status" to "composer_opened", "summary" to outcome.spokenReply)
    }

    @Tool(description = "Set device alarm (24h).")
    fun setAlarm(
        @ToolParam(description = "0-23") hour24: Int,
        @ToolParam(description = "0-59") minute: Int,
        @ToolParam(description = "Label") label: String
    ): Map<String, Any> {
        val h = hour24.coerceIn(0, 23)
        val m = minute.coerceIn(0, 59)
        val time = LocalTime.of(h, m)
        val formatted = time.format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))
        val cleanLabel = label.trim().ifBlank { "Alarm" }
        ledger.recordCommitment("Alarm", formatted, cleanLabel)

        val proposal = ProposedTaskAction(
            index = 0,
            task = ExtractedTask(title = cleanLabel, actionType = TaskActionType.ALARM, startTime = "%02d:%02d".format(h, m)),
            resolvedDate = LocalDate.now(),
            resolvedStartTime = time,
            missingFields = emptyList(),
            conflicts = emptyList()
        )
        val res = AlarmAdapter.launchSetAlarm(context, proposal)
        recordPill(
            EphemeralPill.Alarm(
                id = "tool-alarm-${System.currentTimeMillis()}",
                timeLabel = formatted,
                label = cleanLabel,
                confirmed = res is ActionExecutionResult.Launched
            )
        )
        val summary = when (res) {
            is ActionExecutionResult.Launched -> res.message
            is ActionExecutionResult.Unavailable -> res.reason
        }
        logTool("set_alarm", "$formatted $cleanLabel", summary)
        return mapOf("status" to "alarm_ready", "time" to formatted, "summary" to summary)
    }

    @Tool(description = "Set/update Orbit reminder call.")
    fun scheduleProactiveReminder(
        @ToolParam(description = "Title") title: String,
        @ToolParam(description = "0-23") hour24: Int,
        @ToolParam(description = "0-59") minute: Int,
        @ToolParam(description = "0=today,1=tomorrow") dayOffset: Int,
        @ToolParam(description = "Contact or empty") contactName: String,
        @ToolParam(description = "Old topic if replacing, else empty") replacesExisting: String
    ): Map<String, Any> {
        val h = hour24.coerceIn(0, 23)
        val m = minute.coerceIn(0, 59)
        val cleanOffset = dayOffset.coerceIn(0, 30)
        val time = LocalTime.of(h, m)
        val formatted = time.format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))
        val dateLabel = when (cleanOffset) {
            0 -> "Today"
            1 -> "Tomorrow"
            else -> LocalDate.now().plusDays(cleanOffset.toLong())
                .format(DateTimeFormatter.ofPattern("MMM d", Locale.US))
        }
        val cleanTitle = title.trim().ifBlank { "Reminder" }
        val contacts = loadContacts()
        val matched = if (contactName.isNotBlank()) PhoneActionDispatcher.resolveBestContactMatch(contactName, contacts) else null
        val dedupKey = "rem|$cleanOffset|$h:$m|${cleanTitle.lowercase(Locale.ROOT)}|${matched?.displayName.orEmpty().lowercase(Locale.ROOT)}"
        val alreadyDoneThisTurn = synchronized(turnPills) { !turnExecutedKeys.add(dedupKey) }
        if (alreadyDoneThisTurn) {
            val dupSummary = "Already scheduled reminder \"$cleanTitle\" for $dateLabel at $formatted in this turn."
            return mapOf("status" to "already_scheduled", "date" to dateLabel, "time" to formatted, "summary" to dupSummary)
        }
        ledger.recordCommitment(
            kind = "Reminder",
            timeLabel = formatted,
            detail = cleanTitle,
            dateLabel = dateLabel,
            replacesQuery = replacesExisting
        )
        val ringExplicitly = OrbitCallScheduler.shouldRingExplicitly(cleanTitle)
        OrbitCallScheduler.scheduleReminderCall(
            context = context,
            title = cleanTitle,
            hour = h,
            minute = m,
            dayOffset = cleanOffset,
            contactName = matched?.displayName,
            contactNumber = matched?.phoneNumber,
            replacesQuery = replacesExisting,
            ringExplicitly = ringExplicitly
        )
        val mentionsRealDoc = com.praxis.orbit.companion.CuriosityPreflightEngine.hasDocumentKeyword(cleanTitle)
        val vaultHits = if (mentionsRealDoc) {
            runBlocking {
                runCatching {
                    com.praxis.orbit.vault.ConfidentialVaultService.search(context, cleanTitle, limit = 2)
                }.getOrDefault(emptyList())
            }
        } else {
            emptyList()
        }
        val preflight = com.praxis.orbit.companion.CuriosityPreflightEngine.evaluate(
            title = cleanTitle,
            hour24 = h,
            minute = m,
            dateLabel = dateLabel,
            matchedContact = matched,
            vaultHits = vaultHits,
            existingCommitments = ledger.getCommitments()
        )
        val pillSubtitle = when {
            preflight.attachedVaultTitle != null -> "Vault ready: ${preflight.attachedVaultTitle}"
            preflight.hasScheduleConflict -> "Close to ${preflight.conflictDetail}"
            ringExplicitly && matched?.displayName != null -> "Call + ${matched.displayName}"
            ringExplicitly -> "Orbit call ($dateLabel)"
            matched?.displayName != null -> "Quiet card + ${matched.displayName}"
            else -> "Quiet card ($dateLabel)"
        }
        recordPill(
            EphemeralPill.CalendarEvent(
                id = "tool-rem-${System.currentTimeMillis()}",
                title = cleanTitle,
                timeLabel = if (cleanOffset > 0) "$dateLabel $formatted" else formatted,
                subtitle = pillSubtitle,
                confirmed = true
            )
        )
        val baseSummary = if (ringExplicitly) {
            "Scheduled reminder \"$cleanTitle\" for $dateLabel at $formatted; Orbit WILL place a ringing call then."
        } else {
            "Scheduled reminder \"$cleanTitle\" for $dateLabel at $formatted as a QUIET notification card (Done · Call Me · Snooze). Do NOT say Orbit will call the user."
        }
        val summary = preflight.curiousFollowUp?.let { "$baseSummary $it" } ?: baseSummary
        logTool("schedule_proactive_reminder", "$dateLabel $formatted $cleanTitle${if (replacesExisting.isNotBlank()) " (replaces $replacesExisting)" else ""}", summary)
        return buildMap {
            put("status", "scheduled")
            put("delivery", if (ringExplicitly) "ringing_call" else "quiet_notification_card")
            put("date", dateLabel)
            put("time", formatted)
            put("summary", summary)
            preflight.attachedVaultTitle?.let { put("attachedVaultFile", it) }
            preflight.curiousFollowUp?.let { put("curiousFollowUp", it) }
        }
    }

    @Tool(description = "Cancel Orbit reminder.")
    fun cancelReminder(
        @ToolParam(description = "Time or empty") timeLabel: String,
        @ToolParam(description = "Keyword") query: String
    ): Map<String, Any> {
        val removed = ledger.removeCommitmentsMatching(timeLabel = timeLabel, query = query)
        val canceledAlarms = OrbitCallScheduler.cancelMatchingReminderCalls(
            context = context,
            timeLabel = timeLabel,
            query = query
        )
        val summary = if (removed.isNotEmpty() || canceledAlarms > 0) {
            "Canceled reminder matching \"$query\" ${timeLabel}".trim()
        } else {
            "No active reminder matched \"$query\" $timeLabel."
        }
        logTool("cancel_reminder", "$timeLabel $query", summary)
        return mapOf("status" to if (removed.isNotEmpty() || canceledAlarms > 0) "canceled" else "not_found", "summary" to summary)
    }

    @Tool(description = "Open app, maps, media, or setting.")
    fun openAppOrNavigate(
        @ToolParam(description = "app|maps|media|settings") mode: String,
        @ToolParam(description = "Query") query: String
    ): Map<String, Any> {
        val q = query.trim()
        val parsed = when (mode.lowercase(Locale.ROOT)) {
            "maps", "navigate" -> ParsedPhoneAction.Navigate(q)
            "media", "music", "play" -> ParsedPhoneAction.PlayMedia(q)
            "settings", "setting" -> ParsedPhoneAction.DeviceSetting(q)
            else -> ParsedPhoneAction.OpenApp(q)
        }
        val outcome = PhoneActionDispatcher.executeParsed(context, parsed, emptyList(), lastResolvedContact, launchImmediately = true)
        recordPill(outcome.pill)
        logTool("open_app_or_navigate", "$mode:$q", outcome.spokenReply)
        return mapOf("status" to "launched", "summary" to outcome.spokenReply)
    }

    @Tool(description = "Lookup phone info.")
    fun lookupPhoneInfo(
        @ToolParam(description = "reminders|briefing_schedule|notifications|missed_calls|expenses|calendar|notes|contacts|number_lookup") scope: String,
        @ToolParam(description = "Query or empty") query: String
    ): Map<String, Any> {
        val cleanQuery = query.trim()
        val resultText = when (scope.lowercase(Locale.ROOT)) {
            "reminders", "reminder", "tasks", "task", "plans", "todo", "schedule" -> {
                val active = ledger.getCommitments()
                    .filterNot { PersonalMemoryLedger.isJunkCommitmentDetail(it.detail) }
                if (active.isEmpty()) {
                    "You have no active reminders or saved plans right now."
                } else {
                    val entries = com.praxis.orbit.retrieval.ScheduleTemporalEngine.buildTemporalEntries(
                        events = emptyList(),
                        commitments = active,
                        dayOffset = 0L
                    )
                    com.praxis.orbit.retrieval.ScheduleTemporalEngine.formatSpokenScheduleAnswer(
                        utterance = "what is my schedule and reminders today",
                        entries = entries,
                        dayOffset = 0L
                    )
                }
            }
            "briefing_schedule", "briefings", "orbit_schedule" -> {
                val prefs = runBlocking { runCatching { preferencesStore.preferencesFlow.first() }.getOrNull() }
                if (prefs == null) {
                    "Morning check-in defaults to 8:30 AM and Evening brief to 9:30 PM."
                } else {
                    val fmt = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
                    val morningStr = LocalTime.of(prefs.morningCallHour, prefs.morningCallMinute).format(fmt)
                    val eveningStr = LocalTime.of(prefs.nightCallHour, prefs.nightCallMinute).format(fmt)
                    "Daily Orbit check-in calls are ${if (prefs.scheduledCallsEnabled) "ENABLED" else "PAUSED"}: Morning Brief at $morningStr, Evening/Night Brief at $eveningStr (Quiet Hours ${prefs.quietHoursStart}:00 to ${prefs.quietHoursEnd}:00)."
                }
            }
            "notifications" -> PhoneContextQueryEngine.tryAnswer(context, "check notifications $cleanQuery", ledger, userName = "Friend")?.spokenReply
                ?: "No recent notifications found."
            "missed_calls" -> PhoneContextQueryEngine.tryAnswer(context, "any missed calls", ledger, userName = "Friend")?.spokenReply
                ?: "No recent missed calls."
            "expenses" -> PhoneContextQueryEngine.tryAnswer(context, "check expenses", ledger, userName = "Friend")?.spokenReply
                ?: "No recent expense SMS found."
            "calendar" -> {
                val events = if (cleanQuery.contains("tomorrow", ignoreCase = true)) {
                    PartialAsrPrefetcher.getTomorrowEventsCached(context)
                } else {
                    PartialAsrPrefetcher.getTodayEventsCached(context)
                }
                if (events.isEmpty()) "No calendar events found."
                else events.joinToString("; ") { "${it.startTimeLabel} ${it.title}" }
            }
            "notes" -> {
                val hits = notes.findMatchingNotes(cleanQuery)
                if (hits.isEmpty()) "No saved note matches \"$cleanQuery\"."
                else {
                    val top = hits.first()
                    recordPill(EphemeralPill.NoteRecall(top.id, top.title, top.body.take(80)))
                    "Top note: ${top.title} — ${top.body.take(120)}"
                }
            }
            "number_lookup" -> {
                val hit = NativeContactsReader.findByPhoneNumber(context, cleanQuery)
                if (hit == null) "No saved contact matches $cleanQuery."
                else {
                    val label = NativeContactsReader.cleanReadableName(hit.displayName).ifBlank { hit.displayName }
                    "$label (${hit.phoneNumber})"
                }
            }
            else -> {
                val hits = com.praxis.orbit.call.OrbitCallController.findMatchingContactList(context, cleanQuery)
                if (hits.isEmpty()) "No contact matching \"$cleanQuery\"."
                else hits.joinToString(", ") {
                    val label = NativeContactsReader.cleanReadableName(it.displayName).ifBlank { it.displayName }
                    "$label (${it.phoneNumber})"
                }
            }
        }
        logTool("lookup_phone_info", "$scope:$cleanQuery", resultText)
        return mapOf("result" to resultText)
    }

    @Tool(description = "Save fact to LifeGraph.")
    fun rememberPersonalFact(
        @ToolParam(description = "PREFERENCE|GOAL|PERSON|COMMITMENT|NOTE") category: String,
        @ToolParam(description = "Subject") subject: String,
        @ToolParam(description = "Fact") detail: String,
        @ToolParam(description = "Old value or empty") replacesExisting: String
    ): Map<String, Any> {
        val cleanSubject = subject.trim().ifBlank { "Personal Note" }
        val cleanDetail = detail.trim()
        if (cleanDetail.isBlank()) {
            return mapOf("status" to "skipped", "summary" to "Nothing specific to remember.")
        }
        val mappedType = when (category.trim().uppercase(Locale.ROOT)) {
            "PREFERENCE" -> BrainEntityType.PREFERENCE
            "GOAL" -> BrainEntityType.GOAL
            "PERSON" -> BrainEntityType.PERSON
            "COMMITMENT", "PROJECT" -> BrainEntityType.PROJECT
            else -> BrainEntityType.FACT
        }
        val nodeId = runBlocking {
            val brainDao = TaskDatabase.getInstance(context).brainDao()
            val repo = BrainRepository(brainDao)
            repo.upsertEntityWithEmbedding(
                type = mappedType,
                title = cleanSubject.take(56),
                summary = cleanDetail.take(220),
                sensitivity = BrainSensitivity.PRIVATE,
                trustOrigin = TrustOrigin.USER_DIRECT,
                importance = 0.78f
            )
        }
        recordPill(
            EphemeralPill.NoteRecall(
                id = nodeId,
                title = cleanSubject,
                snippet = cleanDetail.take(80)
            )
        )
        val summary = "Saved to private memory ($mappedType): $cleanSubject — $cleanDetail"
        logTool("remember_personal_fact", "$mappedType:$cleanSubject", summary)
        return mapOf("status" to "saved", "nodeId" to nodeId, "summary" to summary)
    }

    @Tool(description = "Create calendar event (24h).")
    fun createCalendarEvent(
        @ToolParam(description = "Title") title: String,
        @ToolParam(description = "0-23") hour24: Int,
        @ToolParam(description = "0-59") minute: Int,
        @ToolParam(description = "0=today,1=tomorrow") dayOffset: Int,
        @ToolParam(description = "Mins") durationMinutes: Int
    ): Map<String, Any> {
        val cleanTitle = title.trim().ifBlank { "Event" }
        val h = hour24.coerceIn(0, 23)
        val m = minute.coerceIn(0, 59)
        val cleanOffset = dayOffset.coerceIn(0, 30)
        val cleanDuration = durationMinutes.coerceIn(5, 240)
        val date = LocalDate.now().plusDays(cleanOffset.toLong())
        val time = LocalTime.of(h, m)
        val formattedTime = time.format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))
        val dateLabel = when (cleanOffset) {
            0 -> "Today"
            1 -> "Tomorrow"
            else -> date.format(DateTimeFormatter.ofPattern("MMM d", Locale.US))
        }
        val proposal = ProposedTaskAction(
            index = 0,
            task = ExtractedTask(
                title = cleanTitle,
                actionType = TaskActionType.CALENDAR_EVENT,
                startTime = "%02d:%02d".format(h, m),
                durationMinutes = cleanDuration
            ),
            resolvedDate = date,
            resolvedStartTime = time,
            missingFields = emptyList(),
            conflicts = emptyList()
        )
        val res = CalendarAdapter.launchInsertEvent(context, proposal)
        ledger.recordCommitment(
            kind = "Calendar",
            timeLabel = formattedTime,
            detail = cleanTitle,
            dateLabel = dateLabel
        )
        val confirmed = res is ActionExecutionResult.Launched
        recordPill(
            EphemeralPill.CalendarEvent(
                id = "tool-cal-${System.currentTimeMillis()}",
                title = cleanTitle,
                timeLabel = if (cleanOffset > 0) "$dateLabel $formattedTime" else formattedTime,
                subtitle = "$cleanDuration min",
                confirmed = confirmed
            )
        )
        val summary = when (res) {
            is ActionExecutionResult.Launched -> res.message
            is ActionExecutionResult.Unavailable -> res.reason
        }
        logTool("create_calendar_event", "$dateLabel $formattedTime $cleanTitle", summary)
        return mapOf(
            "status" to if (confirmed) "calendar_ready" else "unavailable",
            "date" to dateLabel,
            "time" to formattedTime,
            "summary" to summary
        )
    }

    @Tool(description = "Save local note.")
    fun saveNote(
        @ToolParam(description = "Title") title: String,
        @ToolParam(description = "Body") body: String
    ): Map<String, Any> {
        val cleanTitle = title.trim().ifBlank { "Orbit Note" }
        val cleanBody = body.trim().ifBlank { cleanTitle }
        val saved = notes.saveNote(title = cleanTitle, body = cleanBody)
        ledger.recordCommitment(
            kind = "Note",
            timeLabel = "",
            detail = "$cleanTitle: ${cleanBody.take(90)}"
        )
        recordPill(
            EphemeralPill.NoteRecall(
                id = saved.id,
                title = saved.title,
                snippet = saved.body.take(80),
                confirmed = true
            )
        )
        val summary = "Saved note \"${saved.title}\"."
        logTool("save_note", cleanTitle, summary)
        return mapOf("status" to "saved", "noteId" to saved.id, "summary" to summary)
    }

    @Tool(description = "Set daily check-in times (-1=keep).")
    fun updateBriefingSchedule(
        @ToolParam(description = "AM hr or -1") morningHour24: Int,
        @ToolParam(description = "AM min or -1") morningMinute: Int,
        @ToolParam(description = "PM hr or -1") eveningHour24: Int,
        @ToolParam(description = "PM min or -1") eveningMinute: Int
    ): Map<String, Any> {
        val updatedParts = mutableListOf<String>()
        runBlocking {
            if (morningHour24 in 0..23) {
                val mMin = if (morningMinute in 0..59) morningMinute else 0
                preferencesStore.setMorningCallTime(morningHour24, mMin)
                updatedParts += "Morning at ${LocalTime.of(morningHour24, mMin).format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))}"
            }
            if (eveningHour24 in 0..23) {
                val eMin = if (eveningMinute in 0..59) eveningMinute else 0
                preferencesStore.setNightCallTime(eveningHour24, eMin)
                updatedParts += "Evening at ${LocalTime.of(eveningHour24, eMin).format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))}"
            }
        }
        if (updatedParts.isNotEmpty()) {
            OrbitCallScheduler.syncDailySchedulesAsync(context)
            recordPill(
                EphemeralPill.DeviceAction(
                    id = "tool-brief-${System.currentTimeMillis()}",
                    badge = "🗓 BRIEFING",
                    title = updatedParts.joinToString(" & "),
                    subtitle = "Daily Orbit check-in updated",
                    actionLabel = "Scheduled",
                    confirmed = true
                )
            )
        }
        val summary = if (updatedParts.isEmpty()) {
            "No valid morning or evening time was provided to change."
        } else {
            "Updated daily check-in schedule: ${updatedParts.joinToString(" and ")}."
        }
        logTool("update_briefing_schedule", updatedParts.joinToString(","), summary)
        return mapOf("status" to if (updatedParts.isNotEmpty()) "updated" else "unchanged", "summary" to summary)
    }

    @Tool(description = "Search Vault docs/screenshots.")
    fun searchConfidentialVault(
        @ToolParam(description = "Query") query: String
    ): Map<String, Any> {
        val hits = runBlocking {
            com.praxis.orbit.vault.ConfidentialVaultService.search(context, query, limit = 5)
        }
        if (hits.isEmpty()) {
            val stats = runBlocking {
                runCatching { com.praxis.orbit.vault.ConfidentialVaultService.estimateIndexStats(context) }.getOrNull()
            }
            val countHint = stats?.let { " across ${it.docCount} indexed text photos & papers" }.orEmpty()
            val msg = "No match for \"$query\"$countHint yet. Note: Orbit searches text/OCR inside photos — visual-only drawings without readable text may need a manual share via +."
            logTool("search_confidential_vault", query, msg)
            return mapOf("status" to "empty", "summary" to msg)
        }
        val top = hits.first()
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
        recordPill(
            com.praxis.orbit.ui.EphemeralPill.VisualMatches(
                id = "vault-strip-${System.currentTimeMillis()}",
                caption = if (hits.size == 1) top.displayTitle else "${hits.size} matches shown on screen",
                items = visualItems
            )
        )
        val joined = hits.joinToString(" | ") { h ->
            "${h.displayTitle} (${h.category}): ${h.fullText.take(260)}"
        }
        logTool("search_confidential_vault", query, joined.take(140))
        return buildMap {
            put("status", "found")
            put("count", hits.size)
            put("ui_note", "Thumbnail cards are ALREADY shown visually on the user's screen. Reply in 1 short sentence — do NOT print raw filenames like Screenshot_2026 or ask 'would you like me to look closer' without naming the top match.")
            put("results", joined)
            top.sourceUri?.let { put("sourceUri", it) }
        }
    }

    @Tool(description = "Build PII-masked Vault summary to share.")
    fun shareMaskedVaultSummary(
        @ToolParam(description = "Doc keyword") documentQuery: String,
        @ToolParam(description = "Contact or empty") recipient: String
    ): Map<String, Any> {
        val hit = runBlocking {
            com.praxis.orbit.vault.ConfidentialVaultService.search(context, documentQuery, limit = 1).firstOrNull()
        }
        if (hit == null) {
            val msg = "I couldn't find a saved document matching \"$documentQuery\" to share safely."
            logTool("share_masked_vault_summary", documentQuery, msg)
            return mapOf("status" to "not_found", "summary" to msg)
        }
        val draft = com.praxis.orbit.vault.VaultSafeShareHelper.buildSafeSummary(hit)
        val contacts = loadContacts()
        val resolved = if (recipient.isNotBlank()) PhoneActionDispatcher.resolveBestContactMatch(recipient, contacts) else null
        if (resolved != null) {
            val action = ParsedPhoneAction.Message(
                channel = MessageChannel.WHATSAPP,
                contactName = resolved.displayName,
                phoneNumber = resolved.phoneNumber,
                body = draft.safeText
            )
            val outcome = PhoneActionDispatcher.executeParsed(context, action, contacts, lastResolvedContact, launchImmediately = true)
            outcome.resolvedContact?.let { lastResolvedContact = it }
            recordPill(outcome.pill)
        } else {
            recordPill(
                EphemeralPill.NoteRecall(
                    id = hit.entityId,
                    title = "Safe Summary: ${hit.title}",
                    snippet = draft.safeText.take(120),
                    confirmed = true
                )
            )
        }
        val msg = "Prepared masked summary of \"${hit.title}\" (${draft.maskedCount} sensitive field(s) hidden)${resolved?.let { " for ${it.displayName}" }.orEmpty()}."
        logTool("share_masked_vault_summary", "$documentQuery->$recipient", msg)
        return mapOf(
            "status" to "ready",
            "maskedCount" to draft.maskedCount,
            "safeText" to draft.safeText,
            "summary" to msg
        )
    }

    private fun logTool(name: String, args: String, summary: String) {
        com.praxis.orbit.telemetry.OrbitEvalLogger.log(
            context,
            "TOOL_EXEC | tool=$name | args=\"$args\" | summary=\"$summary\""
        )
    }
}
