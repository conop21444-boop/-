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

enum class EyeAction(val labelArabic: String) {
    LIKE_DOUBLE_TAP("لايك"),
    NEXT_VIDEO("الفيديو التالي"),
    PREVIOUS_VIDEO("الفيديو السابق"),
    YOUTUBE_TOGGLE_QUALITY("تبديل جودة يوتيوب")
}

data class EyeControlSnapshot(
    val isRunning: Boolean = false,
    val isAccessibilityEnabled: Boolean = false,
    val faceDetected: Boolean = false,
    val leftEyeClosed: Boolean = false,
    val rightEyeClosed: Boolean = false,
    val blinkCount: Int = 0,
    val lastAction: EyeAction? = null,
    val lastActionLabel: String = "",
    val lastActionAtMs: Long = 0L,
    val errorMessage: String = "",
    val leftBlinkScore: Float = 0f,
    val rightBlinkScore: Float = 0f,
    val fps: Int = 0,
    val usingGpu: Boolean = false,
    val isYouTubeForeground: Boolean = false,
    val youtubeQualityLow: Boolean = false
)

object EyeControlStateBus {
    private val _state = MutableStateFlow(EyeControlSnapshot())
    val state: StateFlow<EyeControlSnapshot> = _state.asStateFlow()

    fun setAccessibilityEnabled(enabled: Boolean) {
        _state.value = _state.value.copy(isAccessibilityEnabled = enabled)
    }

    fun setRunning(running: Boolean, errorMessage: String = "", usingGpu: Boolean = false) {
        _state.value = _state.value.copy(
            isRunning = running,
            faceDetected = if (running) _state.value.faceDetected else false,
            leftEyeClosed = if (running) _state.value.leftEyeClosed else false,
            rightEyeClosed = if (running) _state.value.rightEyeClosed else false,
            blinkCount = 0,
            fps = if (running) _state.value.fps else 0,
            usingGpu = if (running) usingGpu else false,
            errorMessage = errorMessage
        )
    }

    fun setDelegateMode(usingGpu: Boolean) {
        _state.value = _state.value.copy(usingGpu = usingGpu)
    }

    fun setYouTubeForeground(inYouTube: Boolean) {
        if (_state.value.isYouTubeForeground == inYouTube) return
        _state.value = _state.value.copy(isYouTubeForeground = inYouTube)
    }

    fun setYouTubeQualityLow(isLow: Boolean) {
        _state.value = _state.value.copy(youtubeQualityLow = isLow)
    }

    fun updateLive(
        faceDetected: Boolean,
        leftEyeClosed: Boolean,
        rightEyeClosed: Boolean,
        blinkCount: Int,
        leftBlinkScore: Float,
        rightBlinkScore: Float,
        fps: Int
    ) {
        _state.value = _state.value.copy(
            faceDetected = faceDetected,
            leftEyeClosed = leftEyeClosed,
            rightEyeClosed = rightEyeClosed,
            blinkCount = blinkCount,
            leftBlinkScore = leftBlinkScore,
            rightBlinkScore = rightBlinkScore,
            fps = fps
        )
    }

    fun recordAction(
        action: EyeAction,
        customLabel: String = action.labelArabic,
        timestampMs: Long = System.currentTimeMillis()
    ) {
        _state.value = _state.value.copy(
            lastAction = action,
            lastActionLabel = customLabel,
            lastActionAtMs = timestampMs
        )
    }

    fun setError(message: String) {
        _state.value = _state.value.copy(errorMessage = message)
    }
}
