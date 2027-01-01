package com.example.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.example.data.SaydCloudRepository
import com.example.data.SettingsRepository
import com.example.data.VoiceHistoryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Process-wide singleton runtime ensuring the in-app UI, floating orb, and notification
 * share ONE SpeechEngine, ONE GeminiNaturalTts player, and ONE VoiceAgentOrchestrator.
 */
object VoiceAgentRuntime {

    @Volatile
    private var holder: RuntimeHolder? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private class RuntimeHolder(appContext: Context) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val settingsRepository = SettingsRepository(appContext)
        val historyRepository = VoiceHistoryRepository(appContext)
        val cloudRepository = SaydCloudRepository(appContext)
        val speechEngine = VoiceSpeechEngine(appContext)
        val naturalTts = GeminiNaturalTts(scope)
        @Volatile
        var currentTone: String = "deep"

        val orchestrator = VoiceAgentOrchestrator(
            context = appContext,
            scope = scope,
            settingsRepository = settingsRepository,
            historyRepository = historyRepository,
            onSpeak = { text, autoListenAfter ->
                speakInternal(appContext, text, autoListenAfter)
            },
            onStopSpeak = {
                naturalTts.stop()
                speechEngine.stopSpeaking()
            },
            onCommandSaved = { record ->
                scope.launch(Dispatchers.IO) {
                    cloudRepository.syncCommandRecord(record)
                }
            }
        )

        init {
            scope.launch {
                settingsRepository.settings.collectLatest { s ->
                    currentTone = s.voiceTone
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

    private fun speakInternal(context: Context, text: String, autoListenAfter: Boolean) {
        val rt = ensure(context)
        val handleStart: () -> Unit = {
            val phase = VoiceAgentStateBus.state.value.phase
            if (phase == AgentPhase.IDLE || phase == AgentPhase.DONE || phase == AgentPhase.ERROR) {
                VoiceAgentStateBus.setSpeaking(text)
            }
        }
        val handleComplete: () -> Unit = {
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

        // Stop any previous speech immediately
        rt.naturalTts.stop()
        rt.speechEngine.stopSpeaking()

        // Try human-like Gemini TTS first; automatically fall back to local Android TTS if offline/unavailable
        rt.naturalTts.speak(
            text = text,
            tone = rt.currentTone,
            onStart = handleStart,
            onComplete = handleComplete,
            onFallbackToLocal = {
                rt.speechEngine.speak(
                    text = text,
                    onStart = handleStart,
                    onComplete = handleComplete
                )
            }
        )
    }

    fun settingsRepository(context: Context): SettingsRepository = ensure(context).settingsRepository
    fun historyRepository(context: Context): VoiceHistoryRepository = ensure(context).historyRepository
    fun cloudRepository(context: Context): SaydCloudRepository = ensure(context).cloudRepository

    fun toggleListening(context: Context) {
        val rt = ensure(context)
        when (VoiceAgentStateBus.state.value.phase) {
            AgentPhase.LISTENING -> rt.speechEngine.stopListening()
            AgentPhase.SPEAKING -> {
                rt.naturalTts.stop()
                rt.speechEngine.stopSpeaking()
                VoiceAgentStateBus.resetToIdle()
            }
            AgentPhase.THINKING, AgentPhase.ACTING -> {
                rt.naturalTts.stop()
                rt.speechEngine.cancelListening()
                rt.orchestrator.cancelActiveTask("تم إيقاف الأمر.")
            }
            else -> startListening(context)
        }
    }

    fun startListening(context: Context) {
        val rt = ensure(context)
        rt.naturalTts.stop()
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
        rt.naturalTts.stop()
        rt.speechEngine.cancelListening()
        rt.orchestrator.runCommand(command)
    }

    fun cancelActiveTask(context: Context, reason: String = "تم إيقاف الأمر.") {
        val rt = ensure(context)
        rt.naturalTts.stop()
        rt.speechEngine.cancelListening()
        rt.orchestrator.cancelActiveTask(reason)
    }

    fun speak(context: Context, text: String) {
        speakInternal(context, text, autoListenAfter = false)
    }

    fun stopSpeaking(context: Context) {
        val rt = ensure(context)
        rt.naturalTts.stop()
        rt.speechEngine.stopSpeaking()
        if (VoiceAgentStateBus.state.value.phase == AgentPhase.SPEAKING) {
            VoiceAgentStateBus.resetToIdle()
        }
    }

    fun previewVoice(context: Context, tone: String, jarvisStyle: Boolean) {
        val rt = ensure(context)
        rt.currentTone = tone
        rt.speechEngine.applyTone(tone)
        val sample = if (jarvisStyle) {
            "أهلاً بيك يا فندم، أنا صَيد، صوتي دلوقتي طبيعي وجاهز تحت أمرك."
        } else {
            "أهلاً بيك، الصوت شغال وجاهز لتنفيذ أوامرك."
        }
        speakInternal(context, sample, autoListenAfter = false)
    }
}
