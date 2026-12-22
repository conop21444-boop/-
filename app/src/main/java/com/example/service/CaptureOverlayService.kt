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
import java.util.concurrent.atomic.AtomicInteger

private const val TAG = "CaptureOverlayService"
private const val CHANNEL_ID = "etkalem_capture_channel"
private const val NOTIFICATION_ID = 4102
private const val STEP_DURATION_MS = 1300L
private const val OVERLAP_MS = 500L
private const val MAX_CHUNK_AGE_MS = 4500L
private const val TRANSLATOR_WORKERS = 2
private const val RMS_UI_THROTTLE_MS = 80L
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
    private var translatorJobs: MutableList<Job> = mutableListOf()
    private val activeTranslations = AtomicInteger(0)
    private var stateObserveJob: Job? = null
    private var settingsObserveJob: Job? = null
    private var toastExpiryJob: Job? = null
    private var activeChunkChannel: Channel<AudioChunk>? = null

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
            onNewVideoSession = { OverlayStateBus.startNewVideoSession() },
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

        // Automatically expire each floating toast after exactly 5 seconds (session panel keeps all terms!)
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

        val chunkChannel = Channel<AudioChunk>(
            capacity = 2,
            onBufferOverflow = BufferOverflow.DROP_OLDEST
        )
        activeChunkChannel = chunkChannel
        activeTranslations.set(0)

        // 2 parallel streaming consumer workers: zero queue bottleneck, instant word-by-word pop-ups!
        translatorJobs.clear()
        repeat(TRANSLATOR_WORKERS) {
            val worker = serviceScope.launch(Dispatchers.IO) {
                for (chunk in chunkChannel) {
                    if (!isActive) break
                    // Skip stale audio if network stalled — never show ancient words from a minute ago!
                    if (System.currentTimeMillis() - chunk.capturedAtMs > MAX_CHUNK_AGE_MS) {
                        continue
                    }

                    val activeCount = activeTranslations.incrementAndGet()
                    if (activeCount == 1) {
                        OverlayStateBus.update {
                            it.copy(
                                isTranslating = true,
                                chunksSent = it.chunksSent + 1,
                                statusText = getString(R.string.overlay_status_translating)
                            )
                        }
                    } else {
                        OverlayStateBus.update {
                            it.copy(chunksSent = it.chunksSent + 1)
                        }
                    }

                    try {
                        if (FirebaseApp.getApps(applicationContext).isEmpty()) {
                            FirebaseApp.initializeApp(applicationContext)
                        }
                        if (FirebaseApp.getApps(applicationContext).isEmpty()) {
                            OverlayStateBus.update {
                                it.copy(
                                    lastError = "ملف google-services.json ناقص من نسخة البناء — ارفع المشروع كامل على GitHub",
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

                        // Instant progressive pop-up as each word streams in from Gemini!
                        val words = geminiService.translateAudioChunk(
                            wavBytes = chunk.wavBytes,
                            onWordReady = { liveWord ->
                                val currentSessionNum = OverlayStateBus.state.value.videoSessionNumber
                                if (chunk.sessionNum == currentSessionNum) {
                                    OverlayStateBus.addWordsForCurrentVideo(listOf(liveWord))
                                }
                            }
                        )
                        // Non-blocking background save to Room history
                        if (words.isNotEmpty()) {
                            serviceScope.launch(Dispatchers.IO) {
                                try {
                                    wordRepository.saveTranslatedWords(
                                        words = words,
                                        source = WordSource.AUDIO,
                                        contextNote = "فيديو"
                                    )
                                } catch (dbErr: Exception) {
                                    Log.w(TAG, "Failed saving words to history", dbErr)
                                }
                            }
                        }
                        val modelTag = geminiService.lastModelLabel
                        OverlayStateBus.update {
                            it.copy(
                                lastError = null,
                                lastReplySummary = if (words.isEmpty()) "مفيش مصطلحات إنجليزي ($modelTag)" else "لقط ${words.size} مصطلح ($modelTag)",
                                statusText = getString(R.string.overlay_status_listening)
                            )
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
                        val remaining = activeTranslations.decrementAndGet().coerceAtLeast(0)
                        if (remaining == 0) {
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
            }
            translatorJobs.add(worker)
        }

        // Producer coroutine: continuously captures internal playback audio, auto-probes mono/stereo, & detects video switches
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
            var stepSamples = (activeProfile.sampleRate * channels * (STEP_DURATION_MS / 1000.0)).toInt()
            var overlapSamples = (activeProfile.sampleRate * channels * (OVERLAP_MS / 1000.0)).toInt()
            var stepBuffer = ShortArray(stepSamples)
            var overlapTail = ShortArray(overlapSamples)
            var overlapFilled = 0
            var readBuffer = ShortArray(512 * channels)
            var lastRmsEmitMs = 0L
            var silenceStartMs = 0L
            var awaitingNewVideoAfterGap = false
            var zeroPeakActiveChunks = 0

            try {
                while (isActive) {
                    if (OverlayStateBus.state.value.isPaused) {
                        delay(100L)
                        continue
                    }

                    var filled = 0
                    var activeSpeechFrames = 0
                    var totalFrames = 0
                    var chunkPeak = 0
                    var rmsSum = 0.0
                    val threshold = currentSettings.vadRmsThreshold()
                    val chunkSessionNum = OverlayStateBus.state.value.videoSessionNumber

                    while (isActive && filled < stepSamples) {
                        if (OverlayStateBus.state.value.isPaused) break

                        val remaining = stepSamples - filled
                        val readCount = recorder.read(
                            readBuffer,
                            0,
                            minOf(readBuffer.size, remaining)
                        )
                        if (readCount <= 0) {
                            delay(10L)
                            continue
                        }

                        val frameRms = PcmWavEncoder.computeRms(readBuffer, readCount)
                        val framePeak = PcmWavEncoder.computePeak(readBuffer, readCount)
                        if (framePeak > chunkPeak) chunkPeak = framePeak
                        rmsSum += frameRms

                        val nowMs = System.currentTimeMillis()
                        val isQuietOrStopped = !audioManager.isMusicActive || frameRms < 6.0

                        // Auto video-switch detection: pause/swipe gap >= 3.2s followed by new video audio -> clear page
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
                                Log.i(TAG, "New video playback detected after gap — resetting circle page")
                                OverlayStateBus.startNewVideoSession()
                                filled = 0
                                overlapFilled = 0
                                activeSpeechFrames = 0
                                totalFrames = 0
                                chunkPeak = 0
                                rmsSum = 0.0
                                continue
                            }
                        }

                        val normalized = (frameRms / 900.0).toFloat().coerceIn(0f, 1f)
                        val isSpeechFrame = frameRms >= threshold
                        totalFrames++
                        if (isSpeechFrame) activeSpeechFrames++

                        System.arraycopy(readBuffer, 0, stepBuffer, filled, readCount)
                        filled += readCount

                        if (nowMs - lastRmsEmitMs >= RMS_UI_THROTTLE_MS) {
                            lastRmsEmitMs = nowMs
                            OverlayStateBus.update {
                                it.copy(
                                    rmsNormalized = normalized,
                                    lastRmsValue = frameRms.toInt(),
                                    lastPeakValue = framePeak,
                                    speechDetected = isSpeechFrame
                                )
                            }
                        }
                    }

                    if (!isActive || OverlayStateBus.state.value.isPaused || filled < (activeProfile.sampleRate * channels / 4)) {
                        continue
                    }

                    // If playback is active but buffer is pure zero, try rotating to stereo / other sample rates first
                    if (chunkPeak < 12 && audioManager.isMusicActive) {
                        zeroPeakActiveChunks++
                        if (zeroPeakActiveChunks >= 2 && profileIndex + 1 < captureProfiles.size) {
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
                                zeroPeakActiveChunks = 0
                                if (startActiveRecorder()) {
                                    channels = if (activeProfile.isStereo) 2 else 1
                                    stepSamples = (activeProfile.sampleRate * channels * (STEP_DURATION_MS / 1000.0)).toInt()
                                    overlapSamples = (activeProfile.sampleRate * channels * (OVERLAP_MS / 1000.0)).toInt()
                                    stepBuffer = ShortArray(stepSamples)
                                    overlapTail = ShortArray(overlapSamples)
                                    overlapFilled = 0
                                    readBuffer = ShortArray(512 * channels)
                                    Log.i(TAG, "Auto-switched AudioRecord profile to ${activeProfile.label}")
                                    OverlayStateBus.update {
                                        it.copy(
                                            statusText = "جاري تجربة ${activeProfile.label}...",
                                            lastError = null
                                        )
                                    }
                                    continue
                                }
                            }
                        }
                        OverlayStateBus.update {
                            it.copy(
                                speechDetected = false,
                                lastError = "شغّل الفيديو جوه «متصفح التطبيق» لأن التطبيق الخارجي مانع الصوت الداخلي"
                            )
                        }
                        continue
                    }

                    zeroPeakActiveChunks = 0
                    // Combine previous 0.5s tail + fresh 1.3s step so NO word gets cut across boundaries!
                    val windowLen = overlapFilled + filled
                    val combinedWindow = ShortArray(windowLen)
                    if (overlapFilled > 0) {
                        System.arraycopy(overlapTail, 0, combinedWindow, 0, overlapFilled)
                    }
                    System.arraycopy(stepBuffer, 0, combinedWindow, overlapFilled, filled)

                    // Save tail of current step for next overlapping window
                    val newOverlap = minOf(overlapSamples, filled)
                    System.arraycopy(stepBuffer, filled - newOverlap, overlapTail, 0, newOverlap)
                    overlapFilled = newOverlap

                    val speechRatio = if (totalFrames > 0) activeSpeechFrames.toFloat() / totalFrames else 0f
                    val avgRms = if (totalFrames > 0) rmsSum / totalFrames else 0.0
                    val hasSpeechSignal = speechRatio >= 0.01f ||
                        chunkPeak >= (threshold * 1.2) ||
                        avgRms >= (threshold * 0.65)
                    if (!hasSpeechSignal) {
                        OverlayStateBus.update {
                            it.copy(
                                speechDetected = false,
                                chunksSkippedSilence = it.chunksSkippedSilence + 1
                            )
                        }
                        continue
                    }

                    val monoSamples = if (activeProfile.isStereo) {
                        PcmWavEncoder.downmixStereoToMono(combinedWindow, windowLen)
                    } else {
                        combinedWindow
                    }
                    // RMS-aware soft-limited AGC lifts whispered/quiet words even next to loud music/claps
                    val boostedMono = PcmWavEncoder.boostSpeechForClarity(monoSamples, monoSamples.size)
                    val resampled16k = PcmWavEncoder.resampleTo16k(boostedMono, boostedMono.size, activeProfile.sampleRate)
                    val wavBytes = PcmWavEncoder.encodeToWav(resampled16k, resampled16k.size, PcmWavEncoder.SAMPLE_RATE_HZ)
                    chunkChannel.trySend(
                        AudioChunk(
                            sessionNum = chunkSessionNum,
                            wavBytes = wavBytes,
                            capturedAtMs = System.currentTimeMillis()
                        )
                    )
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
        translatorJobs.forEach { it.cancel() }
        translatorJobs.clear()
        activeTranslations.set(0)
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
