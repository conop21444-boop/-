package com.example.service

import com.example.data.DisplayDialect
import com.example.data.TranslatedWord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

const val TOAST_DISPLAY_DURATION_MS = 5000L

data class OverlayWordTag(
    val id: Long,
    val word: TranslatedWord,
    val addedAtMs: Long = System.currentTimeMillis()
)

data class OverlayRuntimeState(
    val isRunning: Boolean = false,
    val isPaused: Boolean = false,
    val isPanelOpen: Boolean = false,
    val displayDialect: DisplayDialect = DisplayDialect.BALADI,
    val rmsNormalized: Float = 0f,
    val lastRmsValue: Int = 0,
    val lastPeakValue: Int = 0,
    val chunksSent: Int = 0,
    val chunksSkippedSilence: Int = 0,
    val lastReplySummary: String = "",
    val captureFormatLabel: String = "",
    val speechDetected: Boolean = false,
    val isTranslating: Boolean = false,
    val statusText: String = "",
    val lastError: String? = null,
    val videoSessionNumber: Int = 1,
    val detectedTopic: String = "",
    val toastTags: List<OverlayWordTag> = emptyList(),
    val sessionWords: List<OverlayWordTag> = emptyList()
)

object OverlayStateBus {
    private val nextTagId = AtomicLong(1L)

    private val _state = MutableStateFlow(OverlayRuntimeState())
    val state: StateFlow<OverlayRuntimeState> = _state.asStateFlow()

    fun update(transform: (OverlayRuntimeState) -> OverlayRuntimeState) {
        _state.update(transform)
    }

    fun addWordsForCurrentVideo(words: List<TranslatedWord>, nowMs: Long = System.currentTimeMillis()) {
        if (words.isEmpty()) return
        _state.update { current ->
            val existingSessionKeys = current.sessionWords
                .map { it.word.englishWord.lowercase() }
                .toMutableSet()
            val newForSession = mutableListOf<OverlayWordTag>()
            for (word in words) {
                val key = word.englishWord.lowercase()
                if (existingSessionKeys.add(key)) {
                    newForSession.add(
                        OverlayWordTag(
                            id = nextTagId.getAndIncrement(),
                            word = word,
                            addedAtMs = nowMs
                        )
                    )
                }
            }
            if (newForSession.isEmpty()) return@update current

            // Keep toast compact (up to 3 newest visible for 5 seconds), while circle panel keeps ALL terms of this video
            val updatedToasts = (newForSession + current.toastTags).take(3)
            val updatedSession = newForSession + current.sessionWords
            current.copy(
                toastTags = updatedToasts,
                sessionWords = updatedSession,
                lastError = null
            )
        }
    }

    fun expireOldToasts(nowMs: Long = System.currentTimeMillis()) {
        val cutoff = nowMs - TOAST_DISPLAY_DURATION_MS
        _state.update { current ->
            val remaining = current.toastTags.filter { it.addedAtMs >= cutoff }
            if (remaining.size == current.toastTags.size) current
            else current.copy(toastTags = remaining)
        }
    }

    fun dismissToast(id: Long) {
        _state.update { current ->
            current.copy(toastTags = current.toastTags.filterNot { it.id == id })
        }
    }

    fun startNewVideoSession() {
        _state.update { current ->
            if (current.sessionWords.isEmpty() && current.toastTags.isEmpty()) {
                return@update current
            }
            current.copy(
                videoSessionNumber = current.videoSessionNumber + 1,
                detectedTopic = "",
                toastTags = emptyList(),
                sessionWords = emptyList(),
                lastError = null
            )
        }
    }

    fun setPanelOpen(open: Boolean) {
        _state.update { it.copy(isPanelOpen = open) }
    }

    fun togglePanelOpen() {
        _state.update { it.copy(isPanelOpen = !it.isPanelOpen) }
    }

    fun toggleDialect() {
        _state.update { it.copy(displayDialect = it.displayDialect.toggle()) }
    }

    fun resetStopped() {
        _state.update {
            it.copy(
                isRunning = false,
                isPaused = false,
                isPanelOpen = false,
                rmsNormalized = 0f,
                lastRmsValue = 0,
                lastPeakValue = 0,
                chunksSent = 0,
                chunksSkippedSilence = 0,
                lastReplySummary = "",
                captureFormatLabel = "",
                speechDetected = false,
                isTranslating = false,
                toastTags = emptyList(),
                detectedTopic = "",
                statusText = ""
            )
        }
    }
}
