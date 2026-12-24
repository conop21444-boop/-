package com.example.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class HuntButtonVisualState {
    IDLE,
    CAPTURING,
    WATCHING,
    PROCESSING,
    SUCCESS_HIGH,
    SUCCESS_AMBIGUOUS,
    ERROR
}

data class ServiceSnapshot(
    val isRunning: Boolean = false,
    val buttonState: HuntButtonVisualState = HuntButtonVisualState.IDLE,
    val burstProgress: String = "",
    val statusText: String = "",
    val errorMessage: String = "",
    val lastHuntId: Long? = null
)

object ServiceStateBus {
    private val _state = MutableStateFlow(ServiceSnapshot())
    val state: StateFlow<ServiceSnapshot> = _state.asStateFlow()

    fun setRunning(running: Boolean, statusText: String = "", errorMessage: String = "") {
        _state.value = _state.value.copy(
            isRunning = running,
            buttonState = HuntButtonVisualState.IDLE,
            burstProgress = "",
            statusText = statusText,
            errorMessage = errorMessage
        )
    }

    fun setButtonState(
        visualState: HuntButtonVisualState,
        burstProgress: String = "",
        statusText: String = "",
        lastHuntId: Long? = _state.value.lastHuntId
    ) {
        _state.value = _state.value.copy(
            buttonState = visualState,
            burstProgress = burstProgress,
            statusText = statusText,
            lastHuntId = lastHuntId
        )
    }
}
