package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.SaydSettings
import com.example.voice.VoiceAgentRuntime
import com.example.voice.VoiceAgentSnapshot
import com.example.voice.VoiceAgentStateBus
import com.example.voice.VoiceTaskRecord
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class VoiceViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val settingsRepository = VoiceAgentRuntime.settingsRepository(appContext)
    private val historyRepository = VoiceAgentRuntime.historyRepository(appContext)

    val settings: StateFlow<SaydSettings> = settingsRepository.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = SaydSettings()
    )

    val history: StateFlow<List<VoiceTaskRecord>> = historyRepository.records.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = emptyList()
    )

    val agentState: StateFlow<VoiceAgentSnapshot> = VoiceAgentStateBus.state

    fun toggleInAppListening() = VoiceAgentRuntime.toggleListening(appContext)
    fun runCommand(command: String) = VoiceAgentRuntime.runCommand(appContext, command)
    fun stopActiveTask() = VoiceAgentRuntime.cancelActiveTask(appContext)
    fun speak(text: String) = VoiceAgentRuntime.speak(appContext, text)
    fun stopSpeaking() = VoiceAgentRuntime.stopSpeaking(appContext)
    fun clearFullAnswer() = VoiceAgentStateBus.clearFullAnswer()

    fun setSpeakReplies(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setSpeakReplies(enabled) }
    }

    fun setContinuousConversation(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setContinuousConversation(enabled) }
    }

    fun setAssistantStyle(style: String) {
        viewModelScope.launch { settingsRepository.setAssistantStyle(style) }
    }

    fun setVoiceTone(tone: String) {
        viewModelScope.launch { settingsRepository.setVoiceTone(tone) }
    }

    fun previewVoice() {
        val current = settings.value
        VoiceAgentRuntime.previewVoice(
            context = appContext,
            tone = current.voiceTone,
            jarvisStyle = current.assistantStyle == "jarvis"
        )
    }

    fun setMaxAgentSteps(steps: Int) {
        viewModelScope.launch { settingsRepository.setMaxAgentSteps(steps) }
    }

    fun setOrbSizeDp(sizeDp: Int) {
        viewModelScope.launch { settingsRepository.setOrbSizeDp(sizeDp) }
    }

    fun setOrbOpacity(opacity: Float) {
        viewModelScope.launch { settingsRepository.setOrbOpacity(opacity) }
    }

    fun setThemeMode(mode: String) {
        viewModelScope.launch { settingsRepository.setThemeMode(mode) }
    }

    fun deleteHistoryItem(id: String) {
        viewModelScope.launch { historyRepository.deleteRecord(id) }
    }

    fun clearHistory() {
        viewModelScope.launch { historyRepository.clearAll() }
    }
}
