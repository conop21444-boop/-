package com.example.eye

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class EyeSensitivity(val labelArabic: String) {
    STRICT("دقيق"),
    BALANCED("متوازن"),
    EASY("سهل");

    companion object {
        fun fromName(raw: String): EyeSensitivity =
            entries.firstOrNull { it.name == raw } ?: BALANCED
    }
}

enum class EyeGazeDirection(val labelArabic: String) {
    NONE("غير مرصود"),
    CENTER("وسط"),
    DOWN("تحت"),
    UP("فوق")
}

enum class EyeAction(val labelArabic: String) {
    LIKE_DOUBLE_TAP("لايك"),
    NEXT_VIDEO("الفيديو التالي"),
    PREVIOUS_VIDEO("الفيديو السابق")
}

data class EyeControlSnapshot(
    val isRunning: Boolean = false,
    val isAccessibilityEnabled: Boolean = false,
    val faceDetected: Boolean = false,
    val leftEyeClosed: Boolean = false,
    val rightEyeClosed: Boolean = false,
    val rightGaze: EyeGazeDirection = EyeGazeDirection.NONE,
    val blinkCount: Int = 0,
    val lastAction: EyeAction? = null,
    val lastActionLabel: String = "",
    val lastActionAtMs: Long = 0L,
    val errorMessage: String = "",
    val leftBlinkScore: Float = 0f,
    val rightBlinkScore: Float = 0f,
    val rightDownScore: Float = 0f,
    val rightUpScore: Float = 0f
)

object EyeControlStateBus {
    private val _state = MutableStateFlow(EyeControlSnapshot())
    val state: StateFlow<EyeControlSnapshot> = _state.asStateFlow()

    fun setAccessibilityEnabled(enabled: Boolean) {
        _state.value = _state.value.copy(isAccessibilityEnabled = enabled)
    }

    fun setRunning(running: Boolean, errorMessage: String = "") {
        _state.value = _state.value.copy(
            isRunning = running,
            faceDetected = if (running) _state.value.faceDetected else false,
            leftEyeClosed = if (running) _state.value.leftEyeClosed else false,
            rightEyeClosed = if (running) _state.value.rightEyeClosed else false,
            rightGaze = if (running) _state.value.rightGaze else EyeGazeDirection.NONE,
            blinkCount = 0,
            errorMessage = errorMessage
        )
    }

    fun updateLive(
        faceDetected: Boolean,
        leftEyeClosed: Boolean,
        rightEyeClosed: Boolean,
        rightGaze: EyeGazeDirection,
        blinkCount: Int,
        leftBlinkScore: Float,
        rightBlinkScore: Float,
        rightDownScore: Float,
        rightUpScore: Float
    ) {
        _state.value = _state.value.copy(
            faceDetected = faceDetected,
            leftEyeClosed = leftEyeClosed,
            rightEyeClosed = rightEyeClosed,
            rightGaze = rightGaze,
            blinkCount = blinkCount,
            leftBlinkScore = leftBlinkScore,
            rightBlinkScore = rightBlinkScore,
            rightDownScore = rightDownScore,
            rightUpScore = rightUpScore
        )
    }

    fun recordAction(action: EyeAction, timestampMs: Long = System.currentTimeMillis()) {
        _state.value = _state.value.copy(
            lastAction = action,
            lastActionLabel = action.labelArabic,
            lastActionAtMs = timestampMs
        )
    }

    fun setError(message: String) {
        _state.value = _state.value.copy(errorMessage = message)
    }
}
