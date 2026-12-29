package com.praxis.orbit.intelligence

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ProcessingState {
    IDLE,
    UNDERSTANDING_REQUEST,
    CHECKING_TASKS,
    LOOKING_AT_SCHEDULE,
    ORGANIZING_PRIORITIES,
    SAVING_CHANGES,
    FAILED
}

object ProcessingMessageResolver {
    fun resolveMessage(state: ProcessingState): String? {
        return when (state) {
            ProcessingState.IDLE -> null
            ProcessingState.UNDERSTANDING_REQUEST -> "Understanding your request..."
            ProcessingState.CHECKING_TASKS -> "Checking your pending tasks..."
            ProcessingState.LOOKING_AT_SCHEDULE -> "Looking at your schedule..."
            ProcessingState.ORGANIZING_PRIORITIES -> "Organising your priorities..."
            ProcessingState.SAVING_CHANGES -> "Saving your changes..."
            ProcessingState.FAILED -> "Unable to complete request"
        }
    }
}

/**
 * Event-driven manager for Orbit processing presence.
 * Emits genuine operation states without artificial loading delays or flashing UI messages.
 */
class ProcessingStateManager {

    private val _currentState = MutableStateFlow(ProcessingState.IDLE)
    val currentState: StateFlow<ProcessingState> = _currentState.asStateFlow()

    private val _currentMessage = MutableStateFlow<String?>(null)
    val currentMessage: StateFlow<String?> = _currentMessage.asStateFlow()

    private var stateStartMs: Long = 0L

    fun transitionTo(newState: ProcessingState, customMessage: String? = null) {
        val now = System.currentTimeMillis()
        stateStartMs = now
        _currentState.value = newState
        _currentMessage.value = customMessage ?: ProcessingMessageResolver.resolveMessage(newState)
    }

    fun reset() {
        _currentState.value = ProcessingState.IDLE
        _currentMessage.value = null
        stateStartMs = 0L
    }
}
