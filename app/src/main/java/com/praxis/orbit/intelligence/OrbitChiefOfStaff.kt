package com.praxis.orbit.intelligence

import android.content.Context
import com.praxis.orbit.agents.LegalAgent
import com.praxis.orbit.agents.PeopleAgent
import com.praxis.orbit.companion.DecisionSimulatorEngine
import com.praxis.orbit.companion.LifeDossierBuilder
import com.praxis.orbit.data.brain.BrainDao
import com.praxis.orbit.execution.ActionExecutionResult
import com.praxis.orbit.execution.ExternalAppHandoff
import com.praxis.orbit.ingestion.UserPersonaSynthesizer
import com.praxis.orbit.memory.LifeGraphRetriever
import com.praxis.orbit.models.ExtractedTask
import com.praxis.orbit.models.TaskIntent
import com.praxis.orbit.models.TaskResponse
import com.praxis.orbit.orchestrator.ActionOrchestrator
import com.praxis.orbit.orchestrator.ProposedTaskAction
import com.praxis.orbit.personalization.PersonalizationAliasStore
import com.praxis.orbit.productivity.StudyPlanRequest
import com.praxis.orbit.productivity.StudyPlannerAgent
import com.praxis.orbit.retrieval.PhoneContactFinder
import com.praxis.orbit.retrieval.PhoneMediaFinder
import com.praxis.orbit.retrieval.PhoneMediaKind
import com.praxis.orbit.voice.VoiceResponseFormatter
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class ChiefOfStaffTurnMode {
    ACTION,
    CONVERSATION
}

sealed interface ChiefOfStaffResult {
    data class ActionProposals(
        val response: TaskResponse,
        val proposals: List<ProposedTaskAction>,
        val spokenSummary: String
    ) : ChiefOfStaffResult

    data class ConversationReply(
        val reply: String,
        val matchedMemoriesCount: Int
    ) : ChiefOfStaffResult
}

/**
 * Brain v9 Chief-of-Staff Coordinator:
 * Powered by a single unified `BrainDao` (9 connected tables) — handles compound commands,
 * People & Document specialists, Decision Simulator, Spreading-Activation Life Dossier,
 * Qwen3 / SpinQuant tool calling, and Faithfulness Gate.
 */
class OrbitChiefOfStaff(
    private val actionOrchestrator: ActionOrchestrator,
    private val brainDao: BrainDao? = null,
    private val appContext: Context? = null,
    private val dialogueFrameManager: DialogueFrameManager? = null,
    private val userName: String = "Friend"
) {

    private val mmDdFormatter = DateTimeFormatter.ofPattern("MM-dd", Locale.ROOT)

    fun classifyTurn(userInput: String): ChiefOfStaffTurnMode {
        val clauses = AgentToolRouter.splitCompoundClauses(userInput)
        return if (clauses.any {
                val route = AgentToolRouter.route(it)
                route == SpecialistRoute.SCHEDULE_ACTION || route == SpecialistRoute.STUDY_PLAN
            }
        ) {
            ChiefOfStaffTurnMode.ACTION
        } else {
            ChiefOfStaffTurnMode.CONVERSATION
        }
    }

    suspend fun handleTurn(
        rawUserInput: String,
        resolvedInputForAction: String,
        slmEngine: SLMEngine,
        conversationHistory: String = "",
        sessionId: String = "default-session"
    ): ChiefOfStaffResult {
        val cleanedRaw = rawUserInput.replace(Regex("""^(?:hey|hi|hello|okay|ok)?\s*orbit[,\s]*""", RegexOption.IGNORE_CASE), "").ifBlank { rawUserInput }
        val cleanedAction = resolvedInputForAction.replace(Regex("""^(?:hey|hi|hello|okay|ok)?\s*orbit[,\s]*""", RegexOption.IGNORE_CASE), "").ifBlank { resolvedInputForAction }

        val aliasResolvedRaw = PersonalizationAliasStore.resolveAliases(cleanedRaw, brainDao)
        val aliasResolvedAction = PersonalizationAliasStore.resolveAliases(cleanedAction, brainDao)

        // Stateful Dialogue Frame slot-patching for follow-ups ("make it 7 pm", "actually tomorrow")
        dialogueFrameManager?.tryPatchFollowUp(sessionId, aliasResolvedRaw)?.let { patchedResponse ->
            val proposals = actionOrchestrator.prepareProposals(patchedResponse)
            val summary = VoiceResponseFormatter.formatSpokenSummary(patchedResponse)
            return ChiefOfStaffResult.ActionProposals(
                response = patchedResponse,
                proposals = proposals,
                spokenSummary = summary
            )
        }

        val clauses = AgentToolRouter.splitCompoundClauses(aliasResolvedRaw)
        if (clauses.size <= 1) {
            return handleSingleClause(aliasResolvedRaw, aliasResolvedAction, slmEngine, conversationHistory, sessionId)
        }

        val combinedTasks = mutableListOf<ExtractedTask>()
        val actionReplies = mutableListOf<String>()
        val convReplies = mutableListOf<String>()
        var totalMemories = 0

        for (clause in clauses) {
            when (val res = handleSingleClause(clause, clause, slmEngine, conversationHistory, sessionId)) {
                is ChiefOfStaffResult.ActionProposals -> {
                    combinedTasks += res.response.tasks
                    actionReplies += res.spokenSummary
                }
                is ChiefOfStaffResult.ConversationReply -> {
                    convReplies += res.reply
                    totalMemories += res.matchedMemoriesCount
                }
            }
        }

        return if (combinedTasks.isNotEmpty()) {
            val combinedResponse = TaskResponse(
                intent = if (combinedTasks.any { it.actionType.name == "CALENDAR_EVENT" }) {
                    TaskIntent.CREATE_PLAN
                } else {
                    TaskIntent.SET_REMINDER
                },
                tasks = combinedTasks,
                requiresApproval = true,
                rawInput = rawUserInput
            )
            val proposals = actionOrchestrator.prepareProposals(combinedResponse)
            ChiefOfStaffResult.ActionProposals(
                response = combinedResponse,
                proposals = proposals,
                spokenSummary = actionReplies.joinToString(" • ")
            )
        } else {
            ChiefOfStaffResult.ConversationReply(
                reply = convReplies.joinToString("\n"),
                matchedMemoriesCount = totalMemories
            )
        }
    }

    private suspend fun handleSingleClause(
        rawUserInput: String,
        resolvedInputForAction: String,
        slmEngine: SLMEngine,
        conversationHistory: String = "",
        sessionId: String = "default-session"
    ): ChiefOfStaffResult {
        val route = AgentToolRouter.route(rawUserInput)
        val dao = brainDao

        return when (route) {
            SpecialistRoute.FINANCE_LOG,
            SpecialistRoute.FINANCE_SUMMARY -> {
                ChiefOfStaffResult.ConversationReply(
                    reply = "Money & banking tracking is intentionally disabled in ORBIT Brain v9 so your private companion stays focused on your goals, relationships, and everyday life.",
                    matchedMemoriesCount = 0
                )
            }

            SpecialistRoute.PEOPLE_SAVE_FACT -> {
                val name = extractPersonName(rawUserInput)
                val dateText = DeterministicTaskParser.extractDateText(rawUserInput)
                val parsedDate = dateText?.let { DateTimeResolver.parseDate(it, LocalDate.now()) }
                val mmDd = parsedDate?.format(mmDdFormatter)
                if (dao != null) {
                    PeopleAgent(dao).savePersonDetails(
                        fullName = name,
                        birthdayMmDd = mmDd,
                        notes = rawUserInput
                    )
                    val extra = mmDd?.let { " with birthday $it" }.orEmpty()
                    ChiefOfStaffResult.ConversationReply(
                        reply = "Saved $name$extra to your People & Relationships graph.",
                        matchedMemoriesCount = 1
                    )
                } else {
                    ChiefOfStaffResult.ConversationReply("People brain is initializing.", 0)
                }
            }

            SpecialistRoute.PEOPLE_RECALL -> {
                val query = rawUserInput
                    .replace(Regex("""^(what do i remember about|tell me about)\s+""", RegexOption.IGNORE_CASE), "")
                    .trim()
                    .trimEnd('?')
                if (dao != null) {
                    val personSummary = PeopleAgent(dao).recallPerson(query)
                    if (personSummary != null) {
                        return ChiefOfStaffResult.ConversationReply(personSummary, matchedMemoriesCount = 1)
                    }
                    val lgHits = LifeGraphRetriever(dao).retrieve(query, limit = 3, includeSecrets = false).items
                    if (lgHits.isNotEmpty()) {
                        return ChiefOfStaffResult.ConversationReply(
                            reply = lgHits.joinToString("\n") { "• ${it.title}: ${it.content}" },
                            matchedMemoriesCount = lgHits.size
                        )
                    }
                }
                ChiefOfStaffResult.ConversationReply(
                    reply = "I don't have a saved record about $query yet.",
                    matchedMemoriesCount = 0
                )
            }

            SpecialistRoute.PEOPLE_BIRTHDAYS -> {
                if (dao != null) {
                    val birthdays = PeopleAgent(dao).getUpcomingBirthdays()
                    val reply = if (birthdays.isEmpty()) {
                        "No upcoming birthdays in the next 7 days."
                    } else {
                        "Upcoming birthdays: ${birthdays.joinToString { "${it.fullName} (${it.birthdayMmDd})" }}."
                    }
                    ChiefOfStaffResult.ConversationReply(reply, birthdays.size)
                } else {
                    ChiefOfStaffResult.ConversationReply("No people records found yet.", 0)
                }
            }

            SpecialistRoute.PEOPLE_CATCHUP -> {
                if (dao != null) {
                    val neglected = PeopleAgent(dao).getNeglectedContacts()
                    val reply = if (neglected.isEmpty()) {
                        "You're all caught up with your close contacts."
                    } else {
                        "Friends you haven't connected with recently: ${neglected.joinToString { it.fullName }}."
                    }
                    ChiefOfStaffResult.ConversationReply(reply, neglected.size)
                } else {
                    ChiefOfStaffResult.ConversationReply("No contact history found yet.", 0)
                }
            }

            SpecialistRoute.PEOPLE_LOG_GIFT -> {
                if (dao != null) {
                    val personName = extractPersonName(rawUserInput)
                    PeopleAgent(dao).recordInteractionOrGift(
                        personName = personName,
                        interactionType = "gift_given",
                        summary = rawUserInput
                    )
                    ChiefOfStaffResult.ConversationReply(
                        "Saved that gift note for $personName to your People & Relationships graph.",
                        1
                    )
                } else {
                    ChiefOfStaffResult.ConversationReply("Saved to your notes.", 0)
                }
            }

            SpecialistRoute.LEGAL_SAVE -> {
                if (dao != null) {
                    val title = extractLegalTitle(rawUserInput)
                    val docType = inferLegalDocType(rawUserInput)
                    val dateText = DeterministicTaskParser.extractDateText(rawUserInput)
                    val dueIso = dateText?.let { DateTimeResolver.parseDate(it, LocalDate.now())?.toString() }
                    LegalAgent(dao).recordObligation(
                        title = title,
                        docType = docType,
                        expiryOrDueDateIso = dueIso,
                        summary = rawUserInput
                    )
                    ChiefOfStaffResult.ConversationReply(
                        "Saved \"$title\" ($docType${dueIso?.let { ", due $it" }.orEmpty()}) to your Documents & Deadlines.",
                        1
                    )
                } else {
                    ChiefOfStaffResult.ConversationReply("Brain vault is initializing.", 0)
                }
            }

            SpecialistRoute.LEGAL_DEADLINES -> {
                if (dao != null) {
                    val items = LegalAgent(dao).getActiveObligations()
                    val reply = if (items.isEmpty()) {
                        "You have no active document deadlines tracked."
                    } else {
                        "Active document deadlines: ${items.joinToString { "${it.title} (due ${it.expiryOrDueDateIso ?: "TBD"})" }}."
                    }
                    ChiefOfStaffResult.ConversationReply(reply, items.size)
                } else {
                    ChiefOfStaffResult.ConversationReply("No document records found yet.", 0)
                }
            }

            SpecialistRoute.STUDY_PLAN -> {
                val dateText = DeterministicTaskParser.extractDateText(rawUserInput)
                val examDate = dateText?.let { DateTimeResolver.parseDate(it, LocalDate.now()) }
                    ?: LocalDate.now().plusDays(5)
                val subject = extractStudySubject(rawUserInput)
                val blocks = StudyPlannerAgent().generateStudyBlocks(
                    StudyPlanRequest(subject = subject, examDate = examDate, dailyMinutes = 60)
                )
                val response = TaskResponse(
                    intent = TaskIntent.CREATE_PLAN,
                    tasks = blocks,
                    requiresApproval = true,
                    rawInput = rawUserInput
                )
                val proposals = actionOrchestrator.prepareProposals(response)
                ChiefOfStaffResult.ActionProposals(
                    response = response,
                    proposals = proposals,
                    spokenSummary = "Prepared ${blocks.size} study block(s) for $subject before $examDate."
                )
            }

            SpecialistRoute.PHONE_FIND_PHOTO,
            SpecialistRoute.PHONE_FIND_VIDEO,
            SpecialistRoute.PHONE_FIND_FILE -> {
                val kind = when (route) {
                    SpecialistRoute.PHONE_FIND_PHOTO -> PhoneMediaKind.PHOTO
                    SpecialistRoute.PHONE_FIND_VIDEO -> PhoneMediaKind.VIDEO
                    else -> PhoneMediaKind.FILE
                }
                val hits = appContext?.let { PhoneMediaFinder.searchMedia(it, rawUserInput, kind, limit = 5) }.orEmpty()
                val reply = if (hits.isEmpty()) {
                    "No matching phone items found. Open Brain → Find Photos to grant permission or browse."
                } else {
                    "Found ${hits.size} item(s) on your phone (zero duplicates): ${hits.joinToString { it.displayName }}. Open Brain → Photos/Files to view."
                }
                ChiefOfStaffResult.ConversationReply(reply, hits.size)
            }

            SpecialistRoute.PHONE_FIND_CONTACT -> {
                val contacts = appContext?.let { PhoneContactFinder.searchContacts(it, rawUserInput, limit = 5) }.orEmpty()
                val reply = if (contacts.isEmpty()) {
                    "No matching contacts found. Open Brain → Find Contacts to grant permission."
                } else {
                    "Matching contacts: ${contacts.joinToString { "${it.displayName} (${it.phoneNumber})" }}."
                }
                ChiefOfStaffResult.ConversationReply(reply, contacts.size)
            }

            SpecialistRoute.PHONE_DIAL_CONTACT -> {
                val ctx = appContext ?: return ChiefOfStaffResult.ConversationReply("Dialer unavailable.", 0)
                val contacts = PhoneContactFinder.searchContacts(ctx, rawUserInput, limit = 1)
                val reply = if (contacts.isNotEmpty()) {
                    when (val res = ExternalAppHandoff.openDialer(ctx, contacts[0].phoneNumber)) {
                        is ActionExecutionResult.Launched -> "Opening Dialer for ${contacts[0].displayName} (${contacts[0].phoneNumber})."
                        is ActionExecutionResult.Unavailable -> res.reason
                    }
                } else {
                    "Couldn't find that contact. Check Contacts permission in Brain."
                }
                ChiefOfStaffResult.ConversationReply(reply, contacts.size)
            }

            SpecialistRoute.MAPS_NAVIGATION -> {
                val ctx = appContext ?: return ChiefOfStaffResult.ConversationReply("Navigation unavailable.", 0)
                val dest = rawUserInput.replace(Regex("""^(navigate to|take me to|directions to)\s+""", RegexOption.IGNORE_CASE), "")
                val msg = when (val res = ExternalAppHandoff.openNavigation(ctx, dest)) {
                    is ActionExecutionResult.Launched -> res.message
                    is ActionExecutionResult.Unavailable -> res.reason
                }
                ChiefOfStaffResult.ConversationReply(msg, 1)
            }

            SpecialistRoute.DEVICE_SETTINGS -> {
                val ctx = appContext ?: return ChiefOfStaffResult.ConversationReply("Settings unavailable.", 0)
                val msg = when (val res = ExternalAppHandoff.openDeviceSetting(ctx, rawUserInput)) {
                    is ActionExecutionResult.Launched -> res.message
                    is ActionExecutionResult.Unavailable -> res.reason
                }
                ChiefOfStaffResult.ConversationReply(msg, 1)
            }

            SpecialistRoute.LAUNCH_APP -> {
                val ctx = appContext ?: return ChiefOfStaffResult.ConversationReply("App launcher unavailable.", 0)
                val appName = rawUserInput.replace(Regex("""^open\s+""", RegexOption.IGNORE_CASE), "")
                val msg = when (val res = ExternalAppHandoff.launchInstalledAppByName(ctx, appName)) {
                    is ActionExecutionResult.Launched -> res.message
                    is ActionExecutionResult.Unavailable -> res.reason
                }
                ChiefOfStaffResult.ConversationReply(msg, 1)
            }

            SpecialistRoute.PLAY_MEDIA -> {
                val ctx = appContext ?: return ChiefOfStaffResult.ConversationReply("Media search unavailable.", 0)
                val query = rawUserInput.replace(Regex("""^play\s+""", RegexOption.IGNORE_CASE), "")
                val msg = when (val res = ExternalAppHandoff.openMediaSearch(ctx, query)) {
                    is ActionExecutionResult.Launched -> res.message
                    is ActionExecutionResult.Unavailable -> res.reason
                }
                ChiefOfStaffResult.ConversationReply(msg, 1)
            }

            SpecialistRoute.EMAIL_COMPOSE -> {
                val ctx = appContext ?: return ChiefOfStaffResult.ConversationReply("Email app unavailable.", 0)
                val subject = rawUserInput.replace(Regex("""^(send |draft )?email\s*""", RegexOption.IGNORE_CASE), "").trim()
                val msg = when (val res = ExternalAppHandoff.openEmailComposer(ctx, subject = subject)) {
                    is ActionExecutionResult.Launched -> res.message
                    is ActionExecutionResult.Unavailable -> res.reason
                }
                ChiefOfStaffResult.ConversationReply(msg, 1)
            }

            SpecialistRoute.SCHEDULE_ACTION -> {
                logPrivacyAudit(
                    detectedIntent = "SCHEDULE_ACTION",
                    memoryRetrieved = false,
                    retrievalComponent = "NONE",
                    memoryContextChars = 0,
                    actionOrchestratorReached = true
                )
                val response = slmEngine.extractTasks(resolvedInputForAction)
                if (response.tasks.isNotEmpty()) {
                    dialogueFrameManager?.recordActionFrame(sessionId, response)
                }
                val proposals = actionOrchestrator.prepareProposals(response)
                val summary = VoiceResponseFormatter.formatSpokenSummary(response)
                ChiefOfStaffResult.ActionProposals(
                    response = response,
                    proposals = proposals,
                    spokenSummary = summary
                )
            }

            SpecialistRoute.GROUNDED_CONVERSATION -> {
                val lower = rawUserInput.trim().lowercase()
                val isGreeting = lower in setOf("hi", "hello", "hey", "good morning", "good afternoon", "good evening", "good night") ||
                    Regex("""^(?:hi|hello|hey|good morning|good afternoon|good evening)\s+orbit\b""", RegexOption.IGNORE_CASE).containsMatchIn(lower)

                val asksForSecret = Regex(
                    """\b(?:password|passcode|pin|passport|pan|aadhaar|aadhar|secret|netbanking|locker)\b"""
                ).containsMatchIn(lower)

                val isPersonalVaultQuery = asksForSecret ||
                    (
                        (lower.endsWith("?") || Regex("""^(?:what|who|when|where|tell me|check|find|do i|remember)\b""").containsMatchIn(lower)) &&
                            Regex("""\b(?:my|mine|our|i|me|i've|i'm|rent|landlord|bill|bills|expense|spent|gift|birthday|vault|saved|remember|about me)\b""")
                                .containsMatchIn(lower)
                        )

                var matchedMemories = 0
                val memoryContext = if (isPersonalVaultQuery && !isGreeting && dao != null) {
                    val retrieval = LifeGraphRetriever(dao).retrieve(
                        query = rawUserInput,
                        limit = 4,
                        includeSecrets = asksForSecret
                    )
                    matchedMemories = retrieval.items.size

                    // Faithfulness Gate: fires ONLY for personal-vault queries with zero grounded hits
                    if (!retrieval.isGrounded) {
                        logPrivacyAudit(
                            detectedIntent = "GROUNDED_CONVERSATION_PERSONAL",
                            memoryRetrieved = true,
                            retrievalComponent = "LIFE_GRAPH_DOSSIER",
                            memoryContextChars = 0,
                            actionOrchestratorReached = false
                        )
                        return ChiefOfStaffResult.ConversationReply(
                            reply = "I don't have a saved record of that in your private vault yet.",
                            matchedMemoriesCount = 0
                        )
                    }

                    val personaContext = UserPersonaSynthesizer.buildCompactPersonaContext(dao)
                    val lifeDossier = runCatching {
                        LifeDossierBuilder(dao).build(userName = userName, currentQuery = rawUserInput)
                    }.getOrNull()
                    val lifeDossierText = lifeDossier?.formattedBlock.orEmpty()

                    buildString {
                        if (lifeDossierText.isNotBlank()) append("$lifeDossierText\n")
                        if (personaContext.isNotBlank()) append("User Rhythms:\n$personaContext\n")
                        val formattedItems = retrieval.formatForPrompt()
                        if (formattedItems.isNotBlank()) {
                            append(formattedItems)
                        }
                    }.trim()
                } else {
                    ""
                }

                logPrivacyAudit(
                    detectedIntent = if (isPersonalVaultQuery) "GROUNDED_CONVERSATION_PERSONAL" else "GROUNDED_CONVERSATION_GENERAL",
                    memoryRetrieved = isPersonalVaultQuery && !isGreeting,
                    retrievalComponent = if (isPersonalVaultQuery && !isGreeting) "LIFE_GRAPH_DOSSIER" else "NONE",
                    memoryContextChars = memoryContext.length,
                    actionOrchestratorReached = false
                )

                // Decision & Consequence Simulator for personal dilemmas ("should I...", "torn between...")
                if (isPersonalVaultQuery && DecisionSimulatorEngine.isDecisionDilemma(rawUserInput)) {
                    val activeGoals = dao?.let {
                        runCatching { LifeDossierBuilder(it).build(userName = userName, currentQuery = rawUserInput).activeGoals }.getOrNull()
                    }.orEmpty()
                    val sim = DecisionSimulatorEngine.simulateAndRecord(
                        userInput = rawUserInput,
                        activeGoals = activeGoals,
                        brainDao = dao,
                        sessionId = sessionId
                    )
                    return ChiefOfStaffResult.ConversationReply(
                        reply = sim.spokenResponse,
                        matchedMemoriesCount = matchedMemories
                    )
                }

                val isPureQuestion = rawUserInput.trim().endsWith("?")
                if (!isGreeting && !isPersonalVaultQuery && !isPureQuestion && memoryContext.isBlank()) {
                    val nowText = ZonedDateTime.now()
                        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT))
                    val toolCall = slmEngine.proposeToolCall(rawUserInput, nowText)
                    if (toolCall != null) {
                        dispatchToolProposal(toolCall, rawUserInput, resolvedInputForAction, slmEngine, dao)
                            ?.let { return it }
                    }
                }

                val reply = slmEngine.converse(rawUserInput, memoryContext, conversationHistory)
                ChiefOfStaffResult.ConversationReply(
                    reply = reply,
                    matchedMemoriesCount = matchedMemories
                )
            }
        }
    }

    private suspend fun dispatchToolProposal(
        proposal: ToolCallProposal,
        rawUserInput: String,
        resolvedInputForAction: String,
        slmEngine: SLMEngine,
        dao: BrainDao?
    ): ChiefOfStaffResult? {
        return when (proposal.tool) {
            OrbitToolName.SAVE_PERSON -> {
                val name = proposal.arguments["name"]?.takeIf { it.isNotBlank() } ?: return null
                if (dao != null) {
                    val bday = proposal.arguments["birthday_mmdd"]?.takeIf { Regex("""^\d{2}-\d{2}$""").matches(it) }
                    val notes = proposal.arguments["notes"] ?: rawUserInput
                    PeopleAgent(dao).savePersonDetails(fullName = name, birthdayMmDd = bday, notes = notes)
                    ChiefOfStaffResult.ConversationReply(
                        reply = "Saved $name${bday?.let { " ($it)" }.orEmpty()} to your People graph.",
                        matchedMemoriesCount = 1
                    )
                } else {
                    null
                }
            }

            OrbitToolName.SAVE_LEGAL -> {
                val title = proposal.arguments["title"]?.takeIf { it.isNotBlank() } ?: return null
                if (dao != null) {
                    val docType = proposal.arguments["doc_type"] ?: inferLegalDocType(rawUserInput)
                    val due = proposal.arguments["due_date"]?.takeIf { Regex("""^\d{4}-\d{2}-\d{2}$""").matches(it) }
                    LegalAgent(dao).recordObligation(
                        title = title,
                        docType = docType,
                        expiryOrDueDateIso = due,
                        summary = rawUserInput
                    )
                    ChiefOfStaffResult.ConversationReply(
                        reply = "Saved \"$title\" to your Documents & Deadlines.",
                        matchedMemoriesCount = 1
                    )
                } else {
                    null
                }
            }

            OrbitToolName.SCHEDULE_ACTION -> {
                val req = proposal.arguments["request"]?.takeIf { it.isNotBlank() } ?: resolvedInputForAction
                val response = slmEngine.extractTasks(req)
                if (response.tasks.isEmpty()) return null
                val proposals = actionOrchestrator.prepareProposals(response)
                ChiefOfStaffResult.ActionProposals(
                    response = response,
                    proposals = proposals,
                    spokenSummary = VoiceResponseFormatter.formatSpokenSummary(response)
                )
            }

            OrbitToolName.LOG_FINANCE,
            OrbitToolName.SEARCH_MEMORY,
            OrbitToolName.PHONE_ACTION,
            OrbitToolName.CHAT -> null
        }
    }

    internal fun extractPersonName(rawInput: String): String {
        val possessive = Regex("""\b([A-Z][a-z]{1,25})'s\s+birthday\b""").find(rawInput)
        if (possessive != null) return possessive.groupValues[1]
        val prepositionMatch = Regex("""\b(?:to|for|with|from|that)\s+([A-Z][a-z]{1,25})""").find(rawInput)
        if (prepositionMatch != null) return prepositionMatch.groupValues[1]
        val capWords = Regex("""\b([A-Z][a-z]{2,20})\b""").findAll(rawInput)
            .map { it.groupValues[1] }
            .filterNot { it.lowercase() in setOf("bought", "gave", "gift", "saved", "orbit", "my", "remember", "friend", "birthday", "turns") }
            .toList()
        return capWords.firstOrNull() ?: "Friend"
    }

    internal fun extractMerchantOrParty(rawInput: String): String {
        val match = Regex(
            """\b(?:for|at|to|from)\s+([A-Za-z][A-Za-z0-9\s]{1,24}?)(?:\s+(?:with|on|today|tomorrow|yesterday|$)|\z)""",
            RegexOption.IGNORE_CASE
        ).find(rawInput)
        val extracted = match?.groupValues?.getOrNull(1)?.trim()
        return if (!extracted.isNullOrBlank()) extracted.replaceFirstChar { it.uppercase() } else "Expense"
    }

    private fun extractLegalTitle(rawInput: String): String {
        val cleaned = rawInput
            .replace(Regex("""^(?:save|add|track|record)\s+(?:a|an|my|the)?\s*""", RegexOption.IGNORE_CASE), "")
            .trim()
        return cleaned.take(60).ifBlank { "Document Deadline" }.replaceFirstChar { it.uppercase() }
    }

    private fun inferLegalDocType(rawInput: String): String {
        val lower = rawInput.lowercase()
        return when {
            lower.contains("lease") -> "lease"
            lower.contains("nda") -> "nda"
            lower.contains("contract") || lower.contains("agreement") -> "contract"
            else -> "document"
        }
    }

    private fun logPrivacyAudit(
        detectedIntent: String,
        memoryRetrieved: Boolean,
        retrievalComponent: String,
        memoryContextChars: Int,
        actionOrchestratorReached: Boolean
    ) {
        if (com.praxis.orbit.BuildConfig.DEBUG) {
            runCatching {
                android.util.Log.d(
                    "OrbitPrivacyAudit",
                    "PrivacyAudit | intent=$detectedIntent | memoryRetrieved=$memoryRetrieved | component=$retrievalComponent | contextChars=$memoryContextChars | actionReached=$actionOrchestratorReached"
                )
            }
        }
    }

    private fun extractStudySubject(rawInput: String): String {
        val stripped = rawInput
            .replace(Regex("""^(?:make|create|build)?\s*(?:me\s+)?(?:a\s+)?(?:study plan|exam prep)\s*(?:for)?\s*""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""^prepare for\s+""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\bexam\b.*$""", RegexOption.IGNORE_CASE), "")
            .trim()
        return stripped.ifBlank { "General Study" }.replaceFirstChar { it.uppercase() }
    }
}
