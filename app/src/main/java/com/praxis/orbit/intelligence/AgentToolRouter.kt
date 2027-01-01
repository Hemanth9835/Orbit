package com.praxis.orbit.intelligence

import com.praxis.orbit.agents.FinanceCAAgent

enum class SpecialistRoute {
    FINANCE_LOG,
    FINANCE_SUMMARY,
    PEOPLE_BIRTHDAYS,
    PEOPLE_CATCHUP,
    PEOPLE_LOG_GIFT,
    PEOPLE_SAVE_FACT,
    PEOPLE_RECALL,
    LEGAL_SAVE,
    LEGAL_DEADLINES,
    STUDY_PLAN,
    PHONE_FIND_PHOTO,
    PHONE_FIND_VIDEO,
    PHONE_FIND_FILE,
    PHONE_FIND_CONTACT,
    MAPS_NAVIGATION,
    DEVICE_SETTINGS,
    LAUNCH_APP,
    PLAY_MEDIA,
    PHONE_DIAL_CONTACT,
    EMAIL_COMPOSE,
    SCHEDULE_ACTION,
    GROUNDED_CONVERSATION
}

/**
 * Intent-priority specialist router + compound clause splitter.
 * Ensures explicit actions (alarms, reminders, meetings, study plans, people, finance, legal saves)
 * route deterministically without keyword collisions.
 */
object AgentToolRouter {

    private val clauseSplitRegex = Regex("""\s+(?:and\s+then|then|and)\s+|;\s*""", RegexOption.IGNORE_CASE)

    fun splitCompoundClauses(userInput: String): List<String> {
        val trimmed = userInput.trim()
        if (trimmed.isBlank()) return emptyList()
        val parts = trimmed.split(clauseSplitRegex).map { it.trim() }.filter { it.isNotBlank() }
        if (parts.size <= 1) return listOf(trimmed)

        val startsWithRemindTo = parts.first().lowercase().let {
            it.startsWith("remind me to ") || it.startsWith("please remind me to ")
        }
        val actionHeadRegex = Regex(
            """^(set |wake |remind |meet |schedule |book |add |paid |spent |owe |call |find |show |open |navigate |take me |play |email |what |who |when )""",
            RegexOption.IGNORE_CASE
        )
        val distinctHeads = parts.withIndex().count { (idx, part) ->
            // Do not treat "call mom" inside "Remind me to buy milk and call mom" as an auto-dial split
            if (startsWithRemindTo && idx > 0 && part.lowercase().startsWith("call ")) {
                false
            } else {
                actionHeadRegex.containsMatchIn(part)
            }
        }
        return if (distinctHeads >= 2) parts else listOf(trimmed)
    }

    fun route(userInput: String): SpecialistRoute {
        val lower = userInput.trim().lowercase()
        if (lower.isBlank()) return SpecialistRoute.GROUNDED_CONVERSATION

        val isQuestion = lower.endsWith("?") || Regex(
            """^(?:what|what's|whats|who|who's|when|where|why|how|did|do|does|is|are|can\s+you\s+explain)\b"""
        ).containsMatchIn(lower)

        // 1. Study Plan Intent (check before general "study" / schedule)
        if (lower.contains("study plan") || lower.contains("exam prep") ||
            Regex("""prepare for .* exam""", RegexOption.IGNORE_CASE).containsMatchIn(lower)
        ) {
            return SpecialistRoute.STUDY_PLAN
        }

        // 2. Finance & CA (check BEFORE alarm/schedule so "Paid 500 for an alarm clock" logs finance)
        if ((lower.contains("how much") || lower.contains("total") || lower.contains("pending")) &&
            (lower.contains("spend") || lower.contains("spent") || lower.contains("expense") || lower.contains("bill") || lower.contains("ca "))
        ) {
            return SpecialistRoute.FINANCE_SUMMARY
        }
        if (!isQuestion &&
            (lower.contains("paid") || lower.contains("spent") || lower.contains("expense") || lower.contains("owe")) &&
            FinanceCAAgent.hasAmountCue(userInput)
        ) {
            return SpecialistRoute.FINANCE_LOG
        }

        // 3. Explicit Action / Scheduling Intents (guarded against questions & noun collisions like "read a book")
        val hasTimeOrDate = ChronosTemporalParser.extract24HourTime(userInput) != null ||
            ChronosTemporalParser.extractDateText(userInput) != null
        val explicitScheduleSignals = listOf(
            "set alarm", "set an alarm", "create an alarm", "create alarm", "wake me",
            "remind me", "set reminder", "set a reminder", "schedule ", "add to calendar",
            "create event", "set a calendar", "meeting", "appointment", "meet ",
            "keep an alarm", "put an alarm", "make an alarm", "alarm at", "alarm for"
        )
        val hasImperativeBook = Regex("""\bbook\s+(?:a|an|the|my)?\s*(?:meeting|appointment|flight|train|cab|table|ticket|dentist|doctor|slot)\b""")
            .containsMatchIn(lower)
        val isAlarmDiagnosticQuestion = lower.startsWith("why ") || lower.startsWith("did ") || lower.startsWith("how ") || lower.startsWith("when ") || lower.startsWith("is ")
        val hasStandaloneAlarmCommand = Regex("""\balarm\b""").containsMatchIn(lower) && !isAlarmDiagnosticQuestion && !lower.contains("alarm clock") && !lower.contains("didn't ring")
        val hasReminderCommand = Regex("""\bremind(?:er)?\b""").containsMatchIn(lower) && !isAlarmDiagnosticQuestion
        val hasScheduleCommand = Regex("""\bschedule\b""").containsMatchIn(lower) && !isAlarmDiagnosticQuestion
        if (explicitScheduleSignals.any { lower.contains(it) } || hasImperativeBook || hasStandaloneAlarmCommand || hasReminderCommand || hasScheduleCommand) {
            return SpecialistRoute.SCHEDULE_ACTION
        }
        if (lower.startsWith("call ") && hasTimeOrDate) {
            return SpecialistRoute.SCHEDULE_ACTION
        }

        // 4. People, Birthdays, Gifts & Recall
        if (lower.contains("what do i remember about ")) {
            return SpecialistRoute.PEOPLE_RECALL
        }
        if (lower.startsWith("tell me about ") &&
            Regex("""^tell\s+me\s+about\s+(?:my\s+)?[A-Z][a-z]+""").containsMatchIn(userInput.trim())
        ) {
            return SpecialistRoute.PEOPLE_RECALL
        }
        // Questions asking about someone's birthday -> PEOPLE_RECALL / PEOPLE_BIRTHDAYS (NEVER PEOPLE_SAVE_FACT!)
        if (isQuestion && lower.contains("birthday")) {
            return if (lower.contains("'s birthday") || lower.contains("birthday of")) {
                SpecialistRoute.PEOPLE_RECALL
            } else {
                SpecialistRoute.PEOPLE_BIRTHDAYS
            }
        }
        if (!isQuestion && (
                lower.contains("birthday is") || lower.contains("'s birthday") || lower.contains("turns ") ||
                    (lower.startsWith("remember that ") && Regex("""\b[A-Z][a-z]+\b""").containsMatchIn(userInput))
                )
        ) {
            return SpecialistRoute.PEOPLE_SAVE_FACT
        }
        if (lower.contains("birthday")) return SpecialistRoute.PEOPLE_BIRTHDAYS
        if (lower.contains("catch up") || lower.contains("6 months") || lower.contains("neglected") || lower.contains("not met")) {
            return SpecialistRoute.PEOPLE_CATCHUP
        }
        if (!isQuestion && lower.contains("gift") && (lower.contains("gave") || lower.contains("bought") || lower.contains("for "))) {
            return SpecialistRoute.PEOPLE_LOG_GIFT
        }

        // 5. Explicit Phone/External Handoffs BEFORE general keyword checks (so "Draft email lease renewal" -> EMAIL_COMPOSE)
        if (!isQuestion && (lower.startsWith("email ") || lower.startsWith("send email") || lower.startsWith("draft email"))) {
            return SpecialistRoute.EMAIL_COMPOSE
        }
        if (!isQuestion && (lower.startsWith("navigate to ") || lower.startsWith("take me to ") || lower.startsWith("directions to "))) {
            return SpecialistRoute.MAPS_NAVIGATION
        }
        if (!isQuestion && lower.startsWith("call ")) {
            return SpecialistRoute.PHONE_DIAL_CONTACT
        }
        if (!isQuestion && lower.startsWith("play ")) {
            return SpecialistRoute.PLAY_MEDIA
        }

        // 6. Legal & Compliance (Save vs Read Deadlines — never hijack general definition Qs like "What is an NDA?")
        val hasSaveCue = listOf("save ", "add ", "track ", "record ").any { lower.startsWith(it) || lower.contains(" $it") }
        val hasLegalKeyword = listOf("legal", "contract", "compliance", "lease", "nda", "tax notice", "advocate").any { lower.contains(it) }
        val isDefinitionQuestion = Regex("""^what\s+(?:is|are)\s+(?:a|an)\s+""").containsMatchIn(lower)
        if (!isQuestion && hasSaveCue && hasLegalKeyword) {
            return SpecialistRoute.LEGAL_SAVE
        }
        if (hasLegalKeyword && !isDefinitionQuestion) {
            return SpecialistRoute.LEGAL_DEADLINES
        }

        // 7. Category B Personal Phone Retrieval (Photos, Videos, Files, Contacts)
        val hasFindCue = lower.contains("find") || lower.contains("show") || lower.contains("open") || lower.contains("search")
        if (hasFindCue && (lower.contains("photo") || lower.contains("pic") || lower.contains("image"))) {
            return SpecialistRoute.PHONE_FIND_PHOTO
        }
        if (hasFindCue && lower.contains("video")) {
            return SpecialistRoute.PHONE_FIND_VIDEO
        }
        if (hasFindCue && (lower.contains("file") || lower.contains("pdf") || lower.contains("document"))) {
            return SpecialistRoute.PHONE_FIND_FILE
        }
        if ((hasFindCue || lower.contains("number")) && lower.contains("contact")) {
            return SpecialistRoute.PHONE_FIND_CONTACT
        }

        // 8. Device Settings & Installed App Launcher (never hijack "How do I fix wifi?" questions!)
        if (!isQuestion && (lower.contains("settings") || lower.contains("wi-fi") || lower.contains("wifi") || lower.contains("bluetooth"))) {
            return SpecialistRoute.DEVICE_SETTINGS
        }
        if (!isQuestion && lower.startsWith("open ") && !lower.contains("file") && !lower.contains("photo") && !lower.contains("video")) {
            return SpecialistRoute.LAUNCH_APP
        }

        // 9. Explicit task / plan / study imperatives vs Grounded Conversation
        val taskVerbs = listOf("todo", "to-do", "task ", "practise", "practice", "revise ", "study ")
        val hasDurationCue = Regex("""\bfor\s+\d+\s*(?:min|minute|minutes|hr|hour|hours)\b""").containsMatchIn(lower)
        if (!isQuestion && (hasDurationCue || taskVerbs.any { lower.contains(it) })) {
            return SpecialistRoute.SCHEDULE_ACTION
        }

        return SpecialistRoute.GROUNDED_CONVERSATION
    }
}
