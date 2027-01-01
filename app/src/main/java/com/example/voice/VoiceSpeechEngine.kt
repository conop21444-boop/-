package com.example.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale

private const val TAG = "VoiceSpeechEngine"

/**
 * Wraps Android SpeechRecognizer (Egyptian Arabic ar-EG) and enhanced Arabic TextToSpeech:
 * - Generation-tagged utterance IDs prevent cancelled QUEUE_FLUSH utterances from firing new callbacks.
 * - Pending first-speech queue ensures replies spoken right after cold launch are not dropped.
 * - Counts only utterances that returned TextToSpeech.SUCCESS.
 * - Micro-gap after stopping TTS prevents SpeechRecognizer from capturing the tail of its own voice.
 */
class VoiceSpeechEngine(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var isListening = false
    private var isSpeakingNow = false
    private var currentTone = "deep"
    @Volatile
    private var isReleased = false

    private var speakGeneration = 0L
    private var activeSpeakOnStart: (() -> Unit)? = null
    private var activeSpeakOnComplete: (() -> Unit)? = null
    private var pendingUtteranceCount = 0
    private var pendingInitialSpeak: (() -> Unit)? = null
    private var delayedListenRunnable: Runnable? = null

    init {
        initTts()
    }

    private fun initTts() {
        runCatching {
            tts = TextToSpeech(context.applicationContext) { status ->
                if (isReleased) return@TextToSpeech
                if (status == TextToSpeech.SUCCESS) {
                    val engine = tts ?: return@TextToSpeech
                    val egLocale = Locale("ar", "EG")
                    val res = engine.setLanguage(egLocale)
                    if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                        engine.setLanguage(Locale("ar"))
                    }
                    runCatching {
                        val arabicVoices = engine.voices
                            ?.filter { it.locale.language == "ar" }
                            .orEmpty()
                        val bestVoice = arabicVoices
                            .sortedWith(
                                compareByDescending<android.speech.tts.Voice> { it.locale.country == "EG" }
                                    .thenByDescending { it.quality }
                                    .thenBy { it.isNetworkConnectionRequired }
                            )
                            .firstOrNull()
                        if (bestVoice != null) {
                            engine.voice = bestVoice
                        }
                    }
                    applyTone(currentTone)
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            if (isReleased) return
                            mainHandler.post {
                                if (!matchesCurrentGeneration(utteranceId)) return@post
                                isSpeakingNow = true
                                val cb = activeSpeakOnStart
                                activeSpeakOnStart = null
                                cb?.invoke()
                            }
                        }

                        override fun onDone(utteranceId: String?) {
                            handleUtteranceFinished(utteranceId)
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            handleUtteranceFinished(utteranceId)
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            handleUtteranceFinished(utteranceId)
                        }

                        override fun onStop(utteranceId: String?, interrupted: Boolean) {
                            if (interrupted) return
                            handleUtteranceFinished(utteranceId)
                        }
                    })
                    ttsReady = true
                    mainHandler.post {
                        val deferred = pendingInitialSpeak
                        pendingInitialSpeak = null
                        deferred?.invoke()
                    }
                }
            }
        }
    }

    private fun matchesCurrentGeneration(utteranceId: String?): Boolean {
        if (utteranceId.isNullOrBlank()) return false
        return utteranceId.startsWith("sayd_${speakGeneration}_")
    }

    private fun handleUtteranceFinished(utteranceId: String?) {
        if (isReleased) return
        mainHandler.post {
            if (!matchesCurrentGeneration(utteranceId)) return@post
            pendingUtteranceCount = (pendingUtteranceCount - 1).coerceAtLeast(0)
            if (pendingUtteranceCount == 0) {
                isSpeakingNow = false
                activeSpeakOnStart = null
                val cb = activeSpeakOnComplete
                activeSpeakOnComplete = null
                cb?.invoke()
            }
        }
    }

    fun applyTone(tone: String) {
        currentTone = tone
        mainHandler.post {
            val engine = tts ?: return@post
            when (tone) {
                "deep" -> {
                    engine.setPitch(0.92f)
                    engine.setSpeechRate(1.06f)
                }
                "fast" -> {
                    engine.setPitch(1.0f)
                    engine.setSpeechRate(1.22f)
                }
                else -> {
                    engine.setPitch(1.0f)
                    engine.setSpeechRate(1.08f)
                }
            }
        }
    }

    fun startListening(
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        if (isReleased) return
        mainHandler.post {
            if (isReleased) return@post
            delayedListenRunnable?.let { mainHandler.removeCallbacks(it) }
            val wasSpeaking = isSpeakingNow || pendingUtteranceCount > 0
            stopSpeakingInternal()

            val launchBlock = Runnable {
                beginRecognizerSession(onPartial, onFinal, onError)
            }
            if (wasSpeaking) {
                delayedListenRunnable = launchBlock
                mainHandler.postDelayed(launchBlock, 160L)
            } else {
                launchBlock.run()
            }
        }
    }

    private fun beginRecognizerSession(
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        if (isReleased) return
        delayedListenRunnable = null

        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onError("التعرف على الصوت غير متاح على الجهاز. تأكد من تفعيل تطبيق جوجل الصوتي.")
            return
        }

        destroyRecognizerInternal()
        val sr = runCatching { SpeechRecognizer.createSpeechRecognizer(context) }.getOrNull()
        if (sr == null) {
            onError("تعذّر تشغيل الميكروفون حالياً. جرّب تاني.")
            return
        }

        recognizer = sr
        isListening = true

        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (!isReleased && isListening) onPartial("")
            }

            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}

            override fun onError(error: Int) {
                if (!isListening && recognizer !== sr) return
                isListening = false
                val msg = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH -> "مسمعتش كلام واضح. جرّب تقول أمرك تاني."
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "الوقت خلص من غير ما أسمع صوت."
                    SpeechRecognizer.ERROR_AUDIO -> "في مشكلة في الميكروفون."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "لازم تسمح بصلاحية الميكروفون الأول."
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                        "التعرف الصوتي محتاج إنترنت أو تنزيل حزمة اللغة العربية."
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "الميكروفون مشغول لحظة، اضغط تاني."
                    else -> "تعذّر سماع الأمر ($error)."
                }
                destroyRecognizerInternal()
                if (!isReleased) onError(msg)
            }

            override fun onResults(results: Bundle?) {
                isListening = false
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val best = matches?.firstOrNull()?.trim().orEmpty()
                destroyRecognizerInternal()
                if (isReleased) return
                if (best.isBlank()) {
                    onError("مسمعتش كلام واضح. جرّب تاني.")
                } else {
                    onFinal(best)
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (partial.isNotBlank() && !isReleased && isListening) {
                    onPartial(partial)
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-EG")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ar-EG")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1400L)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        }

        runCatching { sr.startListening(intent) }.onFailure { e ->
            Log.e(TAG, "Failed to start listening", e)
            isListening = false
            destroyRecognizerInternal()
            if (!isReleased) {
                onError("تعذّر فتح الميكروفون: ${e.localizedMessage ?: "خطأ"}")
            }
        }
    }

    fun stopListening() {
        mainHandler.post {
            delayedListenRunnable?.let { mainHandler.removeCallbacks(it) }
            delayedListenRunnable = null
            if (isListening) {
                isListening = false
                runCatching { recognizer?.stopListening() }
            }
        }
    }

    fun cancelListening() {
        mainHandler.post {
            delayedListenRunnable?.let { mainHandler.removeCallbacks(it) }
            delayedListenRunnable = null
            isListening = false
            destroyRecognizerInternal()
        }
    }

    fun speak(
        text: String,
        queueAdd: Boolean = false,
        onStart: (() -> Unit)? = null,
        onComplete: (() -> Unit)? = null
    ) {
        val clean = text.trim()
        if (clean.isBlank() || isReleased) {
            onComplete?.invoke()
            return
        }
        mainHandler.post {
            if (isReleased) {
                onComplete?.invoke()
                return@post
            }
            if (!ttsReady) {
                pendingInitialSpeak = {
                    speak(clean, queueAdd, onStart, onComplete)
                }
                return@post
            }

            if (!queueAdd) {
                speakGeneration++
                pendingUtteranceCount = 0
                isSpeakingNow = false
            }
            val gen = speakGeneration
            activeSpeakOnStart = onStart
            activeSpeakOnComplete = onComplete

            val maxChunk = 1200
            val parts = buildList {
                var offset = 0
                while (offset < clean.length) {
                    val end = (offset + maxChunk).coerceAtMost(clean.length)
                    add(clean.substring(offset, end))
                    offset = end
                }
            }

            var queuedOk = 0
            parts.forEachIndexed { idx, part ->
                val mode = if (idx == 0 && !queueAdd) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                val id = "sayd_${gen}_$idx"
                val code = runCatching {
                    tts?.speak(part, mode, null, id) ?: TextToSpeech.ERROR
                }.getOrDefault(TextToSpeech.ERROR)
                if (code == TextToSpeech.SUCCESS) {
                    queuedOk++
                }
            }

            pendingUtteranceCount += queuedOk
            if (queuedOk == 0 && pendingUtteranceCount == 0) {
                isSpeakingNow = false
                activeSpeakOnStart = null
                activeSpeakOnComplete = null
                onComplete?.invoke()
            }
        }
    }

    fun stopSpeaking() {
        mainHandler.post { stopSpeakingInternal() }
    }

    private fun stopSpeakingInternal() {
        pendingInitialSpeak = null
        speakGeneration++
        pendingUtteranceCount = 0
        isSpeakingNow = false
        activeSpeakOnComplete = null
        activeSpeakOnStart = null
        runCatching { tts?.stop() }
    }

    private fun destroyRecognizerInternal() {
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
        recognizer = null
    }

    fun release() {
        isReleased = true
        mainHandler.post {
            delayedListenRunnable?.let { mainHandler.removeCallbacks(it) }
            delayedListenRunnable = null
            isListening = false
            stopSpeakingInternal()
            destroyRecognizerInternal()
            runCatching { tts?.shutdown() }
            tts = null
            ttsReady = false
        }
    }
}
