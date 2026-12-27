package com.example.eye

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.util.Log
import android.util.Size
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.example.MainActivity
import com.example.R
import com.example.data.SettingsRepository
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.ImageProcessingOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "EyeControlService"

/**
 * High-speed, hardened foreground camera service running on-device MediaPipe Face Landmarker:
 *  - 2 consecutive both-eye blinks -> Like (center double-tap)
 *  - Quick real left-eye wink -> Next video (swipe up)
 *  - Quick real right-eye wink -> Previous video (swipe down)
 *
 * Real-device reliability & performance safeguards:
 *  - 320x240 compact capture resolution (2.25x fewer pixels than 480x360)
 *  - Zero Bitmap rotation copy (native MediaPipe ImageProcessingOptions)
 *  - Single-in-flight busy guard (zero queued lag, minimal GC churn, cooler phone)
 *  - GPU delegate with BOTH init-time AND runtime watchdog fallback to CPU
 *  - Auto-stops immediately when screen locks (ACTION_SCREEN_OFF) to protect battery
 *  - Zero camera frames ever saved, recorded, or transmitted off the device
 */
class EyeControlService : LifecycleService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val analyzerExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val engine = EyeGestureEngine()
    private val isStopping = AtomicBoolean(false)
    private val isStarted = AtomicBoolean(false)
    private val isInferenceBusy = AtomicBoolean(false)
    private val gpuFallbackInProgress = AtomicBoolean(false)

    @Volatile
    private var currentSwapEyes: Boolean = false

    @Volatile
    private var currentYoutubeHighQuality: Int = 720

    @Volatile
    private var faceLandmarker: FaceLandmarker? = null

    @Volatile
    private var isUsingGpu: Boolean = false

    @Volatile
    private var receivedResultSinceInit: Boolean = false

    @Volatile
    private var firstFrameSentAtMs: Long = 0L

    @Volatile
    private var inferenceStartedAtMs: Long = 0L

    private var cameraProvider: ProcessCameraProvider? = null
    private var lastFrameTimestampMs: Long = 0L
    private var lastFeedbackAtMs: Long = 0L
    private var screenOffReceiverRegistered: Boolean = false

    // Real measured FPS diagnostic (updated ~1x per second)
    private var fpsWindowStartMs: Long = 0L
    private var fpsFrameCounter: Int = 0
    @Volatile
    private var measuredFps: Int = 0

    // Cached ImageProcessingOptions so we never re-allocate per frame
    private var cachedRotation: Int = -1
    private var cachedProcessingOptions: ImageProcessingOptions =
        ImageProcessingOptions.builder().setRotationDegrees(0).build()

    private var windowManager: WindowManager? = null
    private var feedbackPillView: TextView? = null
    private val hideFeedbackRunnable = Runnable { removeFeedbackPill() }

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                Log.d(TAG, "Screen turned off — stopping EyeControlService to save battery")
                stopAndSelf()
            }
        }
    }

    companion object {
        const val ACTION_START = "com.example.eye.ACTION_START"
        const val ACTION_STOP = "com.example.eye.ACTION_STOP"

        private const val CHANNEL_ID = "sayd_eye_control"
        private const val NOTIFICATION_ID = 6200
        private const val INFERENCE_STUCK_RESET_MS = 650L
        private const val GPU_WATCHDOG_TIMEOUT_MS = 2200L

        fun createStartIntent(context: Context): Intent =
            Intent(context, EyeControlService::class.java).apply {
                action = ACTION_START
            }

        fun createStopIntent(context: Context): Intent =
            Intent(context, EyeControlService::class.java).apply {
                action = ACTION_STOP
            }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WindowManager::class.java)
        ensureNotificationChannel()
        registerScreenOffReceiver()

        lifecycleScope.launch {
            SettingsRepository(applicationContext).settings.collectLatest { s ->
                currentSwapEyes = s.eyeSwapEyes
                currentYoutubeHighQuality = s.eyeYoutubeHighQuality
                engine.configure(
                    sensitivity = EyeSensitivity.fromName(s.eyeSensitivity),
                    swapEyes = s.eyeSwapEyes
                )
            }
        }
    }

    private fun registerScreenOffReceiver() {
        if (screenOffReceiverRegistered) return
        runCatching {
            val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenOffReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(screenOffReceiver, filter)
            }
            screenOffReceiverRegistered = true
        }
    }

    private fun unregisterScreenOffReceiver() {
        if (!screenOffReceiverRegistered) return
        runCatching { unregisterReceiver(screenOffReceiver) }
        screenOffReceiverRegistered = false
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP -> {
                stopAndSelf()
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                if (!hasCameraPermission()) {
                    EyeControlStateBus.setRunning(
                        running = false,
                        errorMessage = "صلاحية الكاميرا مطلوبة لتشغيل التحكم بالعين"
                    )
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (isStopping.get()) {
                    return START_NOT_STICKY
                }
                if (isStarted.compareAndSet(false, true)) {
                    try {
                        startAsForeground()
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to enter foreground camera mode", e)
                        isStarted.set(false)
                        EyeControlStateBus.setRunning(
                            running = false,
                            errorMessage = "النظام منع تشغيل الكاميرا في الخلفية الآن، افتح التطبيق واضغط تشغيل"
                        )
                        stopSelf()
                        return START_NOT_STICKY
                    }
                    EyeControlStateBus.setAccessibilityEnabled(SaydAccessibilityService.isConnected())
                    EyeControlStateBus.setRunning(running = true)
                    engine.reset()
                    hydrateInitialSettingsAndStart()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun hydrateInitialSettingsAndStart() {
        lifecycleScope.launch {
            runCatching {
                val initial = SettingsRepository(applicationContext).settings.first()
                currentSwapEyes = initial.eyeSwapEyes
                currentYoutubeHighQuality = initial.eyeYoutubeHighQuality
                engine.configure(
                    sensitivity = EyeSensitivity.fromName(initial.eyeSensitivity),
                    swapEyes = initial.eyeSwapEyes
                )
            }
            if (!isStopping.get()) {
                initFaceLandmarkerAndCamera()
            }
        }
    }

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.notif_channel_eye_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = getString(R.string.notif_channel_eye_desc)
                    setShowBadge(false)
                    enableVibration(false)
                    setSound(null, null)
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun buildNotification(): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_OPEN_EYE_CONTROL, true)
        }
        val openPending = PendingIntent.getActivity(
            this,
            6201,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPending = PendingIntent.getService(
            this,
            6202,
            createStopIntent(this),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("التحكم بالعين شغّال")
            .setContentText("الكاميرا تعمل محليًا فقط وتتوقف تلقائيًا عند قفل الشاشة")
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "إيقاف", stopPending)
            .build()
    }

    private fun startAsForeground() {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), type)
    }

    private fun buildLandmarker(useGpu: Boolean): FaceLandmarker {
        val baseBuilder = BaseOptions.builder()
            .setModelAssetPath("face_landmarker.task")
            .setDelegate(if (useGpu) Delegate.GPU else Delegate.CPU)

        val options = FaceLandmarker.FaceLandmarkerOptions.builder()
            .setBaseOptions(baseBuilder.build())
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setNumFaces(1)
            .setMinFaceDetectionConfidence(0.45f)
            .setMinFacePresenceConfidence(0.45f)
            .setMinTrackingConfidence(0.45f)
            .setOutputFaceBlendshapes(true)
            .setResultListener { result, _ ->
                receivedResultSinceInit = true
                isInferenceBusy.set(false)
                handleLandmarkerResult(result)
            }
            .setErrorListener { error ->
                isInferenceBusy.set(false)
                Log.e(TAG, "FaceLandmarker error (gpu=$isUsingGpu)", error)
                if (isStopping.get()) return@setErrorListener
                if (isUsingGpu) {
                    scheduleRuntimeFallbackToCpu("GPU runtime error: ${error.message}")
                } else {
                    EyeControlStateBus.setError("تعذّر تحليل الوجه، جرّب إضاءة أوضح")
                }
            }
            .build()

        return FaceLandmarker.createFromOptions(applicationContext, options)
    }

    private fun initFaceLandmarkerAndCamera() {
        analyzerExecutor.execute {
            try {
                if (isStopping.get()) return@execute
                var usingGpu = true
                val created = try {
                    buildLandmarker(useGpu = true)
                } catch (gpuError: Throwable) {
                    Log.w(TAG, "GPU delegate unavailable at init, using CPU: ${gpuError.message}")
                    usingGpu = false
                    buildLandmarker(useGpu = false)
                }

                if (isStopping.get()) {
                    runCatching { created.close() }
                    return@execute
                }
                isUsingGpu = usingGpu
                receivedResultSinceInit = false
                firstFrameSentAtMs = 0L
                faceLandmarker = created
                EyeControlStateBus.setDelegateMode(usingGpu)
                mainHandler.post {
                    if (!isStopping.get()) {
                        startCamera()
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to initialize FaceLandmarker", e)
                mainHandler.post {
                    EyeControlStateBus.setRunning(
                        running = false,
                        errorMessage = "تعذّر تشغيل نموذج تتبع العين على هذا الجهاز"
                    )
                    stopAndSelf()
                }
            }
        }
    }

    private fun scheduleRuntimeFallbackToCpu(reason: String) {
        if (isStopping.get() || !isUsingGpu) return
        if (!gpuFallbackInProgress.compareAndSet(false, true)) return
        Log.w(TAG, "Falling back from GPU to CPU: $reason")
        analyzerExecutor.execute {
            try {
                if (isStopping.get()) return@execute
                val old = faceLandmarker
                faceLandmarker = null
                runCatching { old?.close() }

                val cpuLandmarker = buildLandmarker(useGpu = false)
                if (isStopping.get()) {
                    runCatching { cpuLandmarker.close() }
                    return@execute
                }
                isUsingGpu = false
                receivedResultSinceInit = false
                firstFrameSentAtMs = 0L
                fpsWindowStartMs = 0L
                fpsFrameCounter = 0
                isInferenceBusy.set(false)
                faceLandmarker = cpuLandmarker
                EyeControlStateBus.setDelegateMode(false)
                EyeControlStateBus.setError("")
                Log.d(TAG, "Switched cleanly to CPU delegate")
            } catch (e: Exception) {
                Log.e(TAG, "CPU fallback failed", e)
                mainHandler.post {
                    EyeControlStateBus.setRunning(
                        running = false,
                        errorMessage = "تعذّر تشغيل نموذج تتبع العين على هذا الجهاز"
                    )
                    stopAndSelf()
                }
            } finally {
                gpuFallbackInProgress.set(false)
            }
        }
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            if (isStopping.get()) return@addListener
            try {
                val provider = providerFuture.get()
                cameraProvider = provider

                if (!provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) {
                    EyeControlStateBus.setRunning(
                        running = false,
                        errorMessage = "لا توجد كاميرا أمامية متاحة على هذا الجهاز"
                    )
                    stopAndSelf()
                    return@addListener
                }

                // Compact 320x240 target dramatically boosts FPS on budget/midrange phones
                val resolutionSelector = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(320, 240),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                        )
                    )
                    .build()

                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(resolutionSelector)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()

                analysis.setAnalyzer(analyzerExecutor) { imageProxy ->
                    analyzeFrame(imageProxy)
                }

                provider.unbindAll()
                val camera = provider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_FRONT_CAMERA,
                    analysis
                )

                camera.cameraInfo.cameraState.observe(this) { state ->
                    val err = state.error ?: return@observe
                    if (isStopping.get()) return@observe
                    val msg = when (err.code) {
                        CameraState.ERROR_CAMERA_IN_USE,
                        CameraState.ERROR_MAX_CAMERAS_IN_USE ->
                            "تم إيقاف التحكم بالعين لأن الكاميرا مستخدمة في تطبيق آخر"
                        CameraState.ERROR_CAMERA_DISABLED ->
                            "الكاميرا الأمامية معطلة من إعدادات الجهاز"
                        CameraState.ERROR_DO_NOT_DISTURB_MODE_ENABLED ->
                            "النظام منع الكاميرا بسبب وضع عدم الإزعاج"
                        else ->
                            "انقطع الاتصال بالكاميرا الأمامية، أعد التشغيل"
                    }
                    Log.w(TAG, "Camera state error code=${err.code}")
                    EyeControlStateBus.setRunning(running = false, errorMessage = msg)
                    showFeedbackPill("انقطعت الكاميرا", Color.argb(220, 186, 50, 38))
                    stopAndSelf()
                }

                Log.d(TAG, "Front camera bound (320x240, gpu=$isUsingGpu)")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to bind front camera", e)
                EyeControlStateBus.setRunning(
                    running = false,
                    errorMessage = "تعذّر فتح الكاميرا الأمامية (تأكد إنها مش مستخدمة في تطبيق تاني)"
                )
                stopAndSelf()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun processingOptionsFor(rotationDegrees: Int): ImageProcessingOptions {
        if (cachedRotation != rotationDegrees) {
            cachedRotation = rotationDegrees
            cachedProcessingOptions = ImageProcessingOptions.builder()
                .setRotationDegrees(rotationDegrees)
                .build()
        }
        return cachedProcessingOptions
    }

    private fun analyzeFrame(imageProxy: ImageProxy) {
        try {
            if (isStopping.get() || gpuFallbackInProgress.get()) return
            val landmarker = faceLandmarker ?: return
            val now = SystemClock.uptimeMillis()

            // Watchdog: if GPU delegate silently stalls with 0 callbacks, switch to CPU automatically
            if (isUsingGpu && !receivedResultSinceInit && firstFrameSentAtMs > 0L &&
                now - firstFrameSentAtMs > GPU_WATCHDOG_TIMEOUT_MS
            ) {
                scheduleRuntimeFallbackToCpu("GPU watchdog timeout (${now - firstFrameSentAtMs}ms without result)")
                return
            }

            // Single-in-flight guard: drops redundant frames BEFORE allocating any Bitmap
            if (isInferenceBusy.get()) {
                if (now - inferenceStartedAtMs > INFERENCE_STUCK_RESET_MS) {
                    isInferenceBusy.set(false)
                } else {
                    return
                }
            }

            val timestampMs = if (now <= lastFrameTimestampMs) lastFrameTimestampMs + 1L else now
            lastFrameTimestampMs = timestampMs
            if (firstFrameSentAtMs == 0L) firstFrameSentAtMs = now
            inferenceStartedAtMs = now

            if (!isInferenceBusy.compareAndSet(false, true)) return

            val bitmap = imageProxy.toBitmap()
            val mpImage = BitmapImageBuilder(bitmap).build()
            val opts = processingOptionsFor(imageProxy.imageInfo.rotationDegrees)
            landmarker.detectAsync(mpImage, opts, timestampMs)
        } catch (e: Exception) {
            isInferenceBusy.set(false)
            Log.w(TAG, "Frame analysis skipped: ${e.message}")
            if (isUsingGpu && !receivedResultSinceInit) {
                scheduleRuntimeFallbackToCpu("detectAsync threw on GPU: ${e.message}")
            }
        } finally {
            imageProxy.close()
        }
    }

    private fun handleLandmarkerResult(result: FaceLandmarkerResult) {
        if (isStopping.get()) return

        val wallNow = SystemClock.uptimeMillis()
        if (fpsWindowStartMs == 0L) {
            fpsWindowStartMs = wallNow
            fpsFrameCounter = 1
        } else {
            fpsFrameCounter++
            val elapsed = wallNow - fpsWindowStartMs
            if (elapsed >= 900L && elapsed > 0L) {
                measuredFps = ((fpsFrameCounter * 1000f) / elapsed).toInt().coerceAtLeast(1)
                fpsWindowStartMs = wallNow
                fpsFrameCounter = 0
            }
        }

        val blendshapesOptional = result.faceBlendshapes()
        if (!blendshapesOptional.isPresent || blendshapesOptional.get().isEmpty()) {
            EyeControlStateBus.updateLive(
                faceDetected = false,
                leftEyeClosed = false,
                rightEyeClosed = false,
                blinkCount = 0,
                leftBlinkScore = 0f,
                rightBlinkScore = 0f,
                fps = measuredFps
            )
            return
        }

        val categories = blendshapesOptional.get()[0]
        var eyeBlinkLeft = 0f
        var eyeBlinkRight = 0f
        for (cat in categories) {
            when (cat.categoryName()) {
                "eyeBlinkLeft" -> eyeBlinkLeft = cat.score()
                "eyeBlinkRight" -> eyeBlinkRight = cat.score()
            }
        }

        val sampleTimeMs = result.timestampMs().takeIf { it > 0L } ?: wallNow
        val inYouTube = EyeControlStateBus.state.value.isYouTubeForeground ||
            (SaydAccessibilityService.instance?.isYouTubeActiveNow() == true)
        engine.setTripleBlinkEnabled(inYouTube)

        val output = engine.process(
            EyeFrameSample(
                leftBlink = eyeBlinkLeft,
                rightBlink = eyeBlinkRight,
                timestampMs = sampleTimeMs
            )
        )

        val swap = currentSwapEyes
        val effectiveLeftBlink = if (swap) eyeBlinkRight else eyeBlinkLeft
        val effectiveRightBlink = if (swap) eyeBlinkLeft else eyeBlinkRight

        EyeControlStateBus.updateLive(
            faceDetected = true,
            leftEyeClosed = output.leftEyeClosed,
            rightEyeClosed = output.rightEyeClosed,
            blinkCount = output.blinkCount,
            leftBlinkScore = effectiveLeftBlink,
            rightBlinkScore = effectiveRightBlink,
            fps = measuredFps
        )

        val action = output.action
        if (action != null) {
            mainHandler.post { dispatchEyeAction(action) }
        }
    }

    private fun dispatchEyeAction(action: EyeAction) {
        if (isStopping.get()) return
        val accessibility = SaydAccessibilityService.instance
        EyeControlStateBus.setAccessibilityEnabled(accessibility != null)
        if (accessibility == null) {
            EyeControlStateBus.setError("فعّل خدمة إمكانية الوصول لتنفيذ التمرير واللايك")
            showFeedbackPill("فعّل إمكانية الوصول", Color.argb(220, 184, 120, 20))
            return
        }

        if (action == EyeAction.YOUTUBE_TOGGLE_QUALITY) {
            triggerGentleHaptic()
            accessibility.toggleYouTubeQuality(
                preferredHighQuality = currentYoutubeHighQuality
            ) { msg, isError, completedLow ->
                if (isError) {
                    EyeControlStateBus.setError(msg)
                    showFeedbackPill(msg, Color.argb(220, 186, 50, 38))
                } else {
                    EyeControlStateBus.setError("")
                    if (completedLow != null) {
                        EyeControlStateBus.recordAction(action, customLabel = msg)
                    }
                    showFeedbackPill(
                        msg,
                        if (completedLow == true) Color.argb(220, 184, 120, 20)
                        else Color.argb(220, 45, 83, 38)
                    )
                }
            }
            return
        }

        val ok = accessibility.performAction(action)
        if (ok) {
            EyeControlStateBus.setError("")
            EyeControlStateBus.recordAction(action)
            triggerGentleHaptic()
            when (action) {
                EyeAction.LIKE_DOUBLE_TAP -> showFeedbackPill("لايك", Color.argb(220, 216, 96, 61))
                EyeAction.NEXT_VIDEO -> showFeedbackPill("التالي", Color.argb(220, 45, 83, 38))
                EyeAction.PREVIOUS_VIDEO -> showFeedbackPill("السابق", Color.argb(220, 30, 76, 99))
                EyeAction.YOUTUBE_TOGGLE_QUALITY -> Unit
            }
        } else {
            val now = SystemClock.uptimeMillis()
            if (now - lastFeedbackAtMs > 1000L) {
                EyeControlStateBus.setError("تعذّر تنفيذ الحركة الآن")
                lastFeedbackAtMs = now
            }
        }
    }

    private fun triggerGentleHaptic() {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Vibrator::class.java)
            }
            if (vibrator?.hasVibrator() == true) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(VibrationEffect.createOneShot(28L, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(28L)
                }
            }
        }
    }

    private fun showFeedbackPill(label: String, bgColor: Int) {
        if (!Settings.canDrawOverlays(this)) return
        val wm = windowManager ?: return
        mainHandler.removeCallbacks(hideFeedbackRunnable)

        val view = feedbackPillView ?: run {
            val tv = TextView(this).apply {
                textSize = 14f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                val hPad = (18 * resources.displayMetrics.density).toInt()
                val vPad = (9 * resources.displayMetrics.density).toInt()
                setPadding(hPad, vPad, hPad, vPad)
            }
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = (76 * resources.displayMetrics.density).toInt()
            }
            val added = runCatching { wm.addView(tv, params) }.isSuccess
            if (!added) return
            feedbackPillView = tv
            tv
        }

        view.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 999f
            setColor(bgColor)
        }
        view.text = label
        mainHandler.postDelayed(hideFeedbackRunnable, 750L)
    }

    private fun removeFeedbackPill() {
        mainHandler.removeCallbacks(hideFeedbackRunnable)
        val tv = feedbackPillView ?: return
        runCatching { windowManager?.removeView(tv) }
        feedbackPillView = null
    }

    private fun stopAndSelf() {
        if (!isStopping.compareAndSet(false, true)) return
        isStarted.set(false)
        isInferenceBusy.set(false)
        unregisterScreenOffReceiver()
        mainHandler.post {
            removeFeedbackPill()
            val providerToUnbind = cameraProvider
            cameraProvider = null
            runCatching { providerToUnbind?.unbindAll() }

            val landmarkerToClose = faceLandmarker
            faceLandmarker = null
            analyzerExecutor.execute {
                runCatching { landmarkerToClose?.close() }
            }

            EyeControlStateBus.setRunning(running = false)
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelf()
        }
    }

    override fun onDestroy() {
        isStopping.set(true)
        isStarted.set(false)
        isInferenceBusy.set(false)
        unregisterScreenOffReceiver()
        removeFeedbackPill()
        val providerToUnbind = cameraProvider
        cameraProvider = null
        runCatching { providerToUnbind?.unbindAll() }

        val landmarkerToClose = faceLandmarker
        faceLandmarker = null
        runCatching {
            analyzerExecutor.execute {
                runCatching { landmarkerToClose?.close() }
            }
            analyzerExecutor.shutdown()
        }
        EyeControlStateBus.setRunning(running = false)
        super.onDestroy()
    }
}
