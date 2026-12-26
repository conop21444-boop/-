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
 * Real Android AccessibilityService used strictly to dispatch swipe-up (next video),
 * swipe-down (previous video), and center double-tap (like) gestures when the user
 * enables Eye Control. Does NOT read screen text or inspect app contents.
 */
class SaydAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val gestureInFlight = AtomicBoolean(false)
    private val resetFlightRunnable = Runnable { gestureInFlight.set(false) }

    companion object {
        @Volatile
        var instance: SaydAccessibilityService? = null
            private set

        fun isConnected(): Boolean = instance != null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        EyeControlStateBus.setAccessibilityEnabled(true)
        Log.d(TAG, "Accessibility service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Deliberately unused: we never read screen content or user messages.
    }

    override fun onInterrupt() {
        gestureInFlight.set(false)
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        mainHandler.removeCallbacksAndMessages(null)
        gestureInFlight.set(false)
        instance = null
        EyeControlStateBus.setAccessibilityEnabled(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        gestureInFlight.set(false)
        instance = null
        EyeControlStateBus.setAccessibilityEnabled(false)
        super.onDestroy()
    }

    fun performAction(action: EyeAction): Boolean {
        if (!gestureInFlight.compareAndSet(false, true)) {
            Log.d(TAG, "Skipping overlapping gesture: $action")
            return false
        }
        // Safety net in case system never calls GestureResultCallback
        mainHandler.removeCallbacks(resetFlightRunnable)
        mainHandler.postDelayed(resetFlightRunnable, 750L)

        val dispatched = when (action) {
            EyeAction.NEXT_VIDEO -> swipeVertical(startFraction = 0.76f, endFraction = 0.20f, durationMs = 240L)
            EyeAction.PREVIOUS_VIDEO -> swipeVertical(startFraction = 0.24f, endFraction = 0.78f, durationMs = 260L)
            EyeAction.LIKE_DOUBLE_TAP -> performCenterDoubleTap()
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
