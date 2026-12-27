package com.example.eye

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "SaydAccessibility"

/**
 * Real Android AccessibilityService used to:
 *  - Dispatch swipe-up (next video), swipe-down (previous video), and center double-tap (like).
 *  - Track whether YouTube is the active foreground app (package name only) so 3-blink
 *    resolution toggling only activates inside YouTube.
 *  - Automate YouTube's quality menu (144p <-> 720p/480p) strictly on explicit 3-blink demand.
 *
 * Never reads messages, passwords, or content from any other app.
 */
class SaydAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val gestureInFlight = AtomicBoolean(false)
    private val resetFlightRunnable = Runnable { gestureInFlight.set(false) }
    private var youtubeQualityController: YouTubeQualityController? = null

    companion object {
        @Volatile
        var instance: SaydAccessibilityService? = null
            private set

        fun isConnected(): Boolean = instance != null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        youtubeQualityController = YouTubeQualityController(this, mainHandler)
        EyeControlStateBus.setAccessibilityEnabled(true)
        EyeControlStateBus.setYouTubeForeground(isYouTubeActiveNow())
        Log.d(TAG, "Accessibility service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString()
            if (!pkg.isNullOrBlank() && pkg != packageName) {
                EyeControlStateBus.setYouTubeForeground(pkg == YOUTUBE_PACKAGE)
            }
        }
    }

    fun isYouTubeActiveNow(): Boolean {
        val pkg = runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()
        return pkg == YOUTUBE_PACKAGE
    }

    override fun onInterrupt() {
        gestureInFlight.set(false)
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        mainHandler.removeCallbacksAndMessages(null)
        gestureInFlight.set(false)
        youtubeQualityController = null
        instance = null
        EyeControlStateBus.setAccessibilityEnabled(false)
        EyeControlStateBus.setYouTubeForeground(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        gestureInFlight.set(false)
        youtubeQualityController = null
        instance = null
        EyeControlStateBus.setAccessibilityEnabled(false)
        EyeControlStateBus.setYouTubeForeground(false)
        super.onDestroy()
    }

    fun toggleYouTubeQuality(
        preferredHighQuality: Int,
        onStatus: (message: String, isError: Boolean, completedLow: Boolean?) -> Unit
    ): Boolean {
        val controller = youtubeQualityController ?: YouTubeQualityController(this, mainHandler).also {
            youtubeQualityController = it
        }
        val (width, height) = screenSize()
        return controller.toggleQuality(
            preferredHighQuality = preferredHighQuality,
            screenWidth = width,
            screenHeight = height,
            onStatus = onStatus
        )
    }

    fun performAction(action: EyeAction): Boolean {
        if (action == EyeAction.YOUTUBE_TOGGLE_QUALITY) {
            return false // Handled via toggleYouTubeQuality(...) for live status callbacks
        }
        if (!gestureInFlight.compareAndSet(false, true)) {
            Log.d(TAG, "Skipping overlapping gesture: $action")
            return false
        }
        mainHandler.removeCallbacks(resetFlightRunnable)
        mainHandler.postDelayed(resetFlightRunnable, 750L)

        val dispatched = when (action) {
            EyeAction.NEXT_VIDEO -> swipeVertical(startFraction = 0.76f, endFraction = 0.20f, durationMs = 240L)
            EyeAction.PREVIOUS_VIDEO -> swipeVertical(startFraction = 0.24f, endFraction = 0.78f, durationMs = 260L)
            EyeAction.LIKE_DOUBLE_TAP -> performCenterDoubleTap()
            EyeAction.YOUTUBE_TOGGLE_QUALITY -> false
        }
        if (!dispatched) {
            mainHandler.removeCallbacks(resetFlightRunnable)
            gestureInFlight.set(false)
        }
        return dispatched
    }

    private fun screenSize(): Pair<Float, Float> {
        val dm = getSystemService(DisplayManager::class.java)
        val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        display?.getRealMetrics(metrics)
        if (metrics.widthPixels <= 0 || metrics.heightPixels <= 0) {
            metrics.setTo(resources.displayMetrics)
        }
        return metrics.widthPixels.toFloat().coerceAtLeast(360f) to
            metrics.heightPixels.toFloat().coerceAtLeast(640f)
    }

    private fun swipeVertical(startFraction: Float, endFraction: Float, durationMs: Long): Boolean {
        val (width, height) = screenSize()
        val x = width * 0.50f
        val startY = height * startFraction
        val endY = height * endFraction

        val path = Path().apply {
            moveTo(x, startY)
            lineTo(x, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder()
            .addStroke(stroke)
            .build()
        return dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    mainHandler.removeCallbacks(resetFlightRunnable)
                    gestureInFlight.set(false)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    mainHandler.removeCallbacks(resetFlightRunnable)
                    gestureInFlight.set(false)
                }
            },
            mainHandler
        )
    }

    private fun performCenterDoubleTap(): Boolean {
        val (width, height) = screenSize()
        val x = width * 0.50f
        val y = height * 0.46f

        return dispatchSingleTap(
            x = x,
            y = y,
            onDone = { completed ->
                if (!completed) {
                    mainHandler.removeCallbacks(resetFlightRunnable)
                    gestureInFlight.set(false)
                    return@dispatchSingleTap
                }
                mainHandler.postDelayed({
                    val ok2 = dispatchSingleTap(
                        x = x,
                        y = y,
                        onDone = {
                            mainHandler.removeCallbacks(resetFlightRunnable)
                            gestureInFlight.set(false)
                        }
                    )
                    if (!ok2) {
                        mainHandler.removeCallbacks(resetFlightRunnable)
                        gestureInFlight.set(false)
                    }
                }, 65L)
            }
        )
    }

    private fun dispatchSingleTap(
        x: Float,
        y: Float,
        onDone: (Boolean) -> Unit
    ): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 42L)
        val gesture = GestureDescription.Builder()
            .addStroke(stroke)
            .build()
        return dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    onDone(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    onDone(false)
                }
            },
            mainHandler
        )
    }
}
