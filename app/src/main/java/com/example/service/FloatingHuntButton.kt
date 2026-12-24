package com.example.service

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import kotlin.math.abs
import kotlin.math.min

/**
 * Tiny, translucent floating crosshair button anchored cleanly to the screen edge.
 * Deliberately contains NO "pause video" control — single tap grabs frame(s) in memory,
 * drag repositions along edges, long-press toggles a tiny 2-action mini pill (Open App / Stop).
 */
class FloatingHuntButton(
    private val context: Context,
    private val onTapCapture: () -> Unit,
    private val onOpenApp: () -> Unit,
    private val onStopService: () -> Unit
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var rootView: LinearLayout? = null
    private var reticleView: ReticleButtonView? = null
    private var miniMenu: LinearLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var buttonSizeDp = 50
    private var buttonOpacity = 0.78f
    private var isMenuOpen = false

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
                    view.postDelayed(longPressRunnable, 480L)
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
        val button = reticleView ?: return
        button.setVisualState(state, badgeText)
        button.alpha = if (state == HuntButtonVisualState.IDLE) buttonOpacity else 0.96f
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
        layoutParams = null
        isMenuOpen = false
    }

    private fun buildMiniMenu(): LinearLayout {
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#E621251E"))
                setStroke(dp(1), Color.parseColor("#8EBDCF"))
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.marginEnd = dp(6)
            layoutParams = lp
        }

        pill.addView(createMenuChip("فتح SAYD", Color.parseColor("#D5EDF8")) {
            hideMiniMenu()
            onOpenApp()
        })
        pill.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(6), 1)
        })
        pill.addView(createMenuChip("إيقاف", Color.parseColor("#FDE3DB")) {
            hideMiniMenu()
            onStopService()
        })
        return pill
    }

    private fun createMenuChip(label: String, textColor: Int, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            minimumHeight = dp(36)
            gravity = Gravity.CENTER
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
        private var spinAngle: Float = 0f
        private var animator: ValueAnimator? = null

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val fgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        private val arcRect = RectF()

        fun setVisualState(state: HuntButtonVisualState, badge: String) {
            currentState = state
            badgeText = badge
            if (state == HuntButtonVisualState.PROCESSING || state == HuntButtonVisualState.CAPTURING) {
                startAnimation()
            } else {
                stopAnimation()
            }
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

            // Background clay disc color matched to SAYD logo
            bgPaint.color = when (currentState) {
                HuntButtonVisualState.IDLE -> Color.parseColor("#CC2D5326") // translucent hunter green
                HuntButtonVisualState.CAPTURING -> Color.parseColor("#E6D8603D") // crosshair orange burst
                HuntButtonVisualState.PROCESSING -> Color.parseColor("#E6213F4F") // deep sky slate
                HuntButtonVisualState.SUCCESS_HIGH -> Color.parseColor("#F02F7D3E") // verified green
                HuntButtonVisualState.SUCCESS_AMBIGUOUS -> Color.parseColor("#F0B87814") // sand amber
                HuntButtonVisualState.ERROR -> Color.parseColor("#F0BA3226") // alert red
            }
            canvas.drawCircle(cx, cy, radius, bgPaint)

            borderPaint.strokeWidth = radius * 0.12f
            borderPaint.color = when (currentState) {
                HuntButtonVisualState.IDLE -> Color.parseColor("#FFD8603D")
                HuntButtonVisualState.CAPTURING -> Color.parseColor("#FFF7EACC")
                HuntButtonVisualState.PROCESSING -> Color.parseColor("#FF8EBDCF")
                HuntButtonVisualState.SUCCESS_HIGH -> Color.parseColor("#FFD9EBD2")
                HuntButtonVisualState.SUCCESS_AMBIGUOUS -> Color.parseColor("#FFF7EACC")
                HuntButtonVisualState.ERROR -> Color.parseColor("#FFFADAD6")
            }
            canvas.drawCircle(cx, cy, radius - borderPaint.strokeWidth / 2f, borderPaint)

            fgPaint.strokeWidth = radius * 0.13f
            fgPaint.color = Color.parseColor("#FFF7F3EA")

            when (currentState) {
                HuntButtonVisualState.IDLE -> {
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

                HuntButtonVisualState.PROCESSING -> {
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
                        moveTo(cx - radius * 0.36f, cy + radius * 0.02f)
                        lineTo(cx - radius * 0.08f, cy + radius * 0.32f)
                        lineTo(cx + radius * 0.38f, cy - radius * 0.28f)
                    }
                    canvas.drawPath(path, fgPaint)
                }

                HuntButtonVisualState.SUCCESS_AMBIGUOUS -> {
                    textPaint.textSize = radius * 0.85f
                    val y = cy - (textPaint.descent() + textPaint.ascent()) / 2f
                    canvas.drawText(badgeText.ifBlank { "?" }, cx, y, textPaint)
                }

                HuntButtonVisualState.ERROR -> {
                    val d = radius * 0.28f
                    canvas.drawLine(cx - d, cy - d, cx + d, cy + d, fgPaint)
                    canvas.drawLine(cx + d, cy - d, cx - d, cy + d, fgPaint)
                }
            }
        }
    }
}
