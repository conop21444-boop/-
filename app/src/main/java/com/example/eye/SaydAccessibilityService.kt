package com.example.eye

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.example.voice.ScreenNodeEntry
import com.example.voice.ScreenSnapshot
import com.example.voice.ScreenSnapshotReader
import com.example.voice.VoiceAgentStateBus
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "SaydAccessibility"

/**
 * Preserves the existing class name so Samsung users keep their enabled Accessibility toggle
 * when updating from earlier versions.
 *
 * Upgraded capabilities:
 * - Reads active window + dialogs/bottom-sheets/popups (excluding our own overlay).
 * - Node tap with parent-walk + safe clamped coordinate fallback.
 * - Long-press node support.
 * - Smart text entry: ACTION_SET_TEXT with automatic Clipboard PASTE fallback (fixes Compose/WebView apps like Claude/ChatGPT/Gmail).
 * - Smart scrolling: tries native ACTION_SCROLL_FORWARD/BACKWARD on the largest scrollable container first, then smooth swipe gesture.
 * - Keyboard dismiss & IME enter submission.
 */
class SaydAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val gestureInFlight = AtomicBoolean(false)
    private val resetFlightRunnable = Runnable { gestureInFlight.set(false) }
    private val nodeLock = Any()

    private var lastNodeMap: Map<Int, AccessibilityNodeInfo> = emptyMap()
    private var lastScreenNodes: List<ScreenNodeEntry> = emptyList()

    companion object {
        @Volatile
        var instance: SaydAccessibilityService? = null
            private set

        fun isConnected(): Boolean = instance != null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        VoiceAgentStateBus.setAccessibilityEnabled(true)
        Log.d(TAG, "Voice AccessibilityService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Strictly on-demand: snapshots are only taken when the user issues a voice/text command.
    }

    override fun onInterrupt() {
        gestureInFlight.set(false)
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        teardown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        teardown()
        super.onDestroy()
    }

    private fun teardown() {
        mainHandler.removeCallbacksAndMessages(null)
        gestureInFlight.set(false)
        synchronized(nodeLock) {
            lastNodeMap = emptyMap()
            lastScreenNodes = emptyList()
        }
        instance = null
        VoiceAgentStateBus.setAccessibilityEnabled(false)
    }

    fun captureScreenSnapshot(): ScreenSnapshot {
        val roots = collectVisibleRoots()
        val (snapshot, nodeMap) = ScreenSnapshotReader.captureFromRoots(roots, packageName)
        synchronized(nodeLock) {
            lastNodeMap = nodeMap
            lastScreenNodes = snapshot.nodes
        }
        return snapshot
    }

    private fun collectVisibleRoots(): List<AccessibilityNodeInfo> {
        val list = mutableListOf<AccessibilityNodeInfo>()
        runCatching {
            val winList = windows
            if (!winList.isNullOrEmpty()) {
                winList
                    .filter { it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD }
                    .sortedBy { it.layer }
                    .forEach { w ->
                        runCatching { w.root }.getOrNull()?.let { root ->
                            val pkg = runCatching { root.packageName?.toString() }.getOrNull()
                            if (pkg != packageName) {
                                list += root
                            }
                        }
                    }
            }
        }
        if (list.isEmpty()) {
            runCatching { rootInActiveWindow }.getOrNull()?.let { list += it }
        }
        return list
    }

    /**
     * Draws a crisp, non-interactive amber-green touch ripple directly over the tapped
     * coordinate using TYPE_ACCESSIBILITY_OVERLAY so the user clearly sees every AI action.
     */
    private fun showTouchRipple(x: Float, y: Float, isLongPress: Boolean = false) {
        mainHandler.post {
            val wm = getSystemService(WindowManager::class.java) ?: return@post
            val radiusPx = (resources.displayMetrics.density * if (isLongPress) 38f else 28f).toInt().coerceAtLeast(36)
            val sizePx = radiusPx * 2
            val rippleView = object : View(this) {
                private var progress = 0f
                private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = resources.displayMetrics.density * 3.2f
                    color = Color.parseColor(if (isLongPress) "#D8AA55" else "#D8603D")
                }
                private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    color = Color.parseColor(if (isLongPress) "#44D8AA55" else "#44D8603D")
                }

                override fun onDraw(canvas: Canvas) {
                    super.onDraw(canvas)
                    val cx = width / 2f
                    val cy = height / 2f
                    val alpha = ((1f - progress) * 255).toInt().coerceIn(0, 255)
                    val curRadius = (radiusPx * (0.35f + 0.60f * progress)).coerceAtLeast(6f)
                    fillPaint.alpha = (alpha * 0.45f).toInt()
                    strokePaint.alpha = alpha
                    canvas.drawCircle(cx, cy, curRadius, fillPaint)
                    canvas.drawCircle(cx, cy, curRadius, strokePaint)
                    if (progress < 1f) {
                        progress = (progress + 0.08f).coerceAtMost(1f)
                        postInvalidateOnAnimation()
                    }
                }
            }
            val params = WindowManager.LayoutParams(
                sizePx,
                sizePx,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                this.x = (x - radiusPx).toInt()
                this.y = (y - radiusPx).toInt()
            }
            runCatching { wm.addView(rippleView, params) }
                .onSuccess {
                    mainHandler.postDelayed({
                        runCatching { wm.removeView(rippleView) }
                    }, 480L)
                }
        }
    }

    fun performBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun performHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
    fun performRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)
    fun performNotifications(): Boolean = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
    fun performQuickSettings(): Boolean = performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)

    fun performLockScreen(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        } else {
            false
        }
    }

    fun performTakeScreenshot(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
        } else {
            false
        }
    }

    fun tapPercent(xPercent: Float, yPercent: Float): Boolean {
        val (w, h) = screenSize()
        val x = (w * (xPercent.coerceIn(1f, 99f) / 100f))
        val y = (h * (yPercent.coerceIn(1f, 99f) / 100f))
        return tapPoint(x, y)
    }

    fun dismissKeyboard(): Boolean {
        return runCatching { performGlobalAction(GLOBAL_ACTION_BACK) }.getOrDefault(false)
    }

    fun tapNodeById(nodeId: Int): Boolean {
        val (entry, node) = synchronized(nodeLock) {
            lastScreenNodes.firstOrNull { it.id == nodeId } to lastNodeMap[nodeId]
        }

        if (node != null && entry?.isSensitivePassword != true) {
            var current: AccessibilityNodeInfo? = node
            var hops = 0
            while (current != null && hops < 5) {
                val isClickable = runCatching { current.isClickable }.getOrDefault(false)
                if (isClickable) {
                    val clicked = runCatching { current.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                        .getOrDefault(false)
                    if (clicked) {
                        if (entry != null && !entry.bounds.isEmpty) {
                            showTouchRipple(entry.bounds.centerX().toFloat(), entry.bounds.centerY().toFloat())
                        }
                        return true
                    }
                }
                current = runCatching { current.parent }.getOrNull()
                hops++
            }
        }

        if (entry != null && !entry.bounds.isEmpty) {
            val (w, h) = screenSize()
            val tx = entry.bounds.centerX().toFloat().coerceIn(8f, w - 8f)
            val ty = entry.bounds.centerY().toFloat().coerceIn(8f, h - 8f)
            return tapPoint(tx, ty)
        }
        return false
    }

    fun longPressNodeById(nodeId: Int): Boolean {
        val (entry, node) = synchronized(nodeLock) {
            lastScreenNodes.firstOrNull { it.id == nodeId } to lastNodeMap[nodeId]
        }
        if (node != null && entry?.isSensitivePassword != true) {
            var current: AccessibilityNodeInfo? = node
            var hops = 0
            while (current != null && hops < 4) {
                if (runCatching { current.isLongClickable }.getOrDefault(false)) {
                    val ok = runCatching { current.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK) }
                        .getOrDefault(false)
                    if (ok) {
                        if (entry != null && !entry.bounds.isEmpty) {
                            showTouchRipple(entry.bounds.centerX().toFloat(), entry.bounds.centerY().toFloat(), isLongPress = true)
                        }
                        return true
                    }
                }
                current = runCatching { current.parent }.getOrNull()
                hops++
            }
        }
        if (entry != null && !entry.bounds.isEmpty) {
            val (w, h) = screenSize()
            val tx = entry.bounds.centerX().toFloat().coerceIn(8f, w - 8f)
            val ty = entry.bounds.centerY().toFloat().coerceIn(8f, h - 8f)
            showTouchRipple(tx, ty, isLongPress = true)
            return dispatchSingleTap(tx, ty, durationMs = 620L) {}
        }
        return false
    }

    fun inputTextOnNode(nodeId: Int?, text: String, submit: Boolean = false): Boolean {
        val targetNode = synchronized(nodeLock) {
            when {
                nodeId != null -> lastNodeMap[nodeId]
                else -> null
            }
        } ?: findFirstEditableNode()

        if (targetNode == null) return false
        if (runCatching { targetNode.isPassword }.getOrDefault(true)) return false

        runCatching { targetNode.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
        runCatching { targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        var ok = runCatching {
            targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }.getOrDefault(false)

        // Fallback for Compose/WebView/React Native inputs (Claude, ChatGPT, Gmail body) that reject ACTION_SET_TEXT
        if (!ok) {
            ok = pasteViaClipboard(targetNode, text)
        }

        if (ok && submit) {
            mainHandler.postDelayed({ submitFocusedInput(targetNode) }, 220L)
        }
        return ok
    }

    private fun pasteViaClipboard(node: AccessibilityNodeInfo, text: String): Boolean {
        val cm = getSystemService(ClipboardManager::class.java) ?: return false
        val previous = runCatching { cm.primaryClip }.getOrNull()
        val copied = runCatching {
            cm.setPrimaryClip(ClipData.newPlainText("SAYD_INPUT", text))
            true
        }.getOrDefault(false)
        if (!copied) return false

        // Select existing text if possible, then paste
        val pasted = runCatching {
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }.getOrDefault(false)

        mainHandler.postDelayed({
            if (previous != null) {
                runCatching { cm.setPrimaryClip(previous) }
            }
        }, 500L)
        return pasted
    }

    fun submitFocusedInput(node: AccessibilityNodeInfo? = null): Boolean {
        val target = node ?: findFirstEditableNode() ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val ok = runCatching {
                target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }

    private fun findFirstEditableNode(): AccessibilityNodeInfo? {
        val roots = collectVisibleRoots()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addAll(roots)
        var visited = 0
        while (queue.isNotEmpty() && visited < 220) {
            val curr = queue.removeFirst()
            visited++
            val visible = runCatching { curr.isVisibleToUser }.getOrDefault(false)
            val editable = runCatching { curr.isEditable }.getOrDefault(false)
            val password = runCatching { curr.isPassword }.getOrDefault(false)
            if (visible && editable && !password) {
                return curr
            }
            val count = runCatching { curr.childCount }.getOrDefault(0)
            for (i in 0 until count) {
                runCatching { curr.getChild(i) }.getOrNull()?.let { queue.add(it) }
            }
        }
        return null
    }

    /**
     * Single-step local search accelerator: tries an already-visible search input first,
     * otherwise clicks a visible search icon/button and enters + submits the query immediately.
     */
    fun quickSearchOnCurrentScreen(query: String): Boolean {
        val clean = query.trim()
        if (clean.isBlank()) return false

        val roots = collectVisibleRoots()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addAll(roots)
        var bestInput: AccessibilityNodeInfo? = null
        var bestSearchButton: AccessibilityNodeInfo? = null
        var visited = 0

        while (queue.isNotEmpty() && visited < 220) {
            val node = queue.removeFirst()
            visited++
            val visible = runCatching { node.isVisibleToUser }.getOrDefault(false)
            if (!visible) continue
            val isPassword = runCatching { node.isPassword }.getOrDefault(false)
            if (isPassword) continue

            val text = runCatching { node.text?.toString().orEmpty() }.getOrDefault("").lowercase()
            val desc = runCatching { node.contentDescription?.toString().orEmpty() }.getOrDefault("").lowercase()
            val hint = runCatching { node.hintText?.toString().orEmpty() }.getOrDefault("").lowercase()
            val viewId = runCatching { node.viewIdResourceName.orEmpty() }.getOrDefault("").lowercase()
            val combined = "$text $desc $hint $viewId"
            val looksSearch = combined.contains("search") || combined.contains("بحث") ||
                combined.contains("ابحث") || combined.contains("query")

            val editable = runCatching { node.isEditable }.getOrDefault(false)
            val clickable = runCatching { node.isClickable }.getOrDefault(false)

            if (editable && looksSearch) {
                bestInput = node
                break
            }
            if (editable && bestInput == null) {
                bestInput = node
            }
            if (clickable && looksSearch && bestSearchButton == null) {
                bestSearchButton = node
            }

            val count = runCatching { node.childCount }.getOrDefault(0)
            for (i in 0 until count) {
                runCatching { node.getChild(i) }.getOrNull()?.let { queue.add(it) }
            }
        }

        if (bestInput != null) {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, clean)
            }
            runCatching { bestInput.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
            runCatching { bestInput.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
            var ok = runCatching {
                bestInput.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            }.getOrDefault(false)
            if (!ok) ok = pasteViaClipboard(bestInput, clean)
            if (ok) {
                mainHandler.postDelayed({ submitFocusedInput(bestInput) }, 160L)
                return true
            }
        }

        if (bestSearchButton != null) {
            val clicked = runCatching { bestSearchButton.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                .getOrDefault(false)
            if (clicked) {
                mainHandler.postDelayed({
                    findFirstEditableNode()?.let { input ->
                        val args = Bundle().apply {
                            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, clean)
                        }
                        runCatching { input.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
                        val typed = runCatching {
                            input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                        }.getOrDefault(false) || pasteViaClipboard(input, clean)
                        if (typed) {
                            mainHandler.postDelayed({ submitFocusedInput(input) }, 160L)
                        }
                    }
                }, 320L)
                return true
            }
        }
        return false
    }

    fun scrollDown(): Boolean {
        if (tryNativeScroll(forward = true)) return true
        return swipeVertical(startFraction = 0.78f, endFraction = 0.22f, durationMs = 240L)
    }

    fun scrollUp(): Boolean {
        if (tryNativeScroll(forward = false)) return true
        return swipeVertical(startFraction = 0.24f, endFraction = 0.78f, durationMs = 250L)
    }

    fun scrollLeft(): Boolean = swipeHorizontal(startFraction = 0.80f, endFraction = 0.20f, durationMs = 220L)
    fun scrollRight(): Boolean = swipeHorizontal(startFraction = 0.20f, endFraction = 0.80f, durationMs = 220L)

    private fun tryNativeScroll(forward: Boolean): Boolean {
        val candidates = synchronized(nodeLock) {
            lastScreenNodes
                .filter { it.scrollable }
                .sortedByDescending { it.bounds.width().toLong() * it.bounds.height().toLong() }
                .mapNotNull { entry -> lastNodeMap[entry.id] }
        }
        val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        for (node in candidates) {
            val ok = runCatching { node.performAction(action) }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }

    fun performCenterDoubleTap(): Boolean {
        if (!gestureInFlight.compareAndSet(false, true)) return false
        mainHandler.removeCallbacks(resetFlightRunnable)
        mainHandler.postDelayed(resetFlightRunnable, 750L)

        val (width, height) = screenSize()
        val x = width * 0.50f
        val y = height * 0.46f

        return dispatchSingleTap(x, y) { completed ->
            if (!completed) {
                mainHandler.removeCallbacks(resetFlightRunnable)
                gestureInFlight.set(false)
                return@dispatchSingleTap
            }
            mainHandler.postDelayed({
                val ok2 = dispatchSingleTap(x, y) {
                    mainHandler.removeCallbacks(resetFlightRunnable)
                    gestureInFlight.set(false)
                }
                if (!ok2) {
                    mainHandler.removeCallbacks(resetFlightRunnable)
                    gestureInFlight.set(false)
                }
            }, 65L)
        }
    }

    fun tapPoint(x: Float, y: Float): Boolean {
        if (!gestureInFlight.compareAndSet(false, true)) return false
        mainHandler.removeCallbacks(resetFlightRunnable)
        mainHandler.postDelayed(resetFlightRunnable, 500L)

        val (w, h) = screenSize()
        val cx = x.coerceIn(4f, w - 4f)
        val cy = y.coerceIn(4f, h - 4f)
        showTouchRipple(cx, cy)
        val ok = dispatchSingleTap(cx, cy) {
            mainHandler.removeCallbacks(resetFlightRunnable)
            gestureInFlight.set(false)
        }
        if (!ok) {
            mainHandler.removeCallbacks(resetFlightRunnable)
            gestureInFlight.set(false)
        }
        return ok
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
        if (!gestureInFlight.compareAndSet(false, true)) return false
        mainHandler.removeCallbacks(resetFlightRunnable)
        mainHandler.postDelayed(resetFlightRunnable, 600L)

        val (width, height) = screenSize()
        showTouchRipple(width * 0.50f, height * startFraction)
        val path = Path().apply {
            moveTo(width * 0.50f, height * startFraction)
            lineTo(width * 0.50f, height * endFraction)
        }
        val dispatched = dispatchPath(path, durationMs)
        if (!dispatched) {
            mainHandler.removeCallbacks(resetFlightRunnable)
            gestureInFlight.set(false)
        }
        return dispatched
    }

    private fun swipeHorizontal(startFraction: Float, endFraction: Float, durationMs: Long): Boolean {
        if (!gestureInFlight.compareAndSet(false, true)) return false
        mainHandler.removeCallbacks(resetFlightRunnable)
        mainHandler.postDelayed(resetFlightRunnable, 600L)

        val (width, height) = screenSize()
        val y = height * 0.50f
        showTouchRipple(width * startFraction, y)
        val path = Path().apply {
            moveTo(width * startFraction, y)
            lineTo(width * endFraction, y)
        }
        val dispatched = dispatchPath(path, durationMs)
        if (!dispatched) {
            mainHandler.removeCallbacks(resetFlightRunnable)
            gestureInFlight.set(false)
        }
        return dispatched
    }

    private fun dispatchPath(path: Path, durationMs: Long): Boolean {
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return runCatching {
            dispatchGesture(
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
        }.getOrDefault(false)
    }

    private fun dispatchSingleTap(
        x: Float,
        y: Float,
        durationMs: Long = 42L,
        onDone: (Boolean) -> Unit
    ): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return runCatching {
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) = onDone(true)
                    override fun onCancelled(gestureDescription: GestureDescription?) = onDone(false)
                },
                mainHandler
            )
        }.getOrDefault(false)
    }
}
