package com.example.service

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.example.MainActivity
import com.example.R
import com.example.ai.GeminiTranslationService
import com.example.data.AppDatabase
import com.example.data.AppSettings
import com.example.data.SettingsRepository
import com.example.data.WordRepository
import com.example.data.WordSource
import com.example.media.AdaptiveNoiseFloor
import com.example.media.PcmWavEncoder
import com.google.firebase.FirebaseApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.Locale

private const val TAG = "CaptureOverlayService"
private const val CHANNEL_ID = "etkalem_capture_channel"
private const val NOTIFICATION_ID = 4102

// Adaptive speech endpointing tuned for Prime sentence accuracy & live sync
private const val FRAME_MS = 100L
private const val PRE_ROLL_FRAMES = 4 // ~400ms pre-roll protects opening consonants
private const val MIN_SPEECH_ACTIVE_MS = 250L
private const val MIN_UTTERANCE_BEFORE_PAUSE_SEND_MS = 1300L
private const val SHORT_PAUSE_THRESHOLD_UTTERANCE_MS = 2200L
private const val LONG_SILENCE_ENDPOINT_MS = 340L
private const val SNAPPY_SILENCE_ENDPOINT_MS = 220L
private const val MAX_UTTERANCE_MS = 3500L
private const val OVERLAP_FRAMES_ON_SPLIT = 3 // ~300ms overlap only when force-splitting fast speech
private const val FALSE_ALARM_SILENCE_MS = 500L
private const val MAX_CHUNK_AGE_MS = 7500L
private const val TERM_COOLDOWN_MS = 20_000L

private const val RMS_UI_THROTTLE_MS = 100L
private const val VIDEO_SWITCH_GAP_MS = 3200L

private data class AudioChunk(
    val sessionNum: Int,
    val wavBytes: ByteArray,
    val capturedAtMs: Long
)

class CaptureOverlayService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var wordRepository: WordRepository
    private lateinit var audioManager: AudioManager
    private val geminiService = GeminiTranslationService()
    private var overlayController: FloatingOverlayController? = null

    private var mediaProjection: MediaProjection? = null
    private var audioRecord: AudioRecord? = null
    private var captureJob: Job? = null
    private var translatorJob: Job? = null
    private var stateObserveJob: Job? = null
    private var settingsObserveJob: Job? = null
    private var toastExpiryJob: Job? = null
    private var activeChunkChannel: Channel<AudioChunk>? = null

    private val recentWordShownMs = ConcurrentHashMap<String, Long>()

    @Volatile
    private var currentSettings: AppSettings = AppSettings()

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.i(TAG, "MediaProjection stopped by system")
            stopServiceGracefully()
        }
    }

    override fun onCreate() {
        super.onCreate()
        try {
            if (FirebaseApp.getApps(this).isEmpty()) {
                FirebaseApp.initializeApp(this)
            }
        } catch (e: Exception) {
            Log.e(TAG, "FirebaseApp init failed", e)
        }

        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        settingsRepository = SettingsRepository(applicationContext)
        wordRepository = WordRepository(AppDatabase.getInstance(applicationContext).wordDao())
        createNotificationChannel()

        overlayController = FloatingOverlayController(
            context = this,
            onTogglePanel = { OverlayStateBus.togglePanelOpen() },
            onClosePanel = { OverlayStateBus.setPanelOpen(false) },
            onTogglePause = { togglePause() },
            onStopService = { stopServiceGracefully() },
            onToggleDialect = {
                OverlayStateBus.toggleDialect()
                val newDialect = OverlayStateBus.state.value.displayDialect
                serviceScope.launch { settingsRepository.setDefaultDialect(newDialect) }
            },
            onNewVideoSession = {
                recentWordShownMs.clear()
                OverlayStateBus.startNewVideoSession()
            },
            onDismissToast = { id -> OverlayStateBus.dismissToast(id) },
            onOpenApp = {
                val openIntent = Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                }
                startActivity(openIntent)
            }
        )

        settingsObserveJob = serviceScope.launch {
            settingsRepository.settings.collect { settings ->
                currentSettings = settings
                OverlayStateBus.update {
                    it.copy(displayDialect = settings.defaultDialect)
                }
            }
        }

        stateObserveJob = serviceScope.launch {
            OverlayStateBus.state.collect { state ->
                overlayController?.render(state)
            }
        }

        toastExpiryJob = serviceScope.launch {
            while (isActive) {
                delay(400L)
                OverlayStateBus.expireOldToasts()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> {
                setPaused(true)
                return START_NOT_STICKY
            }
            ACTION_RESUME -> {
                setPaused(false)
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                stopServiceGracefully()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_PROJECTION_CODE, Activity.RESULT_CANCELED)
                val projectionData: Intent? = getProjectionIntentExtra(intent)

                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    OverlayStateBus.update {
                        it.copy(
                            isRunning = false,
                            lastError = "التقاط صوت الفيديو الداخلي يتطلب أندرويد 10 أو أحدث."
                        )
                    }
                    stopSelf()
                    return START_NOT_STICKY
                }

                if (!startForegroundInternal()) {
                    OverlayStateBus.update {
                        it.copy(
                            isRunning = false,
                            lastError = "تعذر تشغيل الخدمة في الخلفية."
                        )
                    }
                    stopSelf()
                    return START_NOT_STICKY
                }

                if (!Settings.canDrawOverlays(this)) {
                    OverlayStateBus.update {
                        it.copy(
                            isRunning = false,
                            lastError = "فعّل صلاحية الظهور فوق التطبيقات."
                        )
                    }
                    stopServiceGracefully()
                    return START_NOT_STICKY
                }

                recentWordShownMs.clear()
                overlayController?.show()

                serviceScope.launch {
                    currentSettings = settingsRepository.settings.first()
                    val initial = OverlayRuntimeState(
                        isRunning = true,
                        isPaused = false,
                        isPanelOpen = false,
                        displayDialect = currentSettings.defaultDialect,
                        videoSessionNumber = 1,
                        statusText = getString(R.string.overlay_status_listening),
                        lastError = null
                    )
                    OverlayStateBus.update { initial }
                    overlayController?.render(initial)
                    startInternalAudioPipeline(resultCode, projectionData)
                }
            }
            null -> stopServiceGracefully()
        }
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun getProjectionIntentExtra(intent: Intent): Intent? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
        } else {
            intent.getParcelableExtra(EXTRA_PROJECTION_DATA)
        }
    }

    private fun startForegroundInternal(): Boolean {
        val notification = buildNotification(isPaused = false)
        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            0
        }
        return try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, serviceType)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to startForeground", e)
            false
        }
    }

    private data class CaptureProfile(
        val sampleRate: Int,
        val channelMask: Int,
        val isStereo: Boolean
    ) {
        val label: String get() = "${sampleRate / 1000}k ${if (isStereo) "ST" else "MN"}"
    }

    private val captureProfiles = listOf(
        CaptureProfile(48000, AudioFormat.CHANNEL_IN_MONO, false),
        CaptureProfile(48000, AudioFormat.CHANNEL_IN_STEREO, true),
        CaptureProfile(44100, AudioFormat.CHANNEL_IN_MONO, false),
        CaptureProfile(44100, AudioFormat.CHANNEL_IN_STEREO, true),
        CaptureProfile(16000, AudioFormat.CHANNEL_IN_MONO, false)
    )

    @SuppressLint("MissingPermission")
    private fun createInternalRecorder(
        projection: MediaProjection,
        startIndex: Int
    ): Pair<AudioRecord, Int>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val encoding = AudioFormat.ENCODING_PCM_16BIT

        for (idx in startIndex until captureProfiles.size) {
            val profile = captureProfiles[idx]
            val minBuf = AudioRecord.getMinBufferSize(profile.sampleRate, profile.channelMask, encoding)
            if (minBuf <= 0) continue
            val bufferSize = maxOf(minBuf * 3, profile.sampleRate * (if (profile.isStereo) 8 else 4))

            val recorder = try {
                val config = AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()

                val format = AudioFormat.Builder()
                    .setEncoding(encoding)
                    .setSampleRate(profile.sampleRate)
                    .setChannelMask(profile.channelMask)
                    .build()

                AudioRecord.Builder()
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufferSize)
                    .setAudioPlaybackCaptureConfig(config)
                    .build()
            } catch (e: Exception) {
                Log.w(TAG, "Failed AudioRecord init for ${profile.label}", e)
                null
            }

            if (recorder != null && recorder.state == AudioRecord.STATE_INITIALIZED) {
                return recorder to idx
            }
            recorder?.release()
        }
        return null
    }

    private fun startInternalAudioPipeline(projectionCode: Int, projectionData: Intent?) {
        stopAudioPipeline()

        // Ordered single-worker queue prevents racing words, preserves context order, and avoids 429 limits
        val chunkChannel = Channel<AudioChunk>(
            capacity = 2,
            onBufferOverflow = BufferOverflow.DROP_OLDEST
        )
        activeChunkChannel = chunkChannel

        translatorJob = serviceScope.launch(Dispatchers.IO) {
            var recentTranscript = ""
            var currentTopic = ""
            val explainedTerms = LinkedHashSet<String>()
            var lastContextSession = -1

            for (chunk in chunkChannel) {
                if (!isActive) break
                val ageMs = System.currentTimeMillis() - chunk.capturedAtMs
                if (ageMs > MAX_CHUNK_AGE_MS) {
                    Log.i(TAG, "Skipping stale audio chunk (${ageMs}ms old)")
                    continue
                }

                if (chunk.sessionNum != lastContextSession) {
                    lastContextSession = chunk.sessionNum
                    recentTranscript = ""
                    currentTopic = ""
                    explainedTerms.clear()
                }

                OverlayStateBus.update {
                    it.copy(
                        isTranslating = true,
                        chunksSent = it.chunksSent + 1,
                        statusText = getString(R.string.overlay_status_translating)
                    )
                }

                try {
                    if (FirebaseApp.getApps(applicationContext).isEmpty()) {
                        FirebaseApp.initializeApp(applicationContext)
                    }
                    if (FirebaseApp.getApps(applicationContext).isEmpty()) {
                        OverlayStateBus.update {
                            it.copy(
                                lastError = "ملف google-services.json ناقص من نسخة البناء",
                                lastReplySummary = "Firebase غير مهيأ"
                            )
                        }
                        continue
                    }
                    if (!hasInternetConnection()) {
                        OverlayStateBus.update {
                            it.copy(
                                lastError = "مفيش اتصال بالإنترنت — راجع الواي فاي أو الداتا",
                                lastReplySummary = "مفيش إنترنت"
                            )
                        }
                        continue
                    }

                    val result = geminiService.translateAudioChunk(
                        wavBytes = chunk.wavBytes,
                        previousContext = recentTranscript,
                        currentTopic = currentTopic,
                        alreadyExplained = explainedTerms.toSet(),
                        onWordReady = { liveWord ->
                            val now = System.currentTimeMillis()
                            val currentSessionNum = OverlayStateBus.state.value.videoSessionNumber
                            val key = GeminiTranslationService.normalizeText(liveWord.englishWord)
                            val prevShown = recentWordShownMs[key] ?: 0L
                            if (chunk.sessionNum == currentSessionNum && now - prevShown >= TERM_COOLDOWN_MS) {
                                recentWordShownMs[key] = now
                                OverlayStateBus.addWordsForCurrentVideo(listOf(liveWord))
                            }
                        }
                    )

                    val activeSessionNum = OverlayStateBus.state.value.videoSessionNumber
                    if (chunk.sessionNum == activeSessionNum) {
                        if (result.heardText.isNotBlank()) {
                            recentTranscript = result.heardText.takeLast(220)
                        }
                        if (result.topic.isNotBlank()) {
                            currentTopic = result.topic.take(32)
                        }
                        result.words.forEach { w ->
                            explainedTerms.add(w.englishWord)
                            while (explainedTerms.size > 20) {
                                val first = explainedTerms.firstOrNull() ?: break
                                explainedTerms.remove(first)
                            }
                        }
                    }

                    if (result.words.isNotEmpty()) {
                        serviceScope.launch(Dispatchers.IO) {
                            try {
                                wordRepository.saveTranslatedWords(
                                    words = result.words,
                                    source = WordSource.AUDIO,
                                    contextNote = result.heardText.take(80).ifBlank { "فيديو" }
                                )
                            } catch (dbErr: Exception) {
                                Log.w(TAG, "Failed saving words to history", dbErr)
                            }
                        }
                    }

                    if (chunk.sessionNum == activeSessionNum) {
                        val secs = String.format(Locale.US, "%.1f", result.latencyMs / 1000.0)
                        val topicTag = if (currentTopic.isNotBlank()) " • $currentTopic" else ""
                        val summary = when {
                            result.words.isNotEmpty() ->
                                "لقط ${result.words.size} • ${secs}ث$topicTag"
                            result.heardText.isNotBlank() ->
                                "سمع: \"${result.heardText.take(22)}\" • ${secs}ث"
                            else ->
                                "مفيش كلام واضح • ${secs}ث"
                        }
                        OverlayStateBus.update {
                            it.copy(
                                lastError = null,
                                detectedTopic = currentTopic,
                                lastReplySummary = summary,
                                statusText = getString(R.string.overlay_status_listening)
                            )
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Gemini audio translation failed", e)
                    OverlayStateBus.update {
                        it.copy(
                            lastError = friendlyError(e),
                            lastReplySummary = "خطأ في الرد"
                        )
                    }
                } finally {
                    OverlayStateBus.update {
                        it.copy(
                            isTranslating = false,
                            statusText = if (it.isPaused) getString(R.string.overlay_status_paused)
                            else getString(R.string.overlay_status_listening)
                        )
                    }
                }
            }
        }

        // Producer coroutine: adaptive endpointing around natural pauses using clean 100ms mono frames
        captureJob = serviceScope.launch(Dispatchers.IO) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
                projectionCode != Activity.RESULT_OK ||
                projectionData == null
            ) {
                OverlayStateBus.update {
                    it.copy(lastError = "يرجى الموافقة على التقاط صوت الفيديو أولاً.")
                }
                return@launch
            }

            val projection = try {
                val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                val mp = mpm.getMediaProjection(projectionCode, projectionData)
                    ?: throw IllegalStateException("MediaProjection returned null")
                mediaProjection = mp
                withContext(Dispatchers.Main.immediate) {
                    mp.registerCallback(projectionCallback, Handler(Looper.getMainLooper()))
                }
                mp
            } catch (e: SecurityException) {
                Log.e(TAG, "MediaProjection expired or revoked", e)
                OverlayStateBus.update {
                    it.copy(lastError = "انتهت صلاحية التقاط الصوت — اضغط ابدأ تاني.")
                }
                return@launch
            } catch (e: Exception) {
                Log.e(TAG, "MediaProjection setup failed", e)
                OverlayStateBus.update {
                    it.copy(lastError = "تعذر تشغيل التقاط صوت الفيديو: ${e.javaClass.simpleName}")
                }
                return@launch
            }

            var profileIndex = 0
            var created = createInternalRecorder(projection, profileIndex)
            if (created == null) {
                OverlayStateBus.update {
                    it.copy(lastError = "تعذر تهيئة مسجل الصوت الداخلي.")
                }
                return@launch
            }

            var recorder = created.first
            profileIndex = created.second
            var activeProfile = captureProfiles[profileIndex]
            audioRecord = recorder

            fun startActiveRecorder(): Boolean {
                return try {
                    recorder.startRecording()
                    OverlayStateBus.update {
                        it.copy(captureFormatLabel = activeProfile.label)
                    }
                    true
                } catch (e: Exception) {
                    Log.e(TAG, "startRecording failed for ${activeProfile.label}", e)
                    false
                }
            }

            if (!startActiveRecorder()) {
                recorder.release()
                audioRecord = null
                OverlayStateBus.update {
                    it.copy(lastError = "تعذر بدء التسجيل (${activeProfile.label})")
                }
                return@launch
            }

            var channels = if (activeProfile.isStereo) 2 else 1
            var frameSamples = ((activeProfile.sampleRate * channels * FRAME_MS) / 1000L).toInt()
            var frameBuf = ShortArray(frameSamples)

            val noiseFloor = AdaptiveNoiseFloor()
            val preRoll = ArrayDeque<ShortArray>(PRE_ROLL_FRAMES + 1)
            val utteranceFrames = ArrayList<ShortArray>()
            var inSpeech = false
            var utteranceMs = 0L
            var speechActiveMs = 0L
            var trailingSilenceMs = 0L
            var utterancePeak = 0
            var utteranceSessionNum = 1

            var lastRmsEmitMs = 0L
            var silenceStartMs = 0L
            var awaitingNewVideoAfterGap = false
            var zeroPeakActiveMs = 0L

            fun resetUtterance() {
                utteranceFrames.clear()
                inSpeech = false
                utteranceMs = 0L
                speechActiveMs = 0L
                trailingSilenceMs = 0L
                utterancePeak = 0
            }

            fun flushUtterance(keepOverlapTail: Boolean) {
                val frames = utteranceFrames
                val totalLen = frames.sumOf { it.size }
                val hasEnoughSpeech = speechActiveMs >= MIN_SPEECH_ACTIVE_MS && utterancePeak >= 220

                if (hasEnoughSpeech && totalLen > 0) {
                    val combined = ShortArray(totalLen)
                    var offset = 0
                    for (f in frames) {
                        System.arraycopy(f, 0, combined, offset, f.size)
                        offset += f.size
                    }
                    val clean16k = PcmWavEncoder.prepareSpeechAudio(
                        monoSamples = combined,
                        sampleCount = combined.size,
                        inputSampleRate = activeProfile.sampleRate
                    )
                    val wavBytes = PcmWavEncoder.encodeToWav(
                        samples = clean16k,
                        sampleCount = clean16k.size,
                        sampleRate = PcmWavEncoder.SAMPLE_RATE_HZ
                    )
                    chunkChannel.trySend(
                        AudioChunk(
                            sessionNum = utteranceSessionNum,
                            wavBytes = wavBytes,
                            capturedAtMs = System.currentTimeMillis()
                        )
                    )
                } else {
                    OverlayStateBus.update {
                        it.copy(chunksSkippedSilence = it.chunksSkippedSilence + 1)
                    }
                }

                if (keepOverlapTail && frames.size >= OVERLAP_FRAMES_ON_SPLIT) {
                    val tail = frames.takeLast(OVERLAP_FRAMES_ON_SPLIT)
                    frames.clear()
                    frames.addAll(tail)
                    utteranceMs = tail.size * FRAME_MS
                    speechActiveMs = tail.size * FRAME_MS
                    trailingSilenceMs = 0L
                    utterancePeak = tail.maxOfOrNull { PcmWavEncoder.computePeak(it, it.size) } ?: 0
                    utteranceSessionNum = OverlayStateBus.state.value.videoSessionNumber
                    inSpeech = true
                } else {
                    resetUtterance()
                }
            }

            try {
                while (isActive) {
                    if (OverlayStateBus.state.value.isPaused) {
                        resetUtterance()
                        preRoll.clear()
                        delay(100L)
                        continue
                    }

                    // Fill exactly one 100ms frame cleanly
                    var filled = 0
                    while (isActive && filled < frameSamples && !OverlayStateBus.state.value.isPaused) {
                        val readCount = recorder.read(frameBuf, filled, frameSamples - filled)
                        if (readCount <= 0) {
                            delay(8L)
                            continue
                        }
                        filled += readCount
                    }
                    if (!isActive || OverlayStateBus.state.value.isPaused || filled < frameSamples / 2) {
                        continue
                    }

                    val monoFrame = if (activeProfile.isStereo) {
                        PcmWavEncoder.downmixStereoToMono(frameBuf, filled)
                    } else {
                        frameBuf.copyOf(filled)
                    }

                    val speechRms = PcmWavEncoder.computeSpeechBandRms(
                        monoFrame,
                        monoFrame.size,
                        activeProfile.sampleRate
                    )
                    val framePeak = PcmWavEncoder.computePeak(monoFrame, monoFrame.size)
                    val nowMs = System.currentTimeMillis()

                    // Detect active playback blocked by third-party app and rotate audio profiles
                    if (framePeak < 12 && audioManager.isMusicActive) {
                        zeroPeakActiveMs += FRAME_MS
                        if (zeroPeakActiveMs >= 2200L && profileIndex + 1 < captureProfiles.size) {
                            val nextCreated = createInternalRecorder(projection, profileIndex + 1)
                            if (nextCreated != null) {
                                try {
                                    recorder.stop()
                                } catch (_: Exception) {
                                }
                                try {
                                    recorder.release()
                                } catch (_: Exception) {
                                }
                                recorder = nextCreated.first
                                profileIndex = nextCreated.second
                                activeProfile = captureProfiles[profileIndex]
                                audioRecord = recorder
                                zeroPeakActiveMs = 0L
                                if (startActiveRecorder()) {
                                    channels = if (activeProfile.isStereo) 2 else 1
                                    frameSamples = ((activeProfile.sampleRate * channels * FRAME_MS) / 1000L).toInt()
                                    frameBuf = ShortArray(frameSamples)
                                    resetUtterance()
                                    preRoll.clear()
                                    Log.i(TAG, "Auto-switched AudioRecord profile to ${activeProfile.label}")
                                    continue
                                }
                            }
                        }
                        if (zeroPeakActiveMs >= 2600L) {
                            OverlayStateBus.update {
                                it.copy(
                                    speechDetected = false,
                                    lastError = "شغّل الفيديو جوه «متصفح التطبيق» لأن التطبيق الخارجي مانع الصوت الداخلي"
                                )
                            }
                        }
                        continue
                    } else {
                        zeroPeakActiveMs = 0L
                    }

                    // Auto video-switch detection after pause/swipe gap >= 3.2s
                    val isQuietOrStopped = !audioManager.isMusicActive || speechRms < 18.0
                    if (isQuietOrStopped) {
                        if (silenceStartMs == 0L) silenceStartMs = nowMs
                        if (nowMs - silenceStartMs >= VIDEO_SWITCH_GAP_MS &&
                            OverlayStateBus.state.value.sessionWords.isNotEmpty()
                        ) {
                            awaitingNewVideoAfterGap = true
                        }
                    } else {
                        silenceStartMs = 0L
                        if (awaitingNewVideoAfterGap) {
                            awaitingNewVideoAfterGap = false
                            recentWordShownMs.clear()
                            OverlayStateBus.startNewVideoSession()
                            resetUtterance()
                            preRoll.clear()
                        }
                    }

                    val threshold = currentSettings.vadRmsThreshold()
                    val frameZcr = PcmWavEncoder.computeZeroCrossingRate(monoFrame, monoFrame.size)
                    val isSpeechFrame = noiseFloor.classifySpeechFrame(
                        speechBandRms = speechRms,
                        peak = framePeak,
                        zcr = frameZcr,
                        userBaseThreshold = threshold
                    )

                    if (!inSpeech) {
                        if (isSpeechFrame) {
                            inSpeech = true
                            utteranceSessionNum = OverlayStateBus.state.value.videoSessionNumber
                            utteranceFrames.clear()
                            utteranceFrames.addAll(preRoll)
                            utteranceFrames.add(monoFrame)
                            utteranceMs = (preRoll.size + 1) * FRAME_MS
                            speechActiveMs = FRAME_MS
                            trailingSilenceMs = 0L
                            utterancePeak = maxOf(
                                framePeak,
                                preRoll.maxOfOrNull { PcmWavEncoder.computePeak(it, it.size) } ?: 0
                            )
                            preRoll.clear()
                        } else {
                            if (preRoll.size >= PRE_ROLL_FRAMES) preRoll.removeFirst()
                            preRoll.addLast(monoFrame)
                        }
                    } else {
                        utteranceFrames.add(monoFrame)
                        utteranceMs += FRAME_MS
                        if (framePeak > utterancePeak) utterancePeak = framePeak

                        if (isSpeechFrame) {
                            speechActiveMs += FRAME_MS
                            trailingSilenceMs = 0L
                        } else {
                            trailingSilenceMs += FRAME_MS
                        }

                        val requiredPauseMs = if (utteranceMs >= SHORT_PAUSE_THRESHOLD_UTTERANCE_MS) {
                            SNAPPY_SILENCE_ENDPOINT_MS
                        } else {
                            LONG_SILENCE_ENDPOINT_MS
                        }

                        when {
                            trailingSilenceMs >= FALSE_ALARM_SILENCE_MS && speechActiveMs < MIN_SPEECH_ACTIVE_MS -> {
                                resetUtterance()
                                OverlayStateBus.update {
                                    it.copy(chunksSkippedSilence = it.chunksSkippedSilence + 1)
                                }
                            }
                            utteranceMs >= MIN_UTTERANCE_BEFORE_PAUSE_SEND_MS && trailingSilenceMs >= requiredPauseMs -> {
                                flushUtterance(keepOverlapTail = false)
                            }
                            utteranceMs >= MAX_UTTERANCE_MS -> {
                                flushUtterance(keepOverlapTail = true)
                            }
                        }
                    }

                    if (nowMs - lastRmsEmitMs >= RMS_UI_THROTTLE_MS) {
                        lastRmsEmitMs = nowMs
                        val normalized = (speechRms / 900.0).toFloat().coerceIn(0f, 1f)
                        OverlayStateBus.update {
                            it.copy(
                                rmsNormalized = normalized,
                                lastRmsValue = speechRms.toInt(),
                                lastPeakValue = framePeak,
                                speechDetected = isSpeechFrame
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Audio capture loop crashed", e)
                OverlayStateBus.update {
                    it.copy(lastError = "انقطع التقاط الصوت: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun friendlyError(e: Exception): String {
        val msg = e.localizedMessage.orEmpty()
        val lower = msg.lowercase()
        return when {
            "firebaseapp is not initialized" in lower -> "ملف google-services.json ناقص من نسخة البناء"
            "429" in msg || "quota" in lower -> "ضغط مؤقت (429)، استنى ثواني"
            "403" in msg || "app check" in lower || "attestation" in lower -> {
                val hint = msg.replace(Regex("\\s+"), " ").take(42)
                "خطأ تحقق (403): $hint"
            }
            "timeout" in lower -> "انتهى وقت الرد من Gemini"
            "unable to resolve host" in lower || "network" in lower -> "مفيش اتصال بالإنترنت"
            else -> "خطأ: ${e.javaClass.simpleName} ${msg.take(48)}".trim()
        }
    }

    private fun hasInternetConnection(): Boolean {
        return try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val activeNetwork = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(activeNetwork) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            true
        }
    }

    private fun togglePause() {
        setPaused(!OverlayStateBus.state.value.isPaused)
    }

    private fun setPaused(paused: Boolean) {
        OverlayStateBus.update {
            it.copy(
                isPaused = paused,
                rmsNormalized = 0f,
                lastRmsValue = 0,
                speechDetected = false,
                statusText = if (paused) getString(R.string.overlay_status_paused) else getString(R.string.overlay_status_listening)
            )
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(isPaused = paused))
    }

    private fun stopAudioPipeline() {
        captureJob?.cancel()
        captureJob = null
        translatorJob?.cancel()
        translatorJob = null
        activeChunkChannel?.close()
        activeChunkChannel = null
        try {
            audioRecord?.stop()
        } catch (_: Exception) {
        }
        try {
            audioRecord?.release()
        } catch (_: Exception) {
        }
        audioRecord = null
        try {
            mediaProjection?.unregisterCallback(projectionCallback)
            mediaProjection?.stop()
        } catch (_: Exception) {
        }
        mediaProjection = null
    }

    private fun stopServiceGracefully() {
        stopAudioPipeline()
        overlayController?.hide()
        recentWordShownMs.clear()
        OverlayStateBus.resetStopped()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopAudioPipeline()
        overlayController?.hide()
        stateObserveJob?.cancel()
        settingsObserveJob?.cancel()
        toastExpiryJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_desc)
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(isPaused: Boolean): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleActionIntent = PendingIntent.getService(
            this,
            11,
            Intent(this, CaptureOverlayService::class.java).apply {
                action = if (isPaused) ACTION_RESUME else ACTION_PAUSE
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopActionIntent = PendingIntent.getService(
            this,
            12,
            Intent(this, CaptureOverlayService::class.java).apply {
                action = ACTION_STOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif_wave)
            .setContentTitle(
                if (isPaused) getString(R.string.notif_title_paused)
                else getString(R.string.notif_title_listening)
            )
            .setContentText(
                if (isPaused) getString(R.string.notif_text_paused)
                else getString(R.string.notif_text_listening)
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent)
            .addAction(
                0,
                if (isPaused) getString(R.string.notif_action_resume)
                else getString(R.string.notif_action_pause),
                toggleActionIntent
            )
            .addAction(0, getString(R.string.notif_action_stop), stopActionIntent)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        const val ACTION_START = "com.example.action.START_CAPTURE"
        const val ACTION_PAUSE = "com.example.action.PAUSE_CAPTURE"
        const val ACTION_RESUME = "com.example.action.RESUME_CAPTURE"
        const val ACTION_STOP = "com.example.action.STOP_CAPTURE"

        const val EXTRA_PROJECTION_CODE = "extra_projection_code"
        const val EXTRA_PROJECTION_DATA = "extra_projection_data"

        fun createStartIntent(
            context: Context,
            projectionCode: Int,
            projectionData: Intent
        ): Intent = Intent(context, CaptureOverlayService::class.java).apply {
            action = ACTION_START
            putExtra(EXTRA_PROJECTION_CODE, projectionCode)
            putExtra(EXTRA_PROJECTION_DATA, projectionData)
        }

        fun createStopIntent(context: Context): Intent =
            Intent(context, CaptureOverlayService::class.java).apply {
                action = ACTION_STOP
            }
    }
}
