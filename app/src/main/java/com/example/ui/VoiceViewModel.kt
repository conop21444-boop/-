package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.CloudUserProfile
import com.example.data.SaydSettings
import com.example.voice.VoiceAgentRuntime
import com.example.voice.VoiceAgentSnapshot
import com.example.voice.VoiceAgentStateBus
import com.example.voice.VoiceTaskRecord
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class VoiceViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val settingsRepository = VoiceAgentRuntime.settingsRepository(appContext)
    private val historyRepository = VoiceAgentRuntime.historyRepository(appContext)
    private val cloudRepository = VoiceAgentRuntime.cloudRepository(appContext)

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

    val cloudProfile: StateFlow<CloudUserProfile?> = cloudRepository.observeUserProfile()
        .catch { error ->
            val fsErr = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (fsErr == null && error is CancellationException) throw error
            emit(null)
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = null
        )

    val verifiedReferrals: StateFlow<Int> = cloudRepository.observeVerifiedReferralCount()
        .catch { error ->
            val fsErr = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (fsErr == null && error is CancellationException) throw error
            emit(0)
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = 0
        )

    private val _redeemMessage = MutableStateFlow("")
    val redeemMessage: StateFlow<String> = _redeemMessage.asStateFlow()

    private val _redeemSuccess = MutableStateFlow<Boolean?>(null)
    val redeemSuccess: StateFlow<Boolean?> = _redeemSuccess.asStateFlow()

    private val _isRedeeming = MutableStateFlow(false)
    val isRedeeming: StateFlow<Boolean> = _isRedeeming.asStateFlow()

    val agentState: StateFlow<VoiceAgentSnapshot> = VoiceAgentStateBus.state

    init {
        viewModelScope.launch {
            cloudRepository.ensureUserProfile()
        }
    }

    fun refreshCloudProfile() {
        viewModelScope.launch {
            cloudRepository.ensureUserProfile()
        }
    }

    fun redeemFriendCode(rawCode: String) {
        if (_isRedeeming.value) return
        viewModelScope.launch {
            _isRedeeming.value = true
            _redeemMessage.value = ""
            _redeemSuccess.value = null
            cloudRepository.redeemFriendCode(rawCode).fold(
                onSuccess = { msg ->
                    _redeemSuccess.value = true
                    _redeemMessage.value = msg
                },
                onFailure = { err ->
                    _redeemSuccess.value = false
                    _redeemMessage.value = err.message ?: "تعذّر تأكيد الكود حالياً."
                }
            )
            _isRedeeming.value = false
        }
    }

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
