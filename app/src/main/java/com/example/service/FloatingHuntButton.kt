package com.example.service

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.min

/**
 * Tiny, translucent floating crosshair button anchored cleanly to the screen edge.
 * - Tap: instant capture (OR stop & analyze if currently watching the whole video!)
 * - Drag: reposition along left/right screen edges
 * - Long-press: compact menu with 5 REAL actions:
 *     1. تشغيل / إيقاف التحكم بالعين (Instant eye-control toggle)
 *     2. تحديد جزء (Region crop overlay)
 *     3. شوف الفيديو / أوقف وحلّل (Whole-video frame sampling & multi-link extraction)
 *     4. فتح SAYD (Open app)
 *     5. إيقاف (Stop service)
 */
class FloatingHuntButton(
    private val context: Context,
    private val onTapCapture: () -> Unit,
    private val onToggleEyeControl: () -> Unit,
    private val onSelectRegion: () -> Unit,
    private val onToggleVideoWatch: () -> Unit,
    private val onOpenApp: () -> Unit,
    private val onStopService: () -> Unit
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var rootView: LinearLayout? = null
    private var reticleView: ReticleButtonView? = null
    private var miniMenu: LinearLayout? = null
    private var eyeMenuItem: TextView? = null
    private var watchMenuItem: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var buttonSizeDp = 50
    private var buttonOpacity = 0.78f
    private var isMenuOpen = false
    private var isWatchingVideo = false
    private var isEyeControlRunning = false

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Int): Int = (value * density).toInt()
    private fun screenWidth(): Int = context.resources.displayMetrics.widthPixels
    private fun screenHeight(): Int = context.resources.displayMetrics.heightPixels

    @SuppressLint("ClickableViewAccessibility")
    fun show(sizeDp: Int, opacity: Float) {
        buttonSizeDp = sizeDp.coerceIn(48, 60)
        buttonOpacity = opacity.coerceIn(0.45f, 0.95f)
        if (rootView != null) {
            updateAppearance(buttonSizeDp, buttonOpacity)
            return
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
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenWidth() - dp(buttonSizeDp + 6)
            y = (screenHeight() * 0.48f).toInt()
        }
        layoutParams = params

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val menu = buildMiniMenu()
        menu.visibility = View.GONE
        miniMenu = menu

        val button = ReticleButtonView(context).apply {
            val px = dp(buttonSizeDp)
            layoutParams = LinearLayout.LayoutParams(px, px)
            alpha = buttonOpacity
        }
        reticleView = button

        container.addView(menu)
        container.addView(button)

        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        var longPressed = false
        val longPressRunnable = Runnable {
            longPressed = true
            button.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            toggleMiniMenu()
        }

        button.setOnTouchListener { view, event ->
            val lp = layoutParams ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = lp.x
                    startY = lp.y
                    moved = false
                    longPressed = false
                    view.postDelayed(longPressRunnable, 420L)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (!moved && (abs(dx) > dp(8) || abs(dy) > dp(8))) {
                        moved = true
                        view.removeCallbacks(longPressRunnable)
                        if (isMenuOpen) hideMiniMenu()
                    }
                    if (moved) {
                        lp.x = (startX + dx).coerceIn(0, (screenWidth() - view.width).coerceAtLeast(0))
                        lp.y = (startY + dy).coerceIn(dp(40), (screenHeight() - view.height - dp(40)).coerceAtLeast(dp(40)))
                        runCatching { windowManager.updateViewLayout(container, lp) }
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.removeCallbacks(longPressRunnable)
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        if (!moved && !longPressed) {
                            if (isMenuOpen) {
                                hideMiniMenu()
                            } else {
                                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                onTapCapture()
                            }
                        } else if (moved) {
                            snapToEdge(container, lp)
                        }
                    }
                    true
                }

                else -> false
            }
        }

        rootView = container
        runCatching { windowManager.addView(container, params) }
    }

    fun updateAppearance(sizeDp: Int, opacity: Float) {
        buttonSizeDp = sizeDp.coerceIn(48, 60)
        buttonOpacity = opacity.coerceIn(0.45f, 0.95f)
        val button = reticleView ?: return
        val px = dp(buttonSizeDp)
        button.layoutParams = LinearLayout.LayoutParams(px, px)
        button.alpha = buttonOpacity
        button.requestLayout()
    }

    fun setState(state: HuntButtonVisualState, badgeText: String = "") {
        isWatchingVideo = state == HuntButtonVisualState.WATCHING
        watchMenuItem?.text = if (isWatchingVideo) "أوقف وحلّل الفيديو" else "شوف الفيديو كله"
        val button = reticleView ?: return
        button.setVisualState(state, badgeText)
        button.alpha = if (state == HuntButtonVisualState.IDLE) buttonOpacity else 0.96f
    }

    fun setEyeControlRunning(running: Boolean) {
        isEyeControlRunning = running
        applyEyeMenuStyle()
        reticleView?.setEyeActive(running)
    }

    private fun applyEyeMenuStyle() {
        val item = eyeMenuItem ?: return
        if (isEyeControlRunning) {
            item.text = "إيقاف التحكم بالعين"
            item.setTextColor(Color.parseColor("#FFFFE2D8"))
            item.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#55D8603D"))
                setStroke(dp(1), Color.parseColor("#FFD8603D"))
            }
        } else {
            item.text = "تشغيل التحكم بالعين"
            item.setTextColor(Color.parseColor("#FFD9EBD2"))
            item.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#4D2F7D3E"))
            }
        }
    }

    fun setVisibleForCapture(visible: Boolean) {
        rootView?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
    }

    fun hide() {
        reticleView?.stopAnimation()
        rootView?.let { view ->
            runCatching { windowManager.removeView(view) }
        }
        rootView = null
        reticleView = null
        miniMenu = null
        eyeMenuItem = null
        watchMenuItem = null
        layoutParams = null
        isMenuOpen = false
    }

    private fun buildMiniMenu(): LinearLayout {
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#F021251E"))
                setStroke(dp(1), Color.parseColor("#FF8EBDCF"))
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.marginEnd = dp(6)
            layoutParams = lp
        }

        val eyeAction = createMenuAction("تشغيل التحكم بالعين", Color.parseColor("#FFD9EBD2"), "#4D2F7D3E") {
            hideMiniMenu()
            onToggleEyeControl()
        }
        eyeMenuItem = eyeAction
        applyEyeMenuStyle()
        panel.addView(eyeAction)
        panel.addView(menuSpacer())

        panel.addView(createMenuAction("تحديد جزء من الشاشة", Color.parseColor("#FFFFE2D8"), "#40D8603D") {
            hideMiniMenu()
            onSelectRegion()
        })
        panel.addView(menuSpacer())

        val watchAction = createMenuAction("شوف الفيديو كله", Color.parseColor("#FFD9EBD2"), "#403E6E35") {
            hideMiniMenu()
            onToggleVideoWatch()
        }
        watchMenuItem = watchAction
        panel.addView(watchAction)
        panel.addView(menuSpacer())

        panel.addView(createMenuAction("فتح SAYD", Color.parseColor("#FFD5EDF8"), "#26FFFFFF") {
            hideMiniMenu()
            onOpenApp()
        })
        panel.addView(menuSpacer())

        panel.addView(createMenuAction("إيقاف", Color.parseColor("#FFFADAD6"), "#33BA3226") {
            hideMiniMenu()
            onStopService()
        })
        return panel
    }

    private fun menuSpacer(): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(6))
    }

    private fun createMenuAction(
        label: String,
        textColor: Int,
        bgHex: String,
        onClick: () -> Unit
    ): TextView {
        return TextView(context).apply {
            text = label
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            paint.isFakeBoldText = true
            setPadding(dp(14), dp(10), dp(14), dp(10))
            minimumHeight = dp(44)
            minimumWidth = dp(156)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor(bgHex))
            }
            setOnClickListener { onClick() }
        }
    }

    private fun toggleMiniMenu() {
        val menu = miniMenu ?: return
        val container = rootView ?: return
        val button = reticleView ?: return
        val lp = layoutParams ?: return
        isMenuOpen = !isMenuOpen
        if (isMenuOpen) {
            val isOnLeftSide = lp.x + button.width / 2 < screenWidth() / 2
            container.removeAllViews()
            val menuLp = menu.layoutParams as LinearLayout.LayoutParams
            if (isOnLeftSide) {
                menuLp.marginStart = dp(6)
                menuLp.marginEnd = 0
                menu.layoutParams = menuLp
                container.addView(button)
                container.addView(menu)
            } else {
                menuLp.marginStart = 0
                menuLp.marginEnd = dp(6)
                menu.layoutParams = menuLp
                container.addView(menu)
                container.addView(button)
            }
            menu.visibility = View.VISIBLE
            // Keep expanded 5-item menu safely within vertical screen bounds
            val maxMenuY = (screenHeight() - dp(290)).coerceAtLeast(dp(40))
            lp.y = lp.y.coerceIn(dp(40), maxMenuY)
        } else {
            menu.visibility = View.GONE
        }
        runCatching { windowManager.updateViewLayout(container, lp) }
    }

    private fun hideMiniMenu() {
        if (!isMenuOpen) return
        isMenuOpen = false
        miniMenu?.visibility = View.GONE
    }

    private fun snapToEdge(container: View, lp: WindowManager.LayoutParams) {
        val width = screenWidth()
        val targetX = if (lp.x + (reticleView?.width ?: 0) / 2 < width / 2) {
            dp(4)
        } else {
            (width - (reticleView?.width ?: dp(buttonSizeDp)) - dp(4)).coerceAtLeast(0)
        }
        ValueAnimator.ofInt(lp.x, targetX).apply {
            duration = 180L
            addUpdateListener { anim ->
                lp.x = anim.animatedValue as Int
                runCatching { windowManager.updateViewLayout(container, lp) }
            }
            start()
        }
    }

    private class ReticleButtonView(context: Context) : View(context) {
        private var currentState: HuntButtonVisualState = HuntButtonVisualState.IDLE
        private var badgeText: String = ""
        private var eyeActive: Boolean = false
        private var spinAngle: Float = 0f
        private var animator: ValueAnimator? = null

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val fgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        private val arcRect = RectF()

        fun setVisualState(state: HuntButtonVisualState, badge: String) {
            currentState = state
            badgeText = badge
            if (state == HuntButtonVisualState.PROCESSING ||
                state == HuntButtonVisualState.CAPTURING ||
                state == HuntButtonVisualState.WATCHING
            ) {
                startAnimation()
            } else {
                stopAnimation()
            }
            invalidate()
        }

        fun setEyeActive(active: Boolean) {
            if (eyeActive == active) return
            eyeActive = active
            invalidate()
        }

        private fun startAnimation() {
            if (animator != null) return
            animator = ValueAnimator.ofFloat(0f, 360f).apply {
                duration = 950L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    spinAngle = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        fun stopAnimation() {
            animator?.cancel()
            animator = null
            spinAngle = 0f
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val cx = w / 2f
            val cy = h / 2f
            val radius = min(w, h) / 2f - 4f

            bgPaint.color = when (currentState) {
                HuntButtonVisualState.IDLE -> Color.parseColor("#CC2D5326")
                HuntButtonVisualState.CAPTURING -> Color.parseColor("#E6D8603D")
                HuntButtonVisualState.WATCHING -> Color.parseColor("#EBBA3226")
                HuntButtonVisualState.PROCESSING -> Color.parseColor("#E6213F4F")
                HuntButtonVisualState.SUCCESS_HIGH -> Color.parseColor("#F51E8E3E")
                HuntButtonVisualState.SUCCESS_AMBIGUOUS -> Color.parseColor("#F0B87814")
                HuntButtonVisualState.ERROR -> Color.parseColor("#F5D32F2F")
            }
            canvas.drawCircle(cx, cy, radius, bgPaint)

            borderPaint.strokeWidth = radius * 0.12f
            borderPaint.color = when (currentState) {
                HuntButtonVisualState.IDLE -> Color.parseColor("#FFD8603D")
                HuntButtonVisualState.CAPTURING -> Color.parseColor("#FFF7EACC")
                HuntButtonVisualState.WATCHING -> Color.parseColor("#FFFFE5DC")
                HuntButtonVisualState.PROCESSING -> Color.parseColor("#FF8EBDCF")
                HuntButtonVisualState.SUCCESS_HIGH -> Color.parseColor("#FFFFFFFF")
                HuntButtonVisualState.SUCCESS_AMBIGUOUS -> Color.parseColor("#FFF7EACC")
                HuntButtonVisualState.ERROR -> Color.parseColor("#FFFFFFFF")
            }
            canvas.drawCircle(cx, cy, radius - borderPaint.strokeWidth / 2f, borderPaint)

            fgPaint.strokeWidth = radius * 0.16f
            fgPaint.color = Color.WHITE

            when (currentState) {
                HuntButtonVisualState.IDLE -> {
                    fgPaint.strokeWidth = radius * 0.13f
                    val r = radius * 0.40f
                    canvas.drawCircle(cx, cy, r, fgPaint)
                    dotPaint.color = Color.parseColor("#FFD8603D")
                    canvas.drawCircle(cx, cy, radius * 0.14f, dotPaint)
                    val tickInner = r * 0.55f
                    val tickOuter = radius * 0.68f
                    canvas.drawLine(cx, cy - tickOuter, cx, cy - tickInner, fgPaint)
                    canvas.drawLine(cx, cy + tickInner, cx, cy + tickOuter, fgPaint)
                    canvas.drawLine(cx - tickOuter, cy, cx - tickInner, cy, fgPaint)
                    canvas.drawLine(cx + tickInner, cy, cx + tickOuter, cy, fgPaint)
                }

                HuntButtonVisualState.CAPTURING -> {
                    val inset = radius * 0.28f
                    arcRect.set(cx - radius + inset, cy - radius + inset, cx + radius - inset, cy + radius - inset)
                    canvas.drawArc(arcRect, spinAngle, 250f, false, fgPaint)
                    textPaint.textSize = radius * 0.58f
                    val y = cy - (textPaint.descent() + textPaint.ascent()) / 2f
                    canvas.drawText(badgeText.ifBlank { "•" }, cx, y, textPaint)
                }

                HuntButtonVisualState.WATCHING -> {
                    val inset = radius * 0.26f
                    arcRect.set(cx - radius + inset, cy - radius + inset, cx + radius - inset, cy + radius - inset)
                    canvas.drawArc(arcRect, spinAngle, 220f, false, fgPaint)
                    textPaint.textSize = radius * 0.68f
                    val y = cy - (textPaint.descent() + textPaint.ascent()) / 2f
                    canvas.drawText(badgeText.ifBlank { "●" }, cx, y, textPaint)
                }

                HuntButtonVisualState.PROCESSING -> {
                    fgPaint.strokeWidth = radius * 0.13f
                    val inset = radius * 0.30f
                    arcRect.set(cx - radius + inset, cy - radius + inset, cx + radius - inset, cy + radius - inset)
                    fgPaint.color = Color.parseColor("#FFF7F3EA")
                    canvas.drawArc(arcRect, spinAngle, 120f, false, fgPaint)
                    fgPaint.color = Color.parseColor("#FFD8603D")
                    canvas.drawArc(arcRect, spinAngle + 180f, 90f, false, fgPaint)
                    dotPaint.color = Color.parseColor("#FFF7F3EA")
                    canvas.drawCircle(cx, cy, radius * 0.10f, dotPaint)
                }

                HuntButtonVisualState.SUCCESS_HIGH -> {
                    val path = android.graphics.Path().apply {
                        moveTo(cx - radius * 0.38f, cy + radius * 0.03f)
                        lineTo(cx - radius * 0.09f, cy + radius * 0.34f)
                        lineTo(cx + radius * 0.40f, cy - radius * 0.30f)
                    }
                    canvas.drawPath(path, fgPaint)
                }

                HuntButtonVisualState.SUCCESS_AMBIGUOUS -> {
                    textPaint.textSize = radius * 0.85f
                    val y = cy - (textPaint.descent() + textPaint.ascent()) / 2f
                    canvas.drawText(badgeText.ifBlank { "?" }, cx, y, textPaint)
                }

                HuntButtonVisualState.ERROR -> {
                    val d = radius * 0.30f
                    canvas.drawLine(cx - d, cy - d, cx + d, cy + d, fgPaint)
                    canvas.drawLine(cx + d, cy - d, cx - d, cy + d, fgPaint)
                }
            }

            // Subtle bright green badge dot when Eye Control camera tracking is actively ON
            if (eyeActive) {
                val badgeR = radius * 0.24f
                val bx = cx + radius * 0.68f
                val by = cy - radius * 0.68f
                dotPaint.color = Color.WHITE
                canvas.drawCircle(bx, by, badgeR + 2f, dotPaint)
                dotPaint.color = Color.parseColor("#FF2ECC71")
                canvas.drawCircle(bx, by, badgeR, dotPaint)
            }
        }
    }
}
