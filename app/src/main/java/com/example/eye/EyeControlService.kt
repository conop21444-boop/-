package com.example.eye

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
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
 * Foreground camera service running on-device MediaPipe Face Landmarker offline
 * to detect:
 *  - 3 consecutive both-eye blinks -> Like (center double-tap)
 *  - User's real left eye closed + right eye looking down -> Next video (swipe up)
 *  - User's real left eye closed + right eye looking strongly up -> Previous video (swipe down)
 *
 * Zero camera frames are ever saved, recorded, or transmitted off the device.
 */
class EyeControlService : LifecycleService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val analyzerExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val engine = EyeGestureEngine()
    private val isStopping = AtomicBoolean(false)
    private val isStarted = AtomicBoolean(false)

    @Volatile
    private var currentSwapEyes: Boolean = false

    @Volatile
    private var faceLandmarker: FaceLandmarker? = null

    private var cameraProvider: ProcessCameraProvider? = null
    private var lastFrameTimestampMs: Long = 0L
    private var lastAnalyzedWallMs: Long = 0L
    private var lastFeedbackAtMs: Long = 0L

    private var windowManager: WindowManager? = null
    private var feedbackPillView: TextView? = null
    private val hideFeedbackRunnable = Runnable { removeFeedbackPill() }

    companion object {
        const val ACTION_START = "com.example.eye.ACTION_START"
        const val ACTION_STOP = "com.example.eye.ACTION_STOP"

        private const val CHANNEL_ID = "sayd_eye_control"
        private const val NOTIFICATION_ID = 6200
        private const val MIN_FRAME_INTERVAL_MS = 48L // ~21 FPS cap to balance responsiveness & battery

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

        lifecycleScope.launch {
            SettingsRepository(applicationContext).settings.collectLatest { s ->
                currentSwapEyes = s.eyeSwapEyes
                engine.configure(
                    sensitivity = EyeSensitivity.fromName(s.eyeSensitivity),
                    swapEyes = s.eyeSwapEyes
                )
            }
        }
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
            .setContentText("الكاميرا تعمل محليًا فقط بدون تسجيل أو رفع")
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

    private fun initFaceLandmarkerAndCamera() {
        analyzerExecutor.execute {
            try {
                if (isStopping.get()) return@execute
                val baseOptions = BaseOptions.builder()
                    .setModelAssetPath("face_landmarker.task")
                    .build()

                val options = FaceLandmarker.FaceLandmarkerOptions.builder()
                    .setBaseOptions(baseOptions)
                    .setRunningMode(RunningMode.LIVE_STREAM)
                    .setNumFaces(1)
                    .setMinFaceDetectionConfidence(0.5f)
                    .setMinFacePresenceConfidence(0.5f)
                    .setMinTrackingConfidence(0.5f)
                    .setOutputFaceBlendshapes(true)
                    .setResultListener { result, _ ->
                        handleLandmarkerResult(result)
                    }
                    .setErrorListener { error ->
                        Log.e(TAG, "FaceLandmarker error", error)
                        if (!isStopping.get()) {
                            EyeControlStateBus.setError("تعذّر تحليل الوجه، جرّب إضاءة أوضح")
                        }
                    }
                    .build()

                val created = FaceLandmarker.createFromOptions(applicationContext, options)
                if (isStopping.get()) {
                    runCatching { created.close() }
                    return@execute
                }
                faceLandmarker = created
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

                val resolutionSelector = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(480, 360),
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

                // Monitor real-world camera errors (e.g., another app / video call takes the camera)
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
                    showFeedbackPill("انقطعت الكاميرا")
                    stopAndSelf()
                }

                Log.d(TAG, "Front camera bound for eye tracking")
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

    private fun analyzeFrame(imageProxy: ImageProxy) {
        try {
            if (isStopping.get()) return
            val landmarker = faceLandmarker ?: return
            val now = SystemClock.uptimeMillis()
            if (now - lastAnalyzedWallMs < MIN_FRAME_INTERVAL_MS) return
            lastAnalyzedWallMs = now

            val rawBitmap = imageProxy.toBitmap()
            val rotation = imageProxy.imageInfo.rotationDegrees
            val orientedBitmap = if (rotation != 0) {
                val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
                val rotated = Bitmap.createBitmap(
                    rawBitmap,
                    0,
                    0,
                    rawBitmap.width,
                    rawBitmap.height,
                    matrix,
                    false
                )
                if (rotated !== rawBitmap && !rawBitmap.isRecycled) {
                    rawBitmap.recycle()
                }
                rotated
            } else {
                rawBitmap
            }

            val timestampMs = if (now <= lastFrameTimestampMs) lastFrameTimestampMs + 1L else now
            lastFrameTimestampMs = timestampMs

            val mpImage = BitmapImageBuilder(orientedBitmap).build()
            landmarker.detectAsync(mpImage, timestampMs)
        } catch (e: Exception) {
            Log.w(TAG, "Frame analysis skipped: ${e.message}")
        } finally {
            imageProxy.close()
        }
    }

    private fun handleLandmarkerResult(result: FaceLandmarkerResult) {
        if (isStopping.get()) return
        val blendshapesOptional = result.faceBlendshapes()
        if (!blendshapesOptional.isPresent || blendshapesOptional.get().isEmpty()) {
            EyeControlStateBus.updateLive(
                faceDetected = false,
                leftEyeClosed = false,
                rightEyeClosed = false,
                rightGaze = EyeGazeDirection.NONE,
                blinkCount = 0,
                leftBlinkScore = 0f,
                rightBlinkScore = 0f,
                rightDownScore = 0f,
                rightUpScore = 0f
            )
            return
        }

        val categories = blendshapesOptional.get()[0]
        var eyeBlinkLeft = 0f
        var eyeBlinkRight = 0f
        var eyeLookDownRight = 0f
        var eyeLookUpRight = 0f
        var eyeLookDownLeft = 0f
        var eyeLookUpLeft = 0f

        for (cat in categories) {
            when (cat.categoryName()) {
                "eyeBlinkLeft" -> eyeBlinkLeft = cat.score()
                "eyeBlinkRight" -> eyeBlinkRight = cat.score()
                "eyeLookDownRight" -> eyeLookDownRight = cat.score()
                "eyeLookUpRight" -> eyeLookUpRight = cat.score()
                "eyeLookDownLeft" -> eyeLookDownLeft = cat.score()
                "eyeLookUpLeft" -> eyeLookUpLeft = cat.score()
            }
        }

        val swap = currentSwapEyes
        val gazeDown = if (swap) eyeLookDownLeft else eyeLookDownRight
        val gazeUp = if (swap) eyeLookUpLeft else eyeLookUpRight
        val sampleTimeMs = result.timestampMs().takeIf { it > 0L } ?: SystemClock.uptimeMillis()

        val output = engine.process(
            EyeFrameSample(
                leftBlink = eyeBlinkLeft,
                rightBlink = eyeBlinkRight,
                rightLookDown = gazeDown,
                rightLookUp = gazeUp,
                timestampMs = sampleTimeMs
            )
        )

        val effectiveLeftBlink = if (swap) eyeBlinkRight else eyeBlinkLeft
        val effectiveRightBlink = if (swap) eyeBlinkLeft else eyeBlinkRight

        EyeControlStateBus.updateLive(
            faceDetected = true,
            leftEyeClosed = output.leftEyeClosed,
            rightEyeClosed = output.rightEyeClosed,
            rightGaze = output.rightGaze,
            blinkCount = output.blinkCount,
            leftBlinkScore = effectiveLeftBlink,
            rightBlinkScore = effectiveRightBlink,
            rightDownScore = gazeDown,
            rightUpScore = gazeUp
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
            showFeedbackPill("فعّل إمكانية الوصول")
            return
        }

        val ok = accessibility.performAction(action)
        if (ok) {
            EyeControlStateBus.setError("")
            EyeControlStateBus.recordAction(action)
            triggerGentleHaptic()
            showFeedbackPill(
                when (action) {
                    EyeAction.LIKE_DOUBLE_TAP -> "لايك"
                    EyeAction.NEXT_VIDEO -> "التالي"
                    EyeAction.PREVIOUS_VIDEO -> "السابق"
                }
            )
        } else {
            val now = SystemClock.uptimeMillis()
            if (now - lastFeedbackAtMs > 1200L) {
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
                    vibrator.vibrate(VibrationEffect.createOneShot(35L, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(35L)
                }
            }
        }
    }

    private fun showFeedbackPill(label: String) {
        if (!Settings.canDrawOverlays(this)) return
        val wm = windowManager ?: return
        mainHandler.removeCallbacks(hideFeedbackRunnable)

        val view = feedbackPillView ?: TextView(this).apply {
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            val hPad = (18 * resources.displayMetrics.density).toInt()
            val vPad = (9 * resources.displayMetrics.density).toInt()
            setPadding(hPad, vPad, hPad, vPad)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 999f
                setColor(Color.argb(215, 36, 78, 32))
            }
        }.also { tv ->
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
            runCatching { wm.addView(tv, params) }
            feedbackPillView = tv
        }

        view.text = label
        mainHandler.postDelayed(hideFeedbackRunnable, 950L)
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
