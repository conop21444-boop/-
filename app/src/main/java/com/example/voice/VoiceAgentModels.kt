package com.example.voice

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

enum class AgentPhase {
    IDLE,
    LISTENING,
    THINKING,
    ACTING,
    SPEAKING,
    DONE,
    ERROR
}

enum class AgentActionType {
    TAP_NODE,
    TAP_PERCENT,
    LONG_PRESS_NODE,
    DOUBLE_TAP_CENTER,
    INPUT_TEXT,
    SUBMIT_INPUT,
    DISMISS_KEYBOARD,
    OPEN_APP,
    OPEN_SETTINGS_PAGE,
    OPEN_QUICK_SETTINGS,
    LOCK_SCREEN,
    TAKE_SCREENSHOT,
    FLASHLIGHT_ON,
    FLASHLIGHT_OFF,
    SET_ALARM,
    SET_TIMER,
    OPEN_DIAL_PAD,
    COMPOSE_SMS,
    COMPOSE_EMAIL,
    SEARCH_YOUTUBE,
    WEB_SEARCH,
    SEARCH_MAPS,
    SEARCH_PLAY_STORE,
    IN_APP_SEARCH,
    OPEN_URL,
    OPEN_CAMERA,
    SHARE_TEXT,
    COPY_TO_CLIPBOARD,
    SCROLL_DOWN,
    SCROLL_UP,
    SCROLL_LEFT,
    SCROLL_RIGHT,
    BACK,
    HOME,
    RECENTS,
    NOTIFICATIONS,
    VOLUME_UP,
    VOLUME_DOWN,
    VOLUME_MUTE,
    MEDIA_PLAY_PAUSE,
    MEDIA_NEXT,
    MEDIA_PREV,
    STOP_AGENT,
    WAIT,
    DONE,
    FAIL
}

data class VoiceStepLog(
    val stepNumber: Int,
    val actionLabel: String,
    val detail: String,
    val usedAi: Boolean,
    val timestamp: Long = System.currentTimeMillis()
)

data class VoiceTaskRecord(
    val id: String = UUID.randomUUID().toString(),
    val command: String,
    val succeeded: Boolean,
    val summary: String,
    val fullAnswer: String = "",
    val usedAi: Boolean,
    val steps: List<VoiceStepLog>,
    val durationMs: Long,
    val createdAt: Long = System.currentTimeMillis()
)

data class VoiceAgentSnapshot(
    val isServiceRunning: Boolean = false,
    val isAccessibilityEnabled: Boolean = false,
    val phase: AgentPhase = AgentPhase.IDLE,
    val liveTranscript: String = "",
    val activeCommand: String = "",
    val statusText: String = "",
    val currentStep: Int = 0,
    val maxSteps: Int = 14,
    val lastReply: String = "",
    val lastFullAnswer: String = "",
    val memoryPreview: String = "",
    val errorMessage: String = "",
    val activeSteps: List<VoiceStepLog> = emptyList(),
    val activeModelLabel: String = "gemini-4-hydrogen"
)

object VoiceAgentStateBus {
    private val _state = MutableStateFlow(VoiceAgentSnapshot())
    val state: StateFlow<VoiceAgentSnapshot> = _state.asStateFlow()

    fun setServiceRunning(running: Boolean, errorMessage: String = "") {
        _state.update {
            it.copy(
                isServiceRunning = running,
                errorMessage = if (running) "" else errorMessage,
                phase = if (!running && (it.phase == AgentPhase.LISTENING)) AgentPhase.IDLE else it.phase,
                statusText = if (!running && errorMessage.isNotBlank()) errorMessage else it.statusText
            )
        }
    }

    fun setAccessibilityEnabled(enabled: Boolean) {
        _state.update { it.copy(isAccessibilityEnabled = enabled) }
    }

    fun setListening(partialText: String = "") {
        _state.update {
            it.copy(
                phase = AgentPhase.LISTENING,
                liveTranscript = partialText,
                statusText = if (partialText.isBlank()) "بسمعك دلوقتي..." else partialText,
                errorMessage = ""
            )
        }
    }

    fun beginCommand(command: String, maxSteps: Int) {
        _state.update {
            it.copy(
                phase = AgentPhase.THINKING,
                liveTranscript = command,
                activeCommand = command,
                statusText = "بفهم طلبك...",
                currentStep = 0,
                maxSteps = maxSteps,
                lastReply = "",
                lastFullAnswer = "",
                memoryPreview = "",
                errorMessage = "",
                activeSteps = emptyList()
            )
        }
    }

    fun updateMemory(memoryNote: String) {
        if (memoryNote.isBlank()) return
        _state.update { it.copy(memoryPreview = memoryNote) }
    }

    fun recordStep(step: VoiceStepLog, statusText: String, phase: AgentPhase = AgentPhase.ACTING) {
        _state.update {
            it.copy(
                phase = phase,
                currentStep = step.stepNumber,
                statusText = statusText,
                activeSteps = (it.activeSteps + step).takeLast(25)
            )
        }
    }

    fun setThinking(statusText: String, stepNumber: Int) {
        _state.update {
            it.copy(
                phase = AgentPhase.THINKING,
                currentStep = stepNumber,
                statusText = statusText
            )
        }
    }

    fun setSpeaking(text: String) {
        _state.update {
            it.copy(
                phase = AgentPhase.SPEAKING,
                statusText = text.take(100)
            )
        }
    }

    fun finishSuccess(reply: String, fullAnswer: String = "") {
        val cleanFull = fullAnswer.trim()
        val shortReply = reply.trim().ifBlank {
            if (cleanFull.length > 90) cleanFull.take(90) + "..." else cleanFull.ifBlank { "تمام، خلصت!" }
        }
        _state.update {
            it.copy(
                phase = AgentPhase.DONE,
                statusText = shortReply,
                lastReply = shortReply,
                lastFullAnswer = cleanFull,
                errorMessage = ""
            )
        }
    }

    fun finishError(message: String) {
        _state.update {
            it.copy(
                phase = AgentPhase.ERROR,
                statusText = message,
                errorMessage = message
            )
        }
    }

    fun clearFullAnswer() {
        _state.update { it.copy(lastFullAnswer = "") }
    }

    fun resetToIdle() {
        _state.update {
            it.copy(
                phase = AgentPhase.IDLE,
                statusText = "",
                liveTranscript = ""
            )
        }
    }
}
