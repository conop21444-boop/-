package com.example.voice

import android.content.Context
import com.example.data.SettingsRepository
import com.example.data.VoiceHistoryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Process-wide singleton runtime ensuring the in-app UI, floating orb, and notification
 * ALL share ONE SpeechEngine and ONE VoiceAgentOrchestrator — plus live voice tone sync
 * and optional two-way continuous conversation loop!
 */
object VoiceAgentRuntime {

    @Volatile
    private var holder: RuntimeHolder? = null

    private class RuntimeHolder(appContext: Context) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val settingsRepository = SettingsRepository(appContext)
        val historyRepository = VoiceHistoryRepository(appContext)
        val speechEngine = VoiceSpeechEngine(appContext)
        val orchestrator = VoiceAgentOrchestrator(
            context = appContext,
            scope = scope,
            settingsRepository = settingsRepository,
            historyRepository = historyRepository,
            onSpeak = { text, autoListenAfter ->
                speakInternal(appContext, text, autoListenAfter)
            },
            onStopSpeak = { speechEngine.stopSpeaking() }
        )

        init {
            scope.launch {
                settingsRepository.settings.collectLatest { s ->
                    speechEngine.applyTone(s.voiceTone)
                }
            }
        }
    }

    private fun ensure(context: Context): RuntimeHolder {
        return holder ?: synchronized(this) {
            holder ?: RuntimeHolder(context.applicationContext).also { holder = it }
        }
    }

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private fun speakInternal(context: Context, text: String, autoListenAfter: Boolean) {
        val rt = ensure(context)
        rt.speechEngine.speak(
            text = text,
            onStart = {
                if (VoiceAgentStateBus.state.value.phase == AgentPhase.IDLE ||
                    VoiceAgentStateBus.state.value.phase == AgentPhase.DONE ||
                    VoiceAgentStateBus.state.value.phase == AgentPhase.ERROR
                ) {
                    VoiceAgentStateBus.setSpeaking(text)
                }
            },
            onComplete = {
                if (autoListenAfter) {
                    mainHandler.postDelayed({
                        val currentPhase = VoiceAgentStateBus.state.value.phase
                        if (currentPhase == AgentPhase.SPEAKING ||
                            currentPhase == AgentPhase.IDLE ||
                            currentPhase == AgentPhase.DONE
                        ) {
                            startListening(context)
                        }
                    }, 260L)
                } else if (VoiceAgentStateBus.state.value.phase == AgentPhase.SPEAKING) {
                    VoiceAgentStateBus.resetToIdle()
                }
            }
        )
    }

    fun settingsRepository(context: Context): SettingsRepository = ensure(context).settingsRepository
    fun historyRepository(context: Context): VoiceHistoryRepository = ensure(context).historyRepository

    fun toggleListening(context: Context) {
        val rt = ensure(context)
        when (VoiceAgentStateBus.state.value.phase) {
            AgentPhase.LISTENING -> rt.speechEngine.stopListening()
            AgentPhase.SPEAKING -> {
                rt.speechEngine.stopSpeaking()
                VoiceAgentStateBus.resetToIdle()
            }
            AgentPhase.THINKING, AgentPhase.ACTING -> {
                rt.speechEngine.cancelListening()
                rt.orchestrator.cancelActiveTask("تم إيقاف الأمر.")
            }
            else -> startListening(context)
        }
    }

    fun startListening(context: Context) {
        val rt = ensure(context)
        rt.orchestrator.cancelActiveTask()
        VoiceAgentStateBus.setListening()
        rt.speechEngine.startListening(
            onPartial = { partial -> VoiceAgentStateBus.setListening(partial) },
            onFinal = { text -> rt.orchestrator.runCommand(text) },
            onError = { err -> VoiceAgentStateBus.finishError(err) }
        )
    }

    fun runCommand(context: Context, command: String) {
        val rt = ensure(context)
        rt.speechEngine.cancelListening()
        rt.orchestrator.runCommand(command)
    }

    fun cancelActiveTask(context: Context, reason: String = "تم إيقاف الأمر.") {
        val rt = ensure(context)
        rt.speechEngine.cancelListening()
        rt.orchestrator.cancelActiveTask(reason)
    }

    fun speak(context: Context, text: String) {
        speakInternal(context, text, autoListenAfter = false)
    }

    fun stopSpeaking(context: Context) {
        ensure(context).speechEngine.stopSpeaking()
        if (VoiceAgentStateBus.state.value.phase == AgentPhase.SPEAKING) {
            VoiceAgentStateBus.resetToIdle()
        }
    }

    fun previewVoice(context: Context, tone: String, jarvisStyle: Boolean) {
        val rt = ensure(context)
        rt.speechEngine.applyTone(tone)
        val sample = if (jarvisStyle) {
            "أهلاً بيك يا فندم، أنا صَيد، كل الأنظمة شغالة وجاهزة تحت أمرك."
        } else {
            "أهلاً بيك، الصوت شغال وجاهز لتنفيذ أوامرك."
        }
        speakInternal(context, sample, autoListenAfter = false)
    }
}
