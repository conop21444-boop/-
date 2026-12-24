package com.example.service

import android.app.Activity
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.widget.Toast
import androidx.core.app.ServiceCompat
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

private const val TAG = "HuntForegroundService"
private const val BURST_INTERVAL_MS = 500L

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

    private lateinit var huntRepository: HuntRepository
    private lateinit var settingsRepository: SettingsRepository
    private val aiPipeline = SaydAiPipeline()

    @Volatile
    private var currentSettings: SaydSettings = SaydSettings()
    private var activeHuntJob: Job? = null
    private var resetButtonJob: Job? = null
    private var settingsJob: Job? = null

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

        // High OCR-sharp resolution (up to 1440px max edge) so tiny URLs/watermarks stay crisp
        val scale = (1440f / maxOf(metrics.widthPixels, metrics.heightPixels).coerceAtLeast(1)).coerceAtMost(1f)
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
                onTapCapture = { triggerHuntCapture() },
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
            var savedHuntId: Long? = null
            try {
                // 1. Capture 1–3 frames in memory spaced 500ms apart (video NEVER pauses!)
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
                    delay(45L)
                    val frame = grabLatestBitmapWithRetry(maxAttempts = 8, delayMs = 60L)
                    floatingButton?.setVisibleForCapture(true)

                    if (frame != null) {
                        val lastKept = capturedFrames.lastOrNull()
                        if (lastKept != null && BitmapUtils.isNearlyIdentical(lastKept, frame)) {
                            // Identical frame — drop duplicate to keep inference fast & sharp
                            frame.recycle()
                        } else {
                            capturedFrames.add(frame)
                        }
                    }
                    if (index < burstTotal) {
                        delay(BURST_INTERVAL_MS)
                    }
                }

                // 2. Switch button to radar-processing morph & keep scrolling silky smooth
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
                        summary = "لم تصل صورة من الشاشة رغم إعادة المحاولة. تأكد من إن الشاشة نشطة وصلاحية الالتقاط مفعّلة.",
                        status = HuntStatus.ERROR.name,
                        frameCount = 0
                    )
                    val id = huntRepository.insertHunt(entity)
                    val saved = entity.copy(id = id)
                    SaydNotificationManager.showHuntResultNotification(this@HuntForegroundService, saved, allowHeadsUp)
                    flashResultState(HuntButtonVisualState.ERROR, lastHuntId = id)
                    return@launch
                }

                // Detect DRM / FLAG_SECURE black frames honestly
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
                    val saved = protectedEntity.copy(id = id)
                    SaydNotificationManager.showHuntResultNotification(this@HuntForegroundService, saved, allowHeadsUp)
                    flashResultState(HuntButtonVisualState.ERROR, lastHuntId = id)
                    return@launch
                }

                // 3. Run OCR -> Search -> Verify entirely on background coroutine
                val outcome = withContext(Dispatchers.IO) {
                    aiPipeline.huntFromFrames(usableFrames)
                }

                // 4. CRITICAL: Auto-save to Room BEFORE posting any notification!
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
                    frameCount = usableFrames.size,
                    errorMessage = outcome.errorMessage,
                    createdAt = now,
                    updatedAt = now
                )
                savedHuntId = huntRepository.insertHunt(entityToSave)
                val persisted = entityToSave.copy(id = savedHuntId)

                // 5. Notify AFTER persistence succeeds
                SaydNotificationManager.showHuntResultNotification(
                    context = this@HuntForegroundService,
                    hunt = persisted,
                    allowHeadsUpForHigh = allowHeadsUp
                )

                // 6. Morph floating button briefly to checkmark / candidate count / error
                when (outcome.status) {
                    HuntStatus.HIGH_CONFIDENCE -> {
                        flashResultState(HuntButtonVisualState.SUCCESS_HIGH, lastHuntId = savedHuntId)
                    }
                    HuntStatus.AMBIGUOUS -> {
                        val badge = outcome.candidates.size.coerceAtLeast(1).toString()
                        flashResultState(HuntButtonVisualState.SUCCESS_AMBIGUOUS, badge = badge, lastHuntId = savedHuntId)
                    }
                    HuntStatus.NOT_FOUND, HuntStatus.ERROR -> {
                        flashResultState(HuntButtonVisualState.ERROR, lastHuntId = savedHuntId)
                    }
                    HuntStatus.PROCESSING -> {
                        flashResultState(HuntButtonVisualState.IDLE, lastHuntId = savedHuntId)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Unexpected hunt pipeline error", e)
                val errEntity = HuntEntity(
                    title = "خطأ أثناء الصيد",
                    summary = e.localizedMessage ?: "حدث خطأ غير متوقع.",
                    status = HuntStatus.ERROR.name,
                    errorMessage = e.localizedMessage
                )
                val id = runCatching { huntRepository.insertHunt(errEntity) }.getOrNull()
                if (id != null) {
                    SaydNotificationManager.showHuntResultNotification(
                        this@HuntForegroundService,
                        errEntity.copy(id = id),
                        allowHeadsUp
                    )
                }
                flashResultState(HuntButtonVisualState.ERROR, lastHuntId = id ?: savedHuntId)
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
            val scaled = BitmapUtils.downscale(cropped, maxEdge = 1440)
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
            delay(2200L)
            floatingButton?.setState(HuntButtonVisualState.IDLE, "")
            ServiceStateBus.setButtonState(
                HuntButtonVisualState.IDLE,
                statusText = getString(R.string.notif_service_text)
            )
        }
    }

    private fun failAndStop(reason: String) {
        Log.e(TAG, reason)
        Toast.makeText(this, reason, Toast.LENGTH_LONG).show()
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
        activeHuntJob?.cancel()
        resetButtonJob?.cancel()
        floatingButton?.hide()
        releaseProjection()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
