package com.praxis.orbit.intelligence

import android.content.Context
import com.praxis.orbit.execution.ContactCorrectionResult
import com.praxis.orbit.execution.ContactMatch
import com.praxis.orbit.execution.InnerCircleContactCorrector
import com.praxis.orbit.execution.PhoneActionDispatcher
import com.praxis.orbit.execution.PhoneDispatchOutcome
import com.praxis.orbit.input.AsrGerAssessment
import com.praxis.orbit.input.AsrGerGate
import com.praxis.orbit.memory.PersonalMemoryLedger
import com.praxis.orbit.retrieval.PhoneContextOutcome
import com.praxis.orbit.retrieval.PhoneContextQueryEngine
import com.praxis.orbit.retrieval.PhoneQueryKind
import com.praxis.orbit.voice.VoiceTranscriptNormalizer

sealed class UnifiedRouteDecision {
    data class ConfirmProposal(
        val proposal: PendingActionProposal,
        val normalizedText: String
    ) : UnifiedRouteDecision()

    data class InstantPhoneAction(
        val outcome: PhoneDispatchOutcome,
        val normalizedText: String
    ) : UnifiedRouteDecision()

    data class InstantPhoneContext(
        val outcome: PhoneContextOutcome,
        val normalizedText: String
    ) : UnifiedRouteDecision()

    data class NeedsDeepBrain(
        val normalizedText: String,
        val gerAssessment: AsrGerAssessment,
        val contactCorrection: ContactCorrectionResult
    ) : UnifiedRouteDecision()
}

/**
 * Shared Chapter 2 Dispatch Chief Router:
 * Unifies transcript normalization, Phonetic RAC, AsrGerGate uncertainty guard,
 * Confirm-Once Modifier Guard, PhoneActionDispatcher, PhoneContextQueryEngine, and
 * MiniLM SemanticIntentRouter identically across both Call Mode and Living Orb.
 */
object UnifiedTurnRouter {

    fun route(
        context: Context,
        rawInput: String,
        rawAlternatives: List<String> = emptyList(),
        asrConfidence: Float? = null,
        pendingProposal: PendingActionProposal? = null,
        lastResolvedContact: ContactMatch? = null,
        ledger: PersonalMemoryLedger,
        userName: String,
        launchImmediately: Boolean = true,
        hasVisualMatchesContext: Boolean = false
    ): UnifiedRouteDecision? {
        val allRawBeams = (listOf(rawInput) + rawAlternatives)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        val chosenRaw = VoiceTranscriptNormalizer.selectBestBeam(
            beams = allRawBeams,
            hasVisualMatchesContext = hasVisualMatchesContext
        )
        val baseNormalized = VoiceTranscriptNormalizer.normalize(chosenRaw, hasVisualMatchesContext).trim()
        if (baseNormalized.isBlank()) return null

        val normalizedAlts = allRawBeams
            .map { VoiceTranscriptNormalizer.normalize(it, hasVisualMatchesContext).trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf(baseNormalized) }
            .distinct()
            .let { listOf(baseNormalized) + it.filterNot { alt -> alt == baseNormalized } }

        val contactCorrection = InnerCircleContactCorrector.correctTranscript(
            context = context,
            transcript = baseNormalized,
            alternatives = normalizedAlts
        )
        val normalized = contactCorrection.correctedText
        val correctedAlts = listOf(normalized) + normalizedAlts.drop(1)

        val gerAssessment = AsrGerGate.assess(
            primaryText = normalized,
            alternatives = correctedAlts,
            confidence = asrConfidence,
            phoneticHints = contactCorrection.phoneticHints
        )

        return routePrepared(context, contactCorrection, gerAssessment, ledger, userName,
            launchImmediately, pendingProposal, lastResolvedContact)
    }

    internal fun routePrepared(
        context: Context,
        contactCorrection: ContactCorrectionResult,
        gerAssessment: AsrGerAssessment,
        ledger: PersonalMemoryLedger,
        userName: String,
        launchImmediately: Boolean,
        pendingProposal: PendingActionProposal? = null,
        lastResolvedContact: ContactMatch? = null
    ): UnifiedRouteDecision {
        val normalized = contactCorrection.correctedText.trim()
        if (!gerAssessment.shouldBypassBlindFastAction) {
            if (pendingProposal != null && !ConfirmOnceActionGate.isExpired(pendingProposal)) {
                if (ConfirmOnceActionGate.isAffirmative(normalized)) {
                    return UnifiedRouteDecision.ConfirmProposal(pendingProposal, normalized)
                }
            }

            PhoneActionDispatcher.tryDispatch(
                context = context,
                utterance = normalized,
                lastResolvedContact = contactCorrection.resolvedContacts.firstOrNull() ?: lastResolvedContact,
                launchImmediately = launchImmediately
            )?.let { outcome ->
                return UnifiedRouteDecision.InstantPhoneAction(outcome, normalized)
            }

            PhoneContextQueryEngine.tryAnswer(
                context = context,
                utterance = normalized,
                ledger = ledger,
                userName = userName,
                launchMediaOnHit = launchImmediately
            )?.let { outcome ->
                return UnifiedRouteDecision.InstantPhoneContext(outcome, normalized)
            }

            // Semantic vector fallback for paraphrased notifications/missed calls/expenses
            SemanticIntentRouter.classifyFastPhoneQueryOrNull(normalized)?.let { semanticKind ->
                val proxyQuery = when (semanticKind) {
                    PhoneQueryKind.NOTIFICATIONS -> "check notifications"
                    PhoneQueryKind.MISSED_CALLS -> "any missed calls"
                    PhoneQueryKind.EXPENSES_AND_BILLS -> "check expenses"
                    else -> ""
                }
                if (proxyQuery.isNotBlank()) {
                    PhoneContextQueryEngine.tryAnswer(
                        context = context,
                        utterance = proxyQuery,
                        ledger = ledger,
                        userName = userName,
                        launchMediaOnHit = false
                    )?.let { outcome ->
                        return UnifiedRouteDecision.InstantPhoneContext(outcome, normalized)
                    }
                }
            }
        }

        return UnifiedRouteDecision.NeedsDeepBrain(
            normalizedText = normalized,
            gerAssessment = gerAssessment,
            contactCorrection = contactCorrection
        )
    }
}
