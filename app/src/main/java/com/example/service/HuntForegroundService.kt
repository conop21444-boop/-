package com.example.service

import android.Manifest
import android.app.Activity
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.widget.Toast
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.ai.SaydAiPipeline
import com.example.data.CandidateCodec
import com.example.data.HuntEntity
import com.example.data.HuntRepository
import com.example.data.HuntStatus
import com.example.data.SaydDatabase
import com.example.data.SaydSettings
import com.example.data.SettingsRepository
import com.example.eye.EyeControlService
import com.example.eye.EyeControlStateBus
import com.example.eye.SaydAccessibilityService
import com.example.media.BitmapUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min

private const val TAG = "HuntForegroundService"
private const val BURST_INTERVAL_MS = 500L
private const val WATCH_SAMPLE_INTERVAL_MS = 1500L
private const val WATCH_MAX_UNIQUE_FRAMES = 12
private const val WATCH_MAX_DURATION_MS = 60_000L

class HuntForegroundService : Service() {

    companion object {
        const val ACTION_START = "com.example.sayd.ACTION_START"
        const val ACTION_STOP = "com.example.sayd.ACTION_STOP"
        const val ACTION_COPY_URL = "com.example.sayd.ACTION_COPY_URL"

        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"

        fun createStartIntent(context: Context, resultCode: Int, data: Intent): Intent {
            return Intent(context, HuntForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var floatingButton: FloatingHuntButton? = null
    private var regionOverlay: RegionSelectOverlay? = null

    private lateinit var huntRepository: HuntRepository
    private lateinit var settingsRepository: SettingsRepository
    private val aiPipeline = SaydAiPipeline()

    @Volatile
    private var currentSettings: SaydSettings = SaydSettings()
    private var activeHuntJob: Job? = null
    private var watchJob: Job? = null
    private var isWatchingVideo = false
    private val watchedFrames = mutableListOf<Bitmap>()

    private var resetButtonJob: Job? = null
    private var settingsJob: Job? = null
    private var eyeStateJob: Job? = null

    private var captureWidth = 720
    private var captureHeight = 1280
    private var captureDpi = 320

    override fun onCreate() {
        super.onCreate()
        val db = SaydDatabase.getInstance(applicationContext)
        huntRepository = HuntRepository(applicationContext, db.huntDao())
        settingsRepository = SettingsRepository(applicationContext)
        SaydNotificationManager.ensureChannels(this)

        settingsJob = serviceScope.launch {
            settingsRepository.settings.collectLatest { settings ->
                currentSettings = settings
                floatingButton?.updateAppearance(settings.buttonSizeDp, settings.buttonOpacity)
            }
        }
        eyeStateJob = serviceScope.launch {
            EyeControlStateBus.state.collectLatest { snapshot ->
                floatingButton?.setEyeControlRunning(snapshot.isRunning)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopHuntingAndSelf()
                return START_NOT_STICKY
            }

            ACTION_COPY_URL -> {
                val url = intent.getStringExtra(SaydNotificationManager.EXTRA_COPY_URL).orEmpty()
                if (url.isNotBlank()) {
                    val clipboard = getSystemService(ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(ClipData.newPlainText("SAYD Link", url))
                    Toast.makeText(this, getString(R.string.library_copied), Toast.LENGTH_SHORT).show()
                }
                return START_STICKY
            }

            ACTION_START -> {
                try {
                    startForegroundSafe()
                } catch (e: Exception) {
                    Log.e(TAG, "startForeground failed", e)
                    failAndStop("تعذّر تشغيل الخدمة في الخلفية: ${e.localizedMessage ?: "خطأ صلاحيات"}")
                    return START_NOT_STICKY
                }

                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                if (resultCode != Activity.RESULT_OK || resultData == null) {
                    failAndStop("لم تصل موافقة التقاط الشاشة. اضغط تشغيل ووافق على الالتقاط.")
                    return START_NOT_STICKY
                }

                val ok = setupMediaProjection(resultCode, resultData)
                if (!ok) {
                    return START_NOT_STICKY
                }

                showFloatingButton()
                ServiceStateBus.setRunning(true, getString(R.string.notif_service_text), errorMessage = "")
                return START_NOT_STICKY
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundSafe() {
        val notification = SaydNotificationManager.buildServiceNotification(this)
        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            0
        }
        ServiceCompat.startForeground(this, SaydNotificationManager.SERVICE_NOTIF_ID, notification, fgType)
    }

    private fun setupMediaProjection(resultCode: Int, data: Intent): Boolean {
        releaseProjection()

        val displayManager = getSystemService(DisplayManager::class.java)
        val display = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        display?.getRealMetrics(metrics)
        if (metrics.widthPixels <= 0 || metrics.heightPixels <= 0) {
            metrics.setTo(resources.displayMetrics)
        }

        val scale = (1024f / maxOf(metrics.widthPixels, metrics.heightPixels).coerceAtLeast(1)).coerceAtMost(1f)
        captureWidth = (metrics.widthPixels * scale).toInt().coerceAtLeast(360)
        captureHeight = (metrics.heightPixels * scale).toInt().coerceAtLeast(640)
        captureDpi = metrics.densityDpi.coerceAtLeast(160)

        val projectionManager = getSystemService(MediaProjectionManager::class.java)
        if (projectionManager == null) {
            failAndStop("جهازك لا يدعم MediaProjectionManager.")
            return false
        }

        val projection = try {
            projectionManager.getMediaProjection(resultCode, data)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to obtain MediaProjection", e)
            failAndStop("تعذّر بدء التقاط الشاشة: ${e.localizedMessage ?: "صلاحية غير صالحة"}")
            return false
        }
        if (projection == null) {
            failAndStop("أندرويد أرجع جلسة التقاط فارغة. أعد المحاولة.")
            return false
        }

        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                super.onStop()
                mainHandler.post {
                    stopHuntingAndSelf()
                }
            }
        }, mainHandler)

        return try {
            val reader = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 3)
            val vd = projection.createVirtualDisplay(
                "SAYD_HuntDisplay",
                captureWidth,
                captureHeight,
                captureDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                mainHandler
            )
            mediaProjection = projection
            imageReader = reader
            virtualDisplay = vd
            true
        } catch (e: Exception) {
            Log.e(TAG, "createVirtualDisplay failed", e)
            runCatching { projection.stop() }
            failAndStop("تعذّر إنشاء شاشة الالتقاط الافتراضية: ${e.localizedMessage ?: "خطأ"}")
            false
        }
    }

    private fun showFloatingButton() {
        if (floatingButton == null) {
            floatingButton = FloatingHuntButton(
                context = this,
                onTapCapture = {
                    if (isWatchingVideo) {
                        finishVideoWatchAndAnalyze()
                    } else {
                        triggerHuntCapture()
                    }
                },
                onToggleEyeControl = { toggleEyeControlFromMenu() },
                onSelectRegion = { openRegionSelector() },
                onToggleVideoWatch = { toggleVideoWatchMode() },
                onOpenApp = {
                    val intent = Intent(this, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    }
                    startActivity(intent)
                },
                onStopService = { stopHuntingAndSelf() }
            )
        }
        floatingButton?.show(currentSettings.buttonSizeDp, currentSettings.buttonOpacity)
        floatingButton?.setEyeControlRunning(EyeControlStateBus.state.value.isRunning)
    }

    private fun toggleEyeControlFromMenu() {
        if (EyeControlStateBus.state.value.isRunning) {
            runCatching { startService(EyeControlService.createStopIntent(this)) }
                .onFailure { EyeControlStateBus.setRunning(false) }
            Toast.makeText(this, "تم إيقاف التحكم بالعين", Toast.LENGTH_SHORT).show()
            return
        }

        val hasCamera = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        val hasAccessibility = isAccessibilityServiceEnabled()

        if (!hasCamera || !hasAccessibility) {
            val msg = if (!hasCamera) {
                "فعّل صلاحية الكاميرا من صفحة التحكم بالعين"
            } else {
                "فعّل خدمة إمكانية الوصول من صفحة التحكم بالعين"
            }
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            openEyeControlScreenInApp()
            return
        }

        try {
            ContextCompat.startForegroundService(this, EyeControlService.createStartIntent(this))
            Toast.makeText(this, "تم تشغيل التحكم بالعين", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Log.w(TAG, "Background camera FGS start blocked: ${e.message}")
            Toast.makeText(
                this,
                "افتح صفحة التحكم بالعين واضغط تشغيل لأن النظام منع بدء الكاميرا من الخلفية",
                Toast.LENGTH_LONG
            ).show()
            openEyeControlScreenInApp()
        }
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        if (SaydAccessibilityService.isConnected()) return true
        return runCatching {
            val enabled = Settings.Secure.getString(
                contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val expected = "$packageName/${SaydAccessibilityService::class.java.name}"
            enabled.split(':').any { it.equals(expected, ignoreCase = true) }
        }.getOrDefault(false)
    }

    private fun openEyeControlScreenInApp() {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_OPEN_EYE_CONTROL, true)
        }
        runCatching { startActivity(intent) }
    }

    private fun openRegionSelector() {
        if (activeHuntJob?.isActive == true || isWatchingVideo) {
            Toast.makeText(this, "أوقف المهمة الحالية الأول", Toast.LENGTH_SHORT).show()
            return
        }
        floatingButton?.setVisibleForCapture(false)
        regionOverlay?.dismiss()
        regionOverlay = RegionSelectOverlay(
            context = this,
            onConfirmRegion = { normalizedRect ->
                regionOverlay = null
                triggerRegionCapture(normalizedRect)
            },
            onCancel = {
                regionOverlay = null
                floatingButton?.setVisibleForCapture(true)
            }
        )
        regionOverlay?.show()
    }

    private fun triggerRegionCapture(normalizedRect: RectF) {
        resetButtonJob?.cancel()
        val saveThumb = currentSettings.saveThumbnails
        val allowHeadsUp = currentSettings.headsUpForHigh

        activeHuntJob = serviceScope.launch {
            var fullFrame: Bitmap? = null
            var croppedFrame: Bitmap? = null
            try {
                // Wait briefly for RegionSelectOverlay to clear completely before grabbing screen
                delay(140L)
                updateButtonAndBus(
                    HuntButtonVisualState.CAPTURING,
                    burstProgress = "✂",
                    status = "جاري التقاط الجزء المحدد..."
                )
                floatingButton?.setVisibleForCapture(false)
                delay(25L)
                fullFrame = grabLatestBitmapWithRetry(maxAttempts = 5, delayMs = 45L)
                floatingButton?.setVisibleForCapture(true)

                if (fullFrame == null) {
                    val err = HuntEntity(
                        title = "لم يُلتقط الجزء المحدد",
                        summary = "تعذّر سحب فريم من الشاشة بعد تحديد المنطقة.",
                        status = HuntStatus.ERROR.name,
                        frameCount = 0
                    )
                    val id = huntRepository.insertHunt(err)
                    flashResultState(HuntButtonVisualState.ERROR, lastHuntId = id)
                    return@launch
                }

                croppedFrame = cropNormalizedRegion(fullFrame, normalizedRect)
                if (BitmapUtils.isLikelyBlackOrProtected(croppedFrame)) {
                    val thumb = if (saveThumb) BitmapUtils.saveThumbnail(applicationContext, croppedFrame) else null
                    val err = HuntEntity(
                        title = "الجزء المحدد محمي/أسود",
                        summary = "التطبيق المعروض منع التقاط الفريم (حماية DRM أو FLAG_SECURE).",
                        status = HuntStatus.ERROR.name,
                        thumbnailPath = thumb,
                        frameCount = 1
                    )
                    val id = huntRepository.insertHunt(err)
                    flashResultState(HuntButtonVisualState.ERROR, lastHuntId = id)
                    return@launch
                }

                updateButtonAndBus(HuntButtonVisualState.PROCESSING, status = "جاري قراءة الجزء المحدد والبحث...")
                SaydNotificationManager.updateServiceNotification(
                    this@HuntForegroundService,
                    getString(R.string.app_name),
                    "جاري قراءة الجزء المحدد والبحث..."
                )

                val thumbPath = if (saveThumb) BitmapUtils.saveThumbnail(applicationContext, croppedFrame) else null
                val outcome = withContext(Dispatchers.IO) {
                    aiPipeline.huntFromFrames(listOf(croppedFrame))
                }
                persistAndNotifySingleOutcome(outcome, thumbPath, frameCount = 1, allowHeadsUp = allowHeadsUp)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Region capture failed", e)
                flashResultState(HuntButtonVisualState.ERROR)
            } finally {
                floatingButton?.setVisibleForCapture(true)
                croppedFrame?.let { if (it !== fullFrame && !it.isRecycled) it.recycle() }
                fullFrame?.let { if (!it.isRecycled) it.recycle() }
                SaydNotificationManager.updateServiceNotification(
                    this@HuntForegroundService,
                    getString(R.string.notif_service_title),
                    getString(R.string.notif_service_text)
                )
            }
        }
    }

    private fun cropNormalizedRegion(source: Bitmap, rect: RectF): Bitmap {
        val left = (rect.left * source.width).toInt().coerceIn(0, source.width - 1)
        val top = (rect.top * source.height).toInt().coerceIn(0, source.height - 1)
        val right = (rect.right * source.width).toInt().coerceIn(left + 1, source.width)
        val bottom = (rect.bottom * source.height).toInt().coerceIn(top + 1, source.height)
        val width = max(1, right - left)
        val height = max(1, bottom - top)
        val cropped = Bitmap.createBitmap(source, left, top, width, height)
        // Upscale tiny crops gently for sharper OCR on small URLs/text
        return if (max(cropped.width, cropped.height) < 600) {
            val scale = (900f / max(cropped.width, cropped.height)).coerceAtMost(2.5f)
            val scaled = Bitmap.createScaledBitmap(
                cropped,
                max(1, (cropped.width * scale).toInt()),
                max(1, (cropped.height * scale).toInt()),
                true
            )
            if (scaled !== cropped) cropped.recycle()
            scaled
        } else {
            cropped
        }
    }

    private fun toggleVideoWatchMode() {
        if (isWatchingVideo) {
            finishVideoWatchAndAnalyze()
        } else {
            startVideoWatchMode()
        }
    }

    private fun startVideoWatchMode() {
        if (activeHuntJob?.isActive == true) {
            Toast.makeText(this, "انتظر انتهاء التحليل الحالي", Toast.LENGTH_SHORT).show()
            return
        }
        resetButtonJob?.cancel()
        clearWatchedFrames()
        isWatchingVideo = true
        updateButtonAndBus(
            HuntButtonVisualState.WATCHING,
            burstProgress = "0",
            status = "بيراقب الفيديو… دوس الزرار لما يخلص"
        )
        SaydNotificationManager.updateServiceNotification(
            this,
            "SAYD بيراقب الفيديو...",
            "دوس الزرار العائم لما الفيديو يخلص عشان يحلل كل اللينكات"
        )
        Toast.makeText(this, "بدأ يراقب الفيديو — دوس الزرار العائم تاني لما يخلص", Toast.LENGTH_SHORT).show()

        watchJob = serviceScope.launch {
            val startTime = System.currentTimeMillis()
            while (isWatchingVideo) {
                val elapsed = System.currentTimeMillis() - startTime
                if (elapsed >= WATCH_MAX_DURATION_MS || watchedFrames.size >= WATCH_MAX_UNIQUE_FRAMES) {
                    finishVideoWatchAndAnalyze()
                    return@launch
                }

                floatingButton?.setVisibleForCapture(false)
                delay(40L)
                val frame = grabLatestBitmapWithRetry(maxAttempts = 4, delayMs = 50L)
                floatingButton?.setVisibleForCapture(true)

                if (frame != null) {
                    if (BitmapUtils.isLikelyBlackOrProtected(frame)) {
                        frame.recycle()
                    } else {
                        val last = watchedFrames.lastOrNull()
                        if (last != null && BitmapUtils.isNearlyIdentical(last, frame, threshold = 4.0)) {
                            frame.recycle()
                        } else {
                            // Keep watch frames compact (800px) so multi-frame Gemini requests stay fast
                            val compact = BitmapUtils.downscale(frame, maxEdge = 800)
                            if (compact !== frame) frame.recycle()
                            watchedFrames.add(compact)
                            updateButtonAndBus(
                                HuntButtonVisualState.WATCHING,
                                burstProgress = watchedFrames.size.toString(),
                                status = "التقط ${watchedFrames.size} لقطات مختلفة… دوس الزرار للتحليل"
                            )
                        }
                    }
                }
                delay(WATCH_SAMPLE_INTERVAL_MS)
            }
        }
    }

    private fun finishVideoWatchAndAnalyze() {
        if (!isWatchingVideo) return
        isWatchingVideo = false
        watchJob?.cancel()
        watchJob = null

        val framesSnapshot = watchedFrames.toList()
        watchedFrames.clear()

        val saveThumb = currentSettings.saveThumbnails
        val allowHeadsUp = currentSettings.headsUpForHigh

        activeHuntJob = serviceScope.launch {
            try {
                floatingButton?.setVisibleForCapture(true)
                updateButtonAndBus(
                    HuntButtonVisualState.PROCESSING,
                    status = "جاري تحليل ${framesSnapshot.size} لقطات واستخراج الروابط..."
                )
                SaydNotificationManager.updateServiceNotification(
                    this@HuntForegroundService,
                    getString(R.string.app_name),
                    "جاري تحليل الفيديو واستخراج الروابط وتسميتها..."
                )

                if (framesSnapshot.isEmpty()) {
                    val err = HuntEntity(
                        title = "لم تُلتقط لقطات من الفيديو",
                        summary = "إما إن الفيديو لم يُعرض بشكل واضح أو التطبيق منع الالتقاط (DRM).",
                        status = HuntStatus.ERROR.name,
                        frameCount = 0
                    )
                    val id = huntRepository.insertHunt(err)
                    flashResultState(HuntButtonVisualState.ERROR, lastHuntId = id)
                    return@launch
                }

                val sharedThumbPath = if (saveThumb) {
                    BitmapUtils.saveThumbnail(applicationContext, framesSnapshot.first())
                } else {
                    null
                }

                val outcomes = withContext(Dispatchers.IO) {
                    aiPipeline.huntMultiFromVideoFrames(framesSnapshot)
                }

                val savedEntities = mutableListOf<HuntEntity>()
                val now = System.currentTimeMillis()
                outcomes.forEachIndexed { idx, outcome ->
                    val entity = HuntEntity(
                        title = outcome.title,
                        url = outcome.url,
                        domain = outcome.domain,
                        ocrText = outcome.ocrText,
                        searchQuery = outcome.searchQuery,
                        summary = outcome.summary,
                        status = outcome.status.name,
                        candidatesJson = CandidateCodec.encode(outcome.candidates),
                        httpStatus = outcome.httpStatus,
                        sourceType = outcome.sourceType,
                        thumbnailPath = if (idx == 0) sharedThumbPath else null,
                        frameCount = framesSnapshot.size,
                        errorMessage = outcome.errorMessage,
                        createdAt = now + idx,
                        updatedAt = now + idx
                    )
                    val id = huntRepository.insertHunt(entity)
                    savedEntities.add(entity.copy(id = id))
                }

                val highCount = savedEntities.count { it.statusEnum == HuntStatus.HIGH_CONFIDENCE }
                val ambiguousCount = savedEntities.count { it.statusEnum == HuntStatus.AMBIGUOUS }
                val lastId = savedEntities.firstOrNull()?.id

                // Only notify if multiple items were discovered or choices are needed;
                // a single confirmed/failed result relies cleanly on the 3-second icon check/X.
                if (savedEntities.size > 1 || ambiguousCount > 0) {
                    SaydNotificationManager.showBatchResultNotification(
                        context = this@HuntForegroundService,
                        hunts = savedEntities,
                        allowHeadsUpForHigh = false
                    )
                }

                when {
                    highCount > 0 -> flashResultState(HuntButtonVisualState.SUCCESS_HIGH, lastHuntId = lastId)
                    ambiguousCount > 0 ->
                        flashResultState(
                            HuntButtonVisualState.SUCCESS_AMBIGUOUS,
                            badge = savedEntities.size.toString(),
                            lastHuntId = lastId
                        )
                    else -> flashResultState(HuntButtonVisualState.ERROR, lastHuntId = lastId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Whole-video analysis failed", e)
                flashResultState(HuntButtonVisualState.ERROR)
            } finally {
                framesSnapshot.forEach { if (!it.isRecycled) it.recycle() }
                SaydNotificationManager.updateServiceNotification(
                    this@HuntForegroundService,
                    getString(R.string.notif_service_title),
                    getString(R.string.notif_service_text)
                )
            }
        }
    }

    private fun triggerHuntCapture() {
        if (activeHuntJob?.isActive == true) {
            Toast.makeText(this, "لسه بنفحص اللقطة اللي قبلها...", Toast.LENGTH_SHORT).show()
            return
        }
        resetButtonJob?.cancel()

        val burstTotal = currentSettings.burstCount.coerceIn(1, 3)
        val saveThumb = currentSettings.saveThumbnails
        val allowHeadsUp = currentSettings.headsUpForHigh

        activeHuntJob = serviceScope.launch {
            val capturedFrames = mutableListOf<Bitmap>()
            try {
                for (index in 1..burstTotal) {
                    val progress = if (burstTotal > 1) "$index/$burstTotal" else ""
                    updateButtonAndBus(
                        HuntButtonVisualState.CAPTURING,
                        burstProgress = progress,
                        status = getString(R.string.notif_service_capturing)
                    )
                    SaydNotificationManager.updateServiceNotification(
                        this@HuntForegroundService,
                        getString(R.string.app_name),
                        getString(R.string.notif_service_capturing)
                    )

                    floatingButton?.setVisibleForCapture(false)
                    delay(25L)
                    val frame = grabLatestBitmapWithRetry(maxAttempts = 5, delayMs = 45L)
                    floatingButton?.setVisibleForCapture(true)

                    if (frame != null) {
                        val lastKept = capturedFrames.lastOrNull()
                        if (lastKept != null && BitmapUtils.isNearlyIdentical(lastKept, frame)) {
                            frame.recycle()
                        } else {
                            capturedFrames.add(frame)
                        }
                    }
                    if (index < burstTotal) {
                        delay(BURST_INTERVAL_MS)
                    }
                }

                updateButtonAndBus(
                    HuntButtonVisualState.PROCESSING,
                    status = getString(R.string.notif_service_processing)
                )
                SaydNotificationManager.updateServiceNotification(
                    this@HuntForegroundService,
                    getString(R.string.app_name),
                    getString(R.string.notif_service_processing)
                )

                if (capturedFrames.isEmpty()) {
                    val entity = HuntEntity(
                        title = "لم يُلتقط فريم",
                        summary = "لم تصل صورة من الشاشة رغم إعادة المحاولة.",
                        status = HuntStatus.ERROR.name,
                        frameCount = 0
                    )
                    val id = huntRepository.insertHunt(entity)
                    flashResultState(HuntButtonVisualState.ERROR, lastHuntId = id)
                    return@launch
                }

                val usableFrames = capturedFrames.filterNot { BitmapUtils.isLikelyBlackOrProtected(it) }
                val bestPreview = usableFrames.firstOrNull() ?: capturedFrames.first()
                val thumbnailPath = if (saveThumb) {
                    BitmapUtils.saveThumbnail(applicationContext, bestPreview)
                } else {
                    null
                }

                if (usableFrames.isEmpty()) {
                    val protectedEntity = HuntEntity(
                        title = "الشاشة محمية من الالتقاط",
                        summary = "التطبيق المعروض منع التقاط الفريم (حماية DRM أو FLAG_SECURE)، فظهرت الصورة سوداء.",
                        status = HuntStatus.ERROR.name,
                        thumbnailPath = thumbnailPath,
                        frameCount = capturedFrames.size,
                        errorMessage = "All captured frames were black (FLAG_SECURE)"
                    )
                    val id = huntRepository.insertHunt(protectedEntity)
                    flashResultState(HuntButtonVisualState.ERROR, lastHuntId = id)
                    return@launch
                }

                val outcome = withContext(Dispatchers.IO) {
                    aiPipeline.huntFromFrames(usableFrames)
                }
                persistAndNotifySingleOutcome(outcome, thumbnailPath, frameCount = usableFrames.size, allowHeadsUp = allowHeadsUp)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Unexpected hunt pipeline error", e)
                flashResultState(HuntButtonVisualState.ERROR)
            } finally {
                floatingButton?.setVisibleForCapture(true)
                capturedFrames.forEach { if (!it.isRecycled) it.recycle() }
                SaydNotificationManager.updateServiceNotification(
                    this@HuntForegroundService,
                    getString(R.string.notif_service_title),
                    getString(R.string.notif_service_text)
                )
            }
        }
    }

    private suspend fun persistAndNotifySingleOutcome(
        outcome: com.example.ai.HuntOutcome,
        thumbnailPath: String?,
        frameCount: Int,
        allowHeadsUp: Boolean
    ) {
        val now = System.currentTimeMillis()
        val entityToSave = HuntEntity(
            title = outcome.title,
            url = outcome.url,
            domain = outcome.domain,
            ocrText = outcome.ocrText,
            searchQuery = outcome.searchQuery,
            summary = outcome.summary,
            status = outcome.status.name,
            candidatesJson = CandidateCodec.encode(outcome.candidates),
            httpStatus = outcome.httpStatus,
            sourceType = outcome.sourceType,
            thumbnailPath = thumbnailPath,
            frameCount = frameCount,
            errorMessage = outcome.errorMessage,
            createdAt = now,
            updatedAt = now
        )
        val savedHuntId = huntRepository.insertHunt(entityToSave)
        val persisted = entityToSave.copy(id = savedHuntId)

        // Confirmed link -> ZERO notification, only 3-second green checkmark on floating icon.
        // Failed / not found -> ZERO notification, only 3-second red X on floating icon.
        // Ambiguous (multiple choices) -> keep one silent notification so user can choose later.
        when (outcome.status) {
            HuntStatus.HIGH_CONFIDENCE -> {
                flashResultState(HuntButtonVisualState.SUCCESS_HIGH, lastHuntId = savedHuntId)
            }
            HuntStatus.AMBIGUOUS -> {
                SaydNotificationManager.showHuntResultNotification(
                    context = this,
                    hunt = persisted,
                    allowHeadsUpForHigh = false
                )
                flashResultState(
                    HuntButtonVisualState.SUCCESS_AMBIGUOUS,
                    badge = outcome.candidates.size.coerceAtLeast(1).toString(),
                    lastHuntId = savedHuntId
                )
            }
            HuntStatus.NOT_FOUND, HuntStatus.ERROR -> {
                flashResultState(HuntButtonVisualState.ERROR, lastHuntId = savedHuntId)
            }
            HuntStatus.PROCESSING -> {
                flashResultState(HuntButtonVisualState.IDLE, lastHuntId = savedHuntId)
            }
        }
    }

    private suspend fun grabLatestBitmapWithRetry(
        maxAttempts: Int = 8,
        delayMs: Long = 60L
    ): Bitmap? {
        repeat(maxAttempts) { attempt ->
            val bitmap = withContext(Dispatchers.Default) { grabLatestBitmap() }
            if (bitmap != null) return bitmap
            if (attempt < maxAttempts - 1) delay(delayMs)
        }
        return null
    }

    private fun grabLatestBitmap(): Bitmap? {
        val reader = imageReader ?: return null
        val image = try {
            reader.acquireLatestImage()
        } catch (e: Exception) {
            Log.w(TAG, "acquireLatestImage failed: ${e.message}")
            null
        } ?: return null

        return try {
            val plane = image.planes[0]
            val buffer: ByteBuffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * image.width

            val tempBitmap = Bitmap.createBitmap(
                image.width + rowPadding / pixelStride,
                image.height,
                Bitmap.Config.ARGB_8888
            )
            buffer.rewind()
            tempBitmap.copyPixelsFromBuffer(buffer)

            val cropped = if (rowPadding > 0) {
                Bitmap.createBitmap(tempBitmap, 0, 0, image.width, image.height).also {
                    tempBitmap.recycle()
                }
            } else {
                tempBitmap
            }
            val scaled = BitmapUtils.downscale(cropped, maxEdge = 1024)
            if (scaled !== cropped) cropped.recycle()
            scaled
        } catch (e: Exception) {
            Log.w(TAG, "Bitmap conversion failed: ${e.message}")
            null
        } finally {
            image.close()
        }
    }

    private fun updateButtonAndBus(
        state: HuntButtonVisualState,
        burstProgress: String = "",
        status: String = ""
    ) {
        floatingButton?.setState(state, burstProgress)
        ServiceStateBus.setButtonState(state, burstProgress = burstProgress, statusText = status)
    }

    private fun flashResultState(
        state: HuntButtonVisualState,
        badge: String = "",
        lastHuntId: Long? = null
    ) {
        floatingButton?.setState(state, badge)
        ServiceStateBus.setButtonState(state, burstProgress = badge, lastHuntId = lastHuntId)
        resetButtonJob?.cancel()
        resetButtonJob = serviceScope.launch {
            delay(3000L)
            floatingButton?.setState(HuntButtonVisualState.IDLE, "")
            ServiceStateBus.setButtonState(
                HuntButtonVisualState.IDLE,
                statusText = getString(R.string.notif_service_text)
            )
        }
    }

    private fun clearWatchedFrames() {
        watchedFrames.forEach { if (!it.isRecycled) it.recycle() }
        watchedFrames.clear()
    }

    private fun failAndStop(reason: String) {
        Log.e(TAG, reason)
        Toast.makeText(this, reason, Toast.LENGTH_LONG).show()
        regionOverlay?.dismiss()
        regionOverlay = null
        isWatchingVideo = false
        watchJob?.cancel()
        clearWatchedFrames()
        releaseProjection()
        floatingButton?.hide()
        floatingButton = null
        ServiceStateBus.setRunning(false, statusText = "", errorMessage = reason)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun releaseProjection() {
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
    }

    private fun stopHuntingAndSelf() {
        activeHuntJob?.cancel()
        watchJob?.cancel()
        isWatchingVideo = false
        clearWatchedFrames()
        regionOverlay?.dismiss()
        regionOverlay = null
        resetButtonJob?.cancel()
        floatingButton?.hide()
        floatingButton = null
        releaseProjection()
        ServiceStateBus.setRunning(false, statusText = "", errorMessage = "")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        settingsJob?.cancel()
        eyeStateJob?.cancel()
        activeHuntJob?.cancel()
        watchJob?.cancel()
        clearWatchedFrames()
        regionOverlay?.dismiss()
        resetButtonJob?.cancel()
        floatingButton?.hide()
        releaseProjection()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
