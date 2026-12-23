package com.praxis.orbit.call

import android.content.Context
import android.media.Ringtone
import android.media.RingtoneManager
import com.praxis.orbit.companion.CallTriggerReason
import com.praxis.orbit.companion.CallTurnRecord
import com.praxis.orbit.companion.DecisionSimulatorEngine
import com.praxis.orbit.companion.LifeDossierBuilder
import com.praxis.orbit.companion.MoodDetector
import com.praxis.orbit.companion.PostCallMemoryExtractor
import com.praxis.orbit.companion.ProactiveCallOpener
import com.praxis.orbit.companion.ProactiveCompanionEngine
import com.praxis.orbit.data.TaskDatabase
import com.praxis.orbit.data.brain.BrainRhythmCategory
import com.praxis.orbit.data.brain.BrainSessionChannel
import com.praxis.orbit.input.SpeechInputManager
import com.praxis.orbit.input.VoiceEvent
import com.praxis.orbit.input.VoiceInputController
import com.praxis.orbit.intelligence.PromptTemplateManager
import com.praxis.orbit.intelligence.SLMEngine
import com.praxis.orbit.personalization.UserPreferencesStore
import com.praxis.orbit.repository.BrainRepository
import com.praxis.orbit.telemetry.OrbitEvalLogger
import com.praxis.orbit.voice.TextToSpeechController
import com.praxis.orbit.voice.VoiceTranscriptNormalizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale
import java.util.UUID

/**
 * Brain v9 Hands-Free Multi-Turn Call Controller for "Orbit Calls Me":
 * Connects directly to the unified 9-table BrainDao + AutoGraphLinker for
 * emotional continuity across calls, 1-hop relationship recall, and 1-tap Undo.
 */
class OrbitCallController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val voiceInputController: VoiceInputController,
    private val ttsController: TextToSpeechController,
    private val preferencesStore: UserPreferencesStore,
    private val engineProvider: () -> SLMEngine,
    private val brainRepository: BrainRepository? = null
) {
    private val audioManager = OrbitCallAudioManager(context)

    private val _state = MutableStateFlow(OrbitCallState())
    val state: StateFlow<OrbitCallState> = _state.asStateFlow()

    private val turns = mutableListOf<CallTurnRecord>()
    private var preparedOpener: ProactiveCallOpener? = null
    private var timerJob: Job? = null
    private var thinkingJob: Job? = null
    private var rearmJob: Job? = null
    private var activeRingtone: Ringtone? = null
    private var consecutiveSilenceCount: Int = 0
    private var isCallActive: Boolean = false

    fun startIncomingRing(
        reason: CallTriggerReason = CallTriggerReason.MORNING_CHECK_IN,
        reminderTitle: String? = null,
        reminderTimeLabel: String? = null,
        contactName: String? = null,
        contactNumber: String? = null
    ) {
        if (isCallActive || _state.value.phase == OrbitCallPhase.RINGING) {
            if (!OrbitCallSessionGuard.isDailyCheckIn(reason)) {
                val label = reminderTitle ?: contactName ?: "Scheduled reminder"
                OrbitCallSessionGuard.enqueueDeferred(
                    DeferredReminderItem(
                        title = label,
                        timeLabel = reminderTimeLabel.orEmpty(),
                        contactName = contactName,
                        contactNumber = contactNumber,
                        reason = reason,
                        scheduledAtMillis = System.currentTimeMillis()
                    )
                )
                _state.update { it.copy(statusHint = "Also due: $label") }
            }
            return
        }
        scope.launch {
            resetInternalSession()
            OrbitCallSessionGuard.markCallActive(reason, reminderTitle ?: contactName)
            val opener = prepareCallContext(reason, reminderTitle, reminderTimeLabel, contactName, contactNumber)
            preparedOpener = opener
            val sessionId = "call_${UUID.randomUUID().toString().take(10)}"

            _state.value = OrbitCallState(
                phase = OrbitCallPhase.RINGING,
                sessionId = sessionId,
                triggerReason = reason,
                callerSubtitle = opener.callerSubtitle,
                userName = resolveUserName(),
                isSpeakerOn = true,
                showCaptions = false,
                statusHint = contactName?.let { "Reminder for $it" } ?: "Incoming call from Orbit"
            )

            startRingtone()
            launch(Dispatchers.Default) {
                runCatching { engineProvider().initialize() }
            }
        }
    }

    fun startDirectCall(
        reason: CallTriggerReason = CallTriggerReason.MANUAL_USER_CALL,
        reminderTitle: String? = null,
        reminderTimeLabel: String? = null,
        contactName: String? = null,
        contactNumber: String? = null
    ) {
        scope.launch {
            resetInternalSession()
            OrbitCallSessionGuard.markCallActive(reason, reminderTitle ?: contactName)
            val opener = prepareCallContext(reason, reminderTitle, reminderTimeLabel, contactName, contactNumber)
            preparedOpener = opener
            val sessionId = "call_${UUID.randomUUID().toString().take(10)}"
            val name = resolveUserName()

            _state.value = OrbitCallState(
                phase = OrbitCallPhase.GREETING,
                sessionId = sessionId,
                triggerReason = reason,
                callerSubtitle = opener.callerSubtitle,
                userName = name,
                isSpeakerOn = true,
                showCaptions = false
            )

            launch(Dispatchers.Default) {
                runCatching { engineProvider().initialize() }
            }
            beginAnsweredCall(opener)
        }
    }

    fun answerCall() {
        stopRingtone()
        OrbitCallRingService.stopRinging(context)
        val opener = preparedOpener
        if (opener != null) {
            beginAnsweredCall(opener)
        } else {
            startDirectCall(_state.value.triggerReason)
        }
    }

    fun declineCall() {
        stopRingtone()
        OrbitCallRingService.stopRinging(context)
        resetInternalSession()
        OrbitCallSessionGuard.markCallEnded()
        _state.value = OrbitCallState(phase = OrbitCallPhase.IDLE)
    }

    private fun beginAnsweredCall(opener: ProactiveCallOpener) {
        stopRingtone()
        isCallActive = true
        OrbitCallSessionGuard.markCallActive(opener.reason, opener.callerSubtitle)
        consecutiveSilenceCount = 0
        audioManager.enterCallAudio(speakerOn = _state.value.isSpeakerOn)
        startDurationTimer()

        val greeting = opener.spokenGreeting
        appendTurn("assistant", greeting)
        _state.update {
            it.copy(
                phase = OrbitCallPhase.GREETING,
                currentOrbitLine = greeting,
                statusHint = null
            )
        }

        ttsController.speakWithProsody(
            text = greeting,
            speechRate = 1.0f,
            pitch = 1.03f,
            onAllDone = {
                if (isCallActive && !_state.value.isMuted) {
                    beginHandsFreeListening()
                }
            }
        )
    }

    fun toggleMute() {
        val nextMuted = !_state.value.isMuted
        _state.update { it.copy(isMuted = nextMuted, voiceAmplitude = 0f) }
        if (nextMuted) {
            rearmJob?.cancel()
            (voiceInputController as? com.praxis.orbit.input.HybridVoiceController)?.closeLiveSession()
                ?: voiceInputController.stopListening()
            if (_state.value.phase == OrbitCallPhase.LISTENING || _state.value.phase == OrbitCallPhase.USER_SPEAKING) {
                _state.update { it.copy(phase = OrbitCallPhase.LISTENING, statusHint = "Microphone muted") }
            }
        } else {
            _state.update { it.copy(statusHint = null) }
            if (isCallActive && _state.value.phase == OrbitCallPhase.LISTENING) {
                beginHandsFreeListening()
            }
        }
    }

    fun toggleSpeaker() {
        val nextSpeaker = !_state.value.isSpeakerOn
        _state.update { it.copy(isSpeakerOn = nextSpeaker) }
        if (isCallActive) {
            audioManager.setSpeakerphone(nextSpeaker)
        }
    }

    fun toggleCaptions() {
        _state.update { it.copy(showCaptions = !it.showCaptions) }
    }

    fun interruptAndListen() {
        if (!isCallActive) return
        if (_state.value.isMuted) {
            toggleMute()
            return
        }
        thinkingJob?.cancel()
        rearmJob?.cancel()
        ttsController.stop()
        consecutiveSilenceCount = 0
        beginHandsFreeListening()
    }

    fun submitTypedTurnInCall(text: String) {
        val cleaned = text.trim()
        if (!isCallActive || cleaned.isBlank()) return
        thinkingJob?.cancel()
        rearmJob?.cancel()
        ttsController.stop()
        voiceInputController.stopListening()
        handleUserSpokenTurn(cleaned)
    }

    fun endCall() {
        if (!isCallActive && _state.value.phase == OrbitCallPhase.IDLE) return
        stopRingtone()
        OrbitCallRingService.stopRinging(context)
        isCallActive = false
        OrbitCallSessionGuard.markCallEnded()
        val deferred = OrbitCallSessionGuard.consumeDeferred()
        timerJob?.cancel()
        thinkingJob?.cancel()
        rearmJob?.cancel()
        ttsController.stop()
        detachSpeechHooks()
        (voiceInputController as? com.praxis.orbit.input.HybridVoiceController)?.let { hybrid ->
            hybrid.onBargeInListener = null
            hybrid.closeLiveSession()
            hybrid.inCallMode = false
        } ?: voiceInputController.stopListening()
        audioManager.releaseCallAudio()

        val finishedSessionId = _state.value.sessionId.ifBlank { "call_${System.currentTimeMillis()}" }
        val snapshotTurns = turns.toList()
        val deferredHint = deferred.firstOrNull()?.let { d ->
            "Due during call: ${d.timeLabel} ${d.contactName ?: d.title}".trim()
        }

        _state.update {
            it.copy(
                phase = OrbitCallPhase.CALL_ENDED,
                voiceAmplitude = 0f,
                livePartialTranscript = "",
                statusHint = deferredHint ?: "Connecting memories in your private Brain..."
            )
        }

        scope.launch {
            val brainDao = withContext(Dispatchers.IO) { TaskDatabase.getInstance(context).brainDao() }
            val summary = runCatching {
                PostCallMemoryExtractor.extractAndPersist(
                    sessionId = finishedSessionId,
                    turns = snapshotTurns,
                    brainDao = brainDao,
                    channel = BrainSessionChannel.CALL
                )
            }.getOrNull()

            withContext(Dispatchers.IO) {
                runCatching {
                    val currentHour = LocalTime.now().hour
                    val slotKey = if (currentHour < 14) "morning_checkin_hour" else "evening_checkin_hour"
                    brainDao.upsertRhythm(
                        key = slotKey,
                        category = BrainRhythmCategory.TIME_ANCHOR,
                        valueText = "${currentHour}:00",
                        numericHour = currentHour
                    )
                }
            }

            _state.update {
                it.copy(
                    postCallSummary = summary,
                    statusHint = deferredHint
                )
            }
        }
    }

    fun undoCapturedMemory(entityId: String) {
        scope.launch {
            withContext(Dispatchers.IO) {
                val repo = brainRepository
                    ?: BrainRepository(TaskDatabase.getInstance(context).brainDao())
                runCatching { repo.softDelete(entityId) }
            }
            _state.update { it.copy(undoneNodeIds = it.undoneNodeIds + entityId) }
        }
    }

    fun dismissCallEndedSummary() {
        resetInternalSession()
        _state.value = OrbitCallState(phase = OrbitCallPhase.IDLE)
    }

    private fun beginHandsFreeListening() {
        if (!isCallActive || _state.value.isMuted) return
        rearmJob?.cancel()

        _state.update {
            it.copy(
                phase = OrbitCallPhase.LISTENING,
                livePartialTranscript = "",
                voiceAmplitude = 0.08f,
                statusHint = null
            )
        }

        (voiceInputController as? com.praxis.orbit.input.HybridVoiceController)?.let { hybrid ->
            hybrid.inCallMode = true
            hybrid.setOrbitSpeaking(false)
            hybrid.setThinking(false)
            hybrid.onBeginningOfSpeechListener = {
                if (isCallActive) {
                    _state.update { it.copy(phase = OrbitCallPhase.USER_SPEAKING) }
                }
            }
            hybrid.onRmsChangedListener = { rmsDb ->
                if (isCallActive) {
                    val normalized = (rmsDb / 10f).coerceIn(0f, 1f)
                    _state.update { it.copy(voiceAmplitude = normalized) }
                }
            }
            hybrid.onBargeInListener = {
                if (isCallActive && !_state.value.isMuted) {
                    thinkingJob?.cancel()
                    rearmJob?.cancel()
                    ttsController.stop()
                    consecutiveSilenceCount = 0
                    _state.update {
                        it.copy(
                            phase = OrbitCallPhase.USER_SPEAKING,
                            livePartialTranscript = "",
                            statusHint = null
                        )
                    }
                }
            }
        }
        (voiceInputController as? SpeechInputManager)?.let { manager ->
            manager.onBeginningOfSpeechListener = {
                if (isCallActive) {
                    _state.update { it.copy(phase = OrbitCallPhase.USER_SPEAKING) }
                }
            }
            manager.onRmsChangedListener = { rmsDb ->
                if (isCallActive) {
                    val normalized = ((rmsDb + 2f) / 12f).coerceIn(0f, 1f)
                    _state.update { it.copy(voiceAmplitude = normalized) }
                }
            }
        }

        voiceInputController.startListening { event ->
            if (!isCallActive) return@startListening
            when (event) {
                is VoiceEvent.ListeningStarted -> {
                    _state.update { it.copy(phase = OrbitCallPhase.LISTENING) }
                }

                is VoiceEvent.PartialTranscript -> {
                    _state.update {
                        it.copy(
                            phase = OrbitCallPhase.USER_SPEAKING,
                            livePartialTranscript = event.text
                        )
                    }
                }

                is VoiceEvent.FinalTranscript -> {
                    consecutiveSilenceCount = 0
                    detachSpeechHooks()
                    handleUserSpokenTurn(
                        rawTranscript = event.text,
                        rawAlternatives = event.alternatives,
                        asrConfidence = event.confidence
                    )
                }

                is VoiceEvent.OfflineUnavailable -> {
                    detachSpeechHooks()
                    _state.update {
                        it.copy(
                            phase = OrbitCallPhase.LISTENING,
                            voiceAmplitude = 0f,
                            isOfflineSpeechUnavailable = true,
                            statusHint = "Offline speech pack missing — type below or install Google Offline Speech in Settings."
                        )
                    }
                }

                is VoiceEvent.Error -> {
                    detachSpeechHooks()
                    handleListeningSilenceOrError()
                }

                is VoiceEvent.Stopped,
                is VoiceEvent.Processing -> Unit
            }
        }
    }

    private fun handleListeningSilenceOrError() {
        if (!isCallActive || _state.value.isMuted) return
        consecutiveSilenceCount += 1
        val userName = _state.value.userName

        when {
            consecutiveSilenceCount <= 2 -> {
                rearmJob = scope.launch {
                    delay(350L)
                    if (isCallActive && !_state.value.isMuted &&
                        (_state.value.phase == OrbitCallPhase.LISTENING || _state.value.phase == OrbitCallPhase.USER_SPEAKING)
                    ) {
                        beginHandsFreeListening()
                    }
                }
            }

            consecutiveSilenceCount == 3 -> {
                val nudge = "Still there, $userName? Take your time, or just say bye whenever you want to wrap up."
                _state.update {
                    it.copy(
                        phase = OrbitCallPhase.ORBIT_SPEAKING,
                        currentOrbitLine = nudge,
                        voiceAmplitude = 0.25f
                    )
                }
                ttsController.speakWithProsody(
                    text = nudge,
                    speechRate = 0.96f,
                    pitch = 1.0f,
                    onAllDone = {
                        if (isCallActive && !_state.value.isMuted) {
                            beginHandsFreeListening()
                        }
                    }
                )
            }

            else -> {
                val closing = "I'll let you get back to your day, $userName. Talk soon!"
                _state.update {
                    it.copy(
                        phase = OrbitCallPhase.ORBIT_SPEAKING,
                        currentOrbitLine = closing
                    )
                }
                ttsController.speakWithProsody(
                    text = closing,
                    speechRate = 0.98f,
                    pitch = 1.0f,
                    onAllDone = { endCall() }
                )
            }
        }
    }

    private fun handleUserSpokenTurn(
        rawTranscript: String,
        rawAlternatives: List<String> = emptyList(),
        asrConfidence: Float? = null
    ) {
        val allBeams = (rawAlternatives + listOf(rawTranscript))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        val preNormalized = VoiceTranscriptNormalizer.normalizeFromBeams(allBeams).trim()
        if (preNormalized.isBlank()) {
            handleListeningSilenceOrError()
            return
        }
        val normalizedAlts = allBeams
            .map { VoiceTranscriptNormalizer.normalize(it).trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .let { listOf(preNormalized) + it.filterNot { alt -> alt == preNormalized } }
        val contactFix = com.praxis.orbit.execution.InnerCircleContactCorrector.correctTranscript(
            context = context,
            transcript = preNormalized,
            alternatives = normalizedAlts
        )
        val normalized = contactFix.correctedText.trim()
        if (normalized.isBlank()) {
            handleListeningSilenceOrError()
            return
        }
        if (!normalized.equals(rawTranscript.trim(), ignoreCase = true)) {
            OrbitEvalLogger.log(
                context,
                "VOICE_FIX | surface=CALL | raw=\"${rawTranscript.trim()}\" | beams=${allBeams.size} | fixed=\"$normalized\""
            )
        }
        val gerContextBlock = com.praxis.orbit.input.AsrGerGate.assess(
            primaryText = normalized,
            alternatives = listOf(normalized) + normalizedAlts.drop(1),
            confidence = asrConfidence,
            phoneticHints = contactFix.phoneticHints
        ).buildGerContextBlock()

        val userName = _state.value.userName
        val mood = MoodDetector.detect(normalized)

        appendTurn("user", normalized)
        (voiceInputController as? com.praxis.orbit.input.HybridVoiceController)?.setThinking(true)
        _state.update {
            it.copy(
                phase = OrbitCallPhase.THINKING,
                livePartialTranscript = "",
                detectedMood = mood,
                voiceAmplitude = 0.2f,
                statusHint = null
            )
        }

        if (isGoodbyeUtterance(normalized)) {
            val farewell = "Take care, $userName! I'll remember what we talked about. Catch you soon."
            appendTurn("assistant", farewell)
            _state.update {
                it.copy(
                    phase = OrbitCallPhase.ORBIT_SPEAKING,
                    currentOrbitLine = farewell
                )
            }
            ttsController.speakWithProsody(
                text = farewell,
                speechRate = mood.ttsSpeechRate,
                pitch = mood.ttsPitch,
                onAllDone = { endCall() }
            )
            return
        }

        thinkingJob?.cancel()
        thinkingJob = scope.launch {
            val streamStartNs = System.nanoTime()
            var firstClause = true
            var firstSpeechMs = -1L
            var streamedAnyChunk = false
            val accumulated = StringBuilder()

            val ttsBuffer = com.praxis.orbit.voice.StreamingTtsBuffer { chunk ->
                if (!isCallActive) return@StreamingTtsBuffer
                if (firstSpeechMs < 0L) {
                    firstSpeechMs = (System.nanoTime() - streamStartNs) / 1_000_000L
                    OrbitEvalLogger.log(context, "CALL_STREAM_TTFS | ttfs=${firstSpeechMs}ms")
                }
                streamedAnyChunk = true
                if (firstClause) {
                    (voiceInputController as? com.praxis.orbit.input.HybridVoiceController)?.setOrbitSpeaking(true)
                    _state.update {
                        it.copy(
                            phase = OrbitCallPhase.ORBIT_SPEAKING,
                            voiceAmplitude = 0.55f
                        )
                    }
                }
                ttsController.enqueueStreamedSentence(
                    sentence = chunk,
                    flushFirst = firstClause,
                    speechRate = mood.ttsSpeechRate,
                    pitch = mood.ttsPitch
                )
                firstClause = false
            }

            val replyText = withContext(Dispatchers.Default) {
                val ledger = com.praxis.orbit.memory.PersonalMemoryLedger.shared(context)
                val routeDecision = com.praxis.orbit.intelligence.UnifiedTurnRouter.route(
                    context = context,
                    rawInput = normalized,
                    rawAlternatives = normalizedAlts,
                    asrConfidence = asrConfidence,
                    ledger = ledger,
                    userName = userName,
                    launchImmediately = false
                )
                if (routeDecision is com.praxis.orbit.intelligence.UnifiedRouteDecision.InstantPhoneContext) {
                    val fastReply = routeDecision.outcome.spokenReply.trim()
                    if (fastReply.isNotEmpty()) {
                        OrbitEvalLogger.log(
                            context,
                            "CALL_FAST_PATH | kind=${routeDecision.outcome.kind} | input=\"$normalized\" | reply=\"$fastReply\""
                        )
                        return@withContext PromptTemplateManager.sanitizeSpokenCallOutput(fastReply, maxSentences = 3)
                    }
                }

                val brainDao = withContext(Dispatchers.IO) { TaskDatabase.getInstance(context).brainDao() }
                val dossier = runCatching {
                    LifeDossierBuilder(brainDao).build(
                        userName = userName,
                        currentQuery = normalized,
                        maxDossierTokens = 320
                    )
                }.getOrNull()

                val rawReply = if (DecisionSimulatorEngine.isDecisionDilemma(normalized)) {
                    val simReply = DecisionSimulatorEngine.simulateAndRecord(
                        userInput = normalized,
                        activeGoals = dossier?.activeGoals.orEmpty(),
                        brainDao = brainDao,
                        sessionId = _state.value.sessionId.takeIf { it.isNotBlank() }
                    ).spokenResponse
                    simReply
                } else {
                    val todayEvents = withContext(Dispatchers.IO) {
                        runCatching {
                            com.praxis.orbit.execution.NativeScheduleReader.readEventsForDate(
                                context,
                                java.time.LocalDate.now()
                            )
                        }.getOrDefault(emptyList())
                    }
                    val savedPlans = ledger.getCommitments()
                        .filterNot { com.praxis.orbit.memory.PersonalMemoryLedger.isJunkCommitmentDetail(it.detail) }
                        .take(5)
                    val vaultDigest = withContext(Dispatchers.IO) {
                        runCatching {
                            com.praxis.orbit.vault.ConfidentialVaultService.buildRecentVaultDigest(context, limit = 3)
                        }.getOrDefault("")
                    }
                    val enrichedDossier = buildString {
                        append(dossier?.formattedBlock.orEmpty())
                        if (todayEvents.isNotEmpty() || savedPlans.isNotEmpty()) {
                            if (isNotBlank()) appendLine()
                            append("Today's Schedule: ")
                            val parts = todayEvents.take(5).map { "${it.startTimeLabel} ${it.title}" } +
                                savedPlans.map { "${it.timeLabel.ifBlank { it.kind }} ${it.detail}".trim() }
                            appendLine(parts.distinct().joinToString("; "))
                        }
                        val photoHits = withContext(Dispatchers.IO) {
                            runCatching {
                                val allPhotos = com.praxis.orbit.vault.PhotoMemoryEngine.loadIndex(context)
                                com.praxis.orbit.vault.PhotoMemoryEngine.searchRecords(allPhotos, normalized, limit = 3)
                            }.getOrDefault(emptyList())
                        }
                        if (photoHits.isNotEmpty()) {
                            if (isNotBlank()) appendLine()
                            appendLine("Matching Gallery Photos: " + photoHits.joinToString("; ") { hit ->
                                val place = hit.placeName?.takeIf { it.isNotBlank() }?.let { " @ $it" }.orEmpty()
                                "${hit.displayName}$place"
                            })
                        }
                        val kbSubGraph = withContext(Dispatchers.IO) {
                            runCatching {
                                com.praxis.orbit.memory.KbV2Engine.shared(context).compileSubGraph(normalized)
                            }.getOrDefault("")
                        }
                        if (kbSubGraph.isNotBlank()) {
                            if (isNotBlank()) appendLine()
                            appendLine(kbSubGraph)
                        }
                        if (vaultDigest.isNotBlank()) {
                            if (isNotBlank()) appendLine()
                            appendLine("Recent Vault Docs:")
                            append(vaultDigest)
                        }
                        if (gerContextBlock.isNotBlank()) {
                            if (isNotBlank()) appendLine()
                            append(gerContextBlock)
                        }
                    }.trim()
                    val historyText = turns.takeLast(6).joinToString("\n") { turn ->
                        val label = if (turn.role == "user") userName else "Orbit"
                        "$label: ${turn.text}"
                    }
                    engineProvider().converseInCallStreaming(
                        userName = userName,
                        userInput = normalized,
                        lifeDossier = enrichedDossier,
                        conversationHistory = historyText,
                        moodToneHint = mood.companionToneHint,
                        onToken = { token ->
                            if (!isCallActive) return@converseInCallStreaming
                            accumulated.append(token)
                            ttsBuffer.appendToken(token)
                            val liveText = accumulated.toString().trim()
                            if (liveText.isNotEmpty()) {
                                _state.update { it.copy(currentOrbitLine = liveText) }
                            }
                        }
                    )
                }

                PromptTemplateManager.sanitizeSpokenCallOutput(rawReply, maxSentences = 3)
                    .ifBlank { "I hear you, $userName. Tell me a bit more." }
            }

            if (!isCallActive) return@launch

            ttsBuffer.flushRemaining()
            appendTurn("assistant", replyText)
            _state.update {
                it.copy(
                    phase = OrbitCallPhase.ORBIT_SPEAKING,
                    currentOrbitLine = replyText,
                    voiceAmplitude = 0.55f
                )
            }

            val onDoneRearm: () -> Unit = {
                (voiceInputController as? com.praxis.orbit.input.HybridVoiceController)?.setOrbitSpeaking(false)
                if (isCallActive && !_state.value.isMuted && !_state.value.isOfflineSpeechUnavailable) {
                    val liveReady = (voiceInputController as? com.praxis.orbit.input.HybridVoiceController)
                        ?.isLiveStreamingReady() == true
                    if (liveReady) {
                        _state.update {
                            it.copy(
                                phase = OrbitCallPhase.LISTENING,
                                livePartialTranscript = "",
                                voiceAmplitude = 0.08f
                            )
                        }
                    } else {
                        beginHandsFreeListening()
                    }
                } else if (isCallActive) {
                    _state.update { it.copy(phase = OrbitCallPhase.LISTENING, voiceAmplitude = 0f) }
                }
            }

            if (streamedAnyChunk) {
                ttsController.notifyStreamCompleted(onAllDone = onDoneRearm)
            } else {
                ttsController.speakWithProsody(
                    text = replyText,
                    speechRate = mood.ttsSpeechRate,
                    pitch = mood.ttsPitch,
                    onAllDone = onDoneRearm
                )
            }
        }
    }

    private suspend fun prepareCallContext(
        reason: CallTriggerReason,
        reminderTitle: String? = null,
        reminderTimeLabel: String? = null,
        contactName: String? = null,
        contactNumber: String? = null
    ): ProactiveCallOpener {
        val name = resolveUserName()
        val hour = LocalTime.now().hour
        val brainDao = withContext(Dispatchers.IO) { TaskDatabase.getInstance(context).brainDao() }
        val lastSession = withContext(Dispatchers.IO) {
            runCatching { brainDao.getRecentSummarizedSessions(limit = 1).firstOrNull() }.getOrNull()
        }
        val topPostponement = withContext(Dispatchers.IO) {
            runCatching { brainDao.getActivePostponements(limit = 1).firstOrNull() }.getOrNull()
        }
        val dueDecision = withContext(Dispatchers.IO) {
            runCatching { brainDao.getDecisionsDueForFollowUp(LocalDate.now().toString()).firstOrNull() }.getOrNull()
        }
        val urgentSummary = com.praxis.orbit.ingestion.OrbitNotificationListenerService
            .getUrgentSignals(limit = 1)
            .firstOrNull()
            ?.summary
        val expiringDocSummary = withContext(Dispatchers.IO) {
            runCatching {
                com.praxis.orbit.vault.ConfidentialVaultService
                    .findExpiringDocuments(context, withinDays = 30L)
                    .firstOrNull()
                    ?.let { doc ->
                        val whenStr = if (doc.daysRemaining <= 0) "due/expired" else "in ${doc.daysRemaining} day(s)"
                        "${doc.title} expires $whenStr"
                    }
            }.getOrNull()
        }
        return ProactiveCompanionEngine.buildCallOpener(
            userName = name,
            hourOfDay = hour,
            reason = reason,
            lastSession = lastSession,
            topPostponement = topPostponement,
            dueDecision = dueDecision,
            reminderTitle = reminderTitle,
            reminderTimeLabel = reminderTimeLabel,
            contactName = contactName,
            contactNumber = contactNumber,
            urgentSummary = urgentSummary,
            expiringDocSummary = expiringDocSummary
        )
    }

    private suspend fun resolveUserName(): String {
        return runCatching { preferencesStore.preferencesFlow.first().userName }
            .getOrDefault("Friend")
            .trim()
            .ifBlank { "Friend" }
    }

    private fun appendTurn(role: String, text: String) {
        val now = System.currentTimeMillis()
        turns += CallTurnRecord(role = role, text = text, timestampEpochMs = now)
        _state.update {
            it.copy(
                captions = (it.captions + CallCaptionLine(role = role, text = text, timestampEpochMs = now)).takeLast(24)
            )
        }
    }

    private fun startDurationTimer() {
        timerJob?.cancel()
        timerJob = scope.launch {
            while (isCallActive) {
                delay(1_000L)
                if (isCallActive) {
                    _state.update { it.copy(elapsedSeconds = it.elapsedSeconds + 1) }
                }
            }
        }
    }

    private fun startRingtone() {
        stopRingtone()
        runCatching {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            activeRingtone = RingtoneManager.getRingtone(context, uri)?.apply { play() }
        }
    }

    private fun stopRingtone() {
        runCatching { activeRingtone?.stop() }
        activeRingtone = null
    }

    private fun detachSpeechHooks() {
        (voiceInputController as? SpeechInputManager)?.let { manager ->
            manager.onBeginningOfSpeechListener = null
            manager.onRmsChangedListener = null
        }
    }

    private fun resetInternalSession() {
        stopRingtone()
        isCallActive = false
        timerJob?.cancel()
        thinkingJob?.cancel()
        rearmJob?.cancel()
        detachSpeechHooks()
        turns.clear()
        preparedOpener = null
        consecutiveSilenceCount = 0
    }

    fun release() {
        stopRingtone()
        OrbitCallRingService.stopRinging(context)
        isCallActive = false
        OrbitCallSessionGuard.markCallEnded()
        timerJob?.cancel()
        thinkingJob?.cancel()
        rearmJob?.cancel()
        detachSpeechHooks()
        audioManager.releaseCallAudio()
    }

    companion object {
        private val GOODBYE_REGEX = Regex(
            """\b(?:bye|goodbye|good\s+bye|see\s+you|talk\s+later|catch\s+you\s+later|hang\s+up|end\s+(?:the\s+)?call|gotta\s+go|take\s+leave|chal\s+bye|baad\s+mein\s+baat)\b""",
            RegexOption.IGNORE_CASE
        )

        private val CLEAR_HISTORY_REGEX = Regex(
            """\b(?:clear|wipe|erase|reset|forget)\b.*\b(?:history|memory|previous|chat|everything)\b""",
            RegexOption.IGNORE_CASE
        )

        private val MARK_DONE_REGEX = Regex(
            """\b(?:i'?m\s+done|i\s+am\s+done|finished|completed|mark\s+.*done|wrapped\s+up)\b""",
            RegexOption.IGNORE_CASE
        )

        fun isGoodbyeUtterance(text: String): Boolean {
            return GOODBYE_REGEX.containsMatchIn(text.trim().lowercase(Locale.ROOT))
        }

        fun isClearHistoryUtterance(text: String): Boolean {
            return CLEAR_HISTORY_REGEX.containsMatchIn(text.trim().lowercase(Locale.ROOT))
        }

        fun isMarkDoneUtterance(text: String): Boolean {
            return MARK_DONE_REGEX.containsMatchIn(text.trim().lowercase(Locale.ROOT))
        }

        fun findMatchingContactList(
            context: Context,
            query: String
        ): List<com.praxis.orbit.execution.ContactMatch> {
            val contacts = com.praxis.orbit.execution.InnerCircleContactCorrector.loadPhoneContactsCached(context)
            val q = query.trim().lowercase(Locale.ROOT)
            if (q.isBlank()) return contacts.take(5)
            return contacts.filter { c ->
                c.displayName.lowercase(Locale.ROOT).contains(q) ||
                    c.phoneNumber.replace(Regex("[^\\d]"), "").contains(q.replace(Regex("[^\\d]"), "").ifBlank { "___" })
            }.take(5)
        }

        fun findContactsBlock(context: Context, query: String): String {
            val hits = findMatchingContactList(context, query)
            if (hits.isEmpty()) return ""
            return "Matching Contacts: " + hits.joinToString(", ") { "${it.displayName} (${it.phoneNumber})" }
        }
    }
}
