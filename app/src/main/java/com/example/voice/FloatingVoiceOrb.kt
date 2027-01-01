package com.example.voice

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

/**
 * Ultra-lightweight native overlay orb with:
 * - Animated phase ring & live compact status pill
 * - Dynamic display dimensions on drag/rotation
 * - Scrollable floating Result Card for long WhatsApp/Gmail/Claude summaries (with Copy, Read Aloud, and Close!)
 */
class FloatingVoiceOrb(
    private val context: Context,
    private val onTap: () -> Unit,
    private val onLongPress: () -> Unit
) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var orbView: OrbCircleView? = null
    private var orbParams: WindowManager.LayoutParams? = null
    private var pillView: TextView? = null
    private var pillParams: WindowManager.LayoutParams? = null
    private var menuView: LinearLayout? = null
    private var summaryCardView: LinearLayout? = null

    private var orbSizeDp = 56
    private var orbOpacity = 0.90f
    private var currentPhase = AgentPhase.IDLE
    private var lastShownSummary = ""
    private var isAdded = false

    private val hidePillRunnable = Runnable { setPillVisible(false, "") }
    private val hideMenuRunnable = Runnable { hideMenu() }
    private val idleResetRunnable = Runnable {
        if (currentPhase == AgentPhase.DONE || currentPhase == AgentPhase.ERROR) {
            VoiceAgentStateBus.resetToIdle()
        }
    }

    private fun screenW(): Int = context.resources.displayMetrics.widthPixels.coerceAtLeast(360)
    private fun screenH(): Int = context.resources.displayMetrics.heightPixels.coerceAtLeast(640)

    private fun dp(value: Number): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        mainHandler.post {
            if (isAdded || windowManager == null) return@post
            val sizePx = dp(orbSizeDp)

            val view = OrbCircleView(context).apply {
                alpha = orbOpacity
                contentDescription = "زر الوكيل الصوتي SAYD"
            }
            val params = WindowManager.LayoutParams(
                sizePx,
                sizePx,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = screenW() - sizePx - dp(10)
                y = (screenH() * 0.56f).toInt()
            }

            var downRawX = 0f
            var downRawY = 0f
            var startX = 0
            var startY = 0
            var dragging = false
            var longPressed = false
            val touchSlop = dp(10)

            val longPressRunnable = Runnable {
                if (!dragging) {
                    longPressed = true
                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    onLongPress()
                }
            }

            view.setOnTouchListener { v, event ->
                val sw = screenW()
                val sh = screenH()
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downRawX = event.rawX
                        downRawY = event.rawY
                        startX = params.x
                        startY = params.y
                        dragging = false
                        longPressed = false
                        mainHandler.postDelayed(longPressRunnable, 520L)
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - downRawX
                        val dy = event.rawY - downRawY
                        if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                            dragging = true
                            mainHandler.removeCallbacks(longPressRunnable)
                            params.x = (startX + dx.toInt()).coerceIn(0, (sw - sizePx).coerceAtLeast(0))
                            params.y = (startY + dy.toInt()).coerceIn(dp(40), (sh - sizePx - dp(40)).coerceAtLeast(dp(40)))
                            runCatching { windowManager.updateViewLayout(view, params) }
                            updatePillPosition()
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        mainHandler.removeCallbacks(longPressRunnable)
                        if (dragging) {
                            val mid = sw / 2
                            params.x = if (params.x + sizePx / 2 < mid) dp(8) else (sw - sizePx - dp(8)).coerceAtLeast(dp(8))
                            runCatching { windowManager.updateViewLayout(view, params) }
                            updatePillPosition()
                        } else if (!longPressed && event.actionMasked == MotionEvent.ACTION_UP) {
                            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            hideMenu()
                            onTap()
                        }
                        true
                    }
                    else -> false
                }
            }

            val pill = TextView(context).apply {
                setTextColor(Color.WHITE)
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(14), dp(8), dp(14), dp(8))
                maxWidth = dp(240)
                gravity = Gravity.CENTER
                visibility = View.GONE
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(18).toFloat()
                    setColor(Color.parseColor("#E621251E"))
                    setStroke(dp(1), Color.parseColor("#55FFFFFF"))
                }
            }
            val pParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = dp(16)
                y = params.y - dp(48)
            }

            runCatching {
                windowManager.addView(pill, pParams)
                windowManager.addView(view, params)
                orbView = view
                orbParams = params
                pillView = pill
                pillParams = pParams
                isAdded = true
                updatePillPosition()
            }
        }
    }

    fun applyStyle(sizeDp: Int, opacity: Float) {
        orbSizeDp = sizeDp.coerceIn(48, 68)
        orbOpacity = opacity.coerceIn(0.50f, 1.0f)
        mainHandler.post {
            val view = orbView ?: return@post
            val params = orbParams ?: return@post
            val sizePx = dp(orbSizeDp)
            view.alpha = orbOpacity
            params.width = sizePx
            params.height = sizePx
            runCatching { windowManager?.updateViewLayout(view, params) }
            updatePillPosition()
        }
    }

    fun renderState(snapshot: VoiceAgentSnapshot) {
        mainHandler.post {
            currentPhase = snapshot.phase
            orbView?.setPhase(snapshot.phase)

            mainHandler.removeCallbacks(hidePillRunnable)
            mainHandler.removeCallbacks(idleResetRunnable)

            val text = snapshot.statusText.ifBlank { snapshot.liveTranscript }
            when (snapshot.phase) {
                AgentPhase.IDLE -> setPillVisible(false, "")
                AgentPhase.LISTENING -> {
                    lastShownSummary = ""
                    hideSummaryCard()
                    setPillVisible(true, text.ifBlank { "بسمعك..." })
                }
                AgentPhase.THINKING -> {
                    lastShownSummary = ""
                    hideSummaryCard()
                    setPillVisible(true, text.ifBlank { "بفكر..." })
                }
                AgentPhase.ACTING -> setPillVisible(true, text.ifBlank { "بنفذ..." })
                AgentPhase.SPEAKING -> {
                    if (summaryCardView == null) {
                        setPillVisible(true, text.take(80).ifBlank { "بيرد عليك..." })
                    } else {
                        setPillVisible(false, "")
                    }
                }
                AgentPhase.DONE -> {
                    val full = snapshot.lastFullAnswer.trim()
                    if (full.length > 65 && full != lastShownSummary) {
                        lastShownSummary = full
                        setPillVisible(false, "")
                        showSummaryCard(snapshot.activeCommand, full)
                    } else {
                        setPillVisible(true, text.ifBlank { "تم" })
                        mainHandler.postDelayed(hidePillRunnable, 2800L)
                    }
                    mainHandler.postDelayed(idleResetRunnable, 3000L)
                }
                AgentPhase.ERROR -> {
                    setPillVisible(true, text.ifBlank { "حصل خطأ" })
                    mainHandler.postDelayed(hidePillRunnable, 3800L)
                    mainHandler.postDelayed(idleResetRunnable, 4000L)
                }
            }
        }
    }

    private fun showSummaryCard(title: String, fullText: String) {
        val wm = windowManager ?: return
        hideSummaryCard()

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(16), dp(14), dp(16), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(22).toFloat()
                setColor(Color.parseColor("#F5F5F1E7"))
                setStroke(dp(1.5f), Color.parseColor("#443E6E35"))
            }
        }

        val header = TextView(context).apply {
            text = title.ifBlank { "ملخص SAYD" }
            setTextColor(Color.parseColor("#2D5326"))
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        card.addView(header)

        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
                bottomMargin = dp(10)
            }
        }
        val body = TextView(context).apply {
            text = fullText
            setTextColor(Color.parseColor("#21251E"))
            textSize = 14f
            setLineSpacing(dp(4).toFloat(), 1.0f)
        }
        scroll.addView(body)
        card.addView(scroll)

        val actionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }

        fun pillBtn(label: String, bgHex: String, textHex: String, onClick: () -> Unit): TextView {
            return TextView(context).apply {
                text = label
                setTextColor(Color.parseColor(textHex))
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(14), dp(8), dp(14), dp(8))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(8) }
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(Color.parseColor(bgHex))
                }
                setOnClickListener { onClick() }
            }
        }

        actionsRow.addView(pillBtn("اقرأ", "#D9EBD2", "#173112") {
            VoiceAgentRuntime.speak(context, fullText)
        })
        actionsRow.addView(pillBtn("نسخ", "#D5EDF8", "#113548") {
            val cm = context.getSystemService(ClipboardManager::class.java)
            runCatching {
                cm?.setPrimaryClip(ClipData.newPlainText("SAYD Summary", fullText))
                Toast.makeText(context, "اتنسخ الملخص", Toast.LENGTH_SHORT).show()
            }
        })
        actionsRow.addView(pillBtn("إغلاق", "#D8603D", "#FFFFFF") {
            VoiceAgentRuntime.stopSpeaking(context)
            hideSummaryCard()
        })

        card.addView(actionsRow)

        val maxCardW = (screenW() - dp(32)).coerceAtMost(dp(380))
        val cParams = WindowManager.LayoutParams(
            maxCardW,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(76)
        }

        // Constrain height for very long answers
        card.measure(
            View.MeasureSpec.makeMeasureSpec(maxCardW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((screenH() * 0.55f).toInt(), View.MeasureSpec.AT_MOST)
        )
        if (scroll.measuredHeight > (screenH() * 0.38f).toInt()) {
            scroll.layoutParams.height = (screenH() * 0.38f).toInt()
        }

        runCatching {
            wm.addView(card, cParams)
            summaryCardView = card
        }
    }

    private fun hideSummaryCard() {
        val sv = summaryCardView ?: return
        runCatching { windowManager?.removeView(sv) }
        summaryCardView = null
    }

    fun toggleMenu(onOpenApp: () -> Unit, onStopService: () -> Unit) {
        mainHandler.post {
            mainHandler.removeCallbacks(hideMenuRunnable)
            if (menuView != null) {
                hideMenu()
                return@post
            }
            val wm = windowManager ?: return@post
            val op = orbParams ?: return@post

            val container = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = GradientDrawable().apply {
                    cornerRadius = dp(18).toFloat()
                    setColor(Color.parseColor("#F521251E"))
                    setStroke(dp(1), Color.parseColor("#55FFFFFF"))
                }
            }

            fun menuBtn(label: String, accentHex: String, action: () -> Unit): TextView {
                return TextView(context).apply {
                    text = label
                    setTextColor(Color.parseColor(accentHex))
                    textSize = 14f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    setPadding(dp(18), dp(12), dp(18), dp(12))
                    setOnClickListener {
                        hideMenu()
                        action()
                    }
                }
            }

            container.addView(menuBtn("فتح التطبيق", "#FFFFFF", onOpenApp))
            container.addView(menuBtn("إيقاف الخدمة", "#F28B6B", onStopService))

            val onLeft = op.x < screenW() / 2
            val mParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = if (onLeft) op.x + op.width + dp(8) else (op.x - dp(148)).coerceAtLeast(dp(8))
                y = (op.y - dp(24)).coerceAtLeast(dp(48))
            }

            runCatching {
                wm.addView(container, mParams)
                menuView = container
                mainHandler.postDelayed(hideMenuRunnable, 6000L)
            }
        }
    }

    private fun hideMenu() {
        mainHandler.removeCallbacks(hideMenuRunnable)
        val mv = menuView ?: return
        runCatching { windowManager?.removeView(mv) }
        menuView = null
    }

    private fun setPillVisible(visible: Boolean, text: String) {
        val pill = pillView ?: return
        if (!visible || text.isBlank()) {
            pill.visibility = View.GONE
            return
        }
        pill.text = text
        pill.visibility = View.VISIBLE
        updatePillPosition()
    }

    private fun updatePillPosition() {
        val pill = pillView ?: return
        val pParams = pillParams ?: return
        val oParams = orbParams ?: return
        if (pill.visibility != View.VISIBLE) return

        val sw = screenW()
        pill.measure(
            View.MeasureSpec.makeMeasureSpec(dp(240), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(dp(80), View.MeasureSpec.AT_MOST)
        )
        val pw = pill.measuredWidth.coerceAtLeast(dp(80))
        val onLeft = oParams.x + oParams.width / 2 < sw / 2
        pParams.x = if (onLeft) {
            (oParams.x + oParams.width + dp(8)).coerceAtMost((sw - pw - dp(8)).coerceAtLeast(dp(8)))
        } else {
            (oParams.x - pw - dp(8)).coerceAtLeast(dp(8))
        }
        pParams.y = (oParams.y + (oParams.height - pill.measuredHeight) / 2).coerceAtLeast(dp(44))
        runCatching { windowManager?.updateViewLayout(pill, pParams) }
    }

    fun hide() {
        mainHandler.post {
            mainHandler.removeCallbacksAndMessages(null)
            hideMenu()
            hideSummaryCard()
            pillView?.let { runCatching { windowManager?.removeView(it) } }
            orbView?.let { runCatching { windowManager?.removeView(it) } }
            pillView = null
            orbView = null
            orbParams = null
            pillParams = null
            isAdded = false
        }
    }

    private class OrbCircleView(context: Context) : View(context) {
        private var phase = AgentPhase.IDLE
        private var animTick = 0f

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val arcRect = RectF()

        fun setPhase(newPhase: AgentPhase) {
            phase = newPhase
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val radius = (minOf(width, height) / 2f) * 0.86f

            val baseColor = when (phase) {
                AgentPhase.IDLE -> Color.parseColor("#2D5326")
                AgentPhase.LISTENING -> Color.parseColor("#D8603D")
                AgentPhase.THINKING -> Color.parseColor("#3D86AC")
                AgentPhase.ACTING -> Color.parseColor("#2F7D3E")
                AgentPhase.SPEAKING -> Color.parseColor("#D8AA55")
                AgentPhase.DONE -> Color.parseColor("#2F7D3E")
                AgentPhase.ERROR -> Color.parseColor("#BA3226")
            }

            ringPaint.strokeWidth = radius * 0.14f
            when (phase) {
                AgentPhase.LISTENING -> {
                    animTick += 0.14f
                    val pulse = 0.5f + 0.5f * kotlin.math.sin(animTick)
                    ringPaint.color = Color.argb((120 + 110 * pulse).toInt(), 255, 190, 150)
                    canvas.drawCircle(cx, cy, radius * (0.94f + 0.08f * pulse), ringPaint)
                    postInvalidateOnAnimation()
                }
                AgentPhase.SPEAKING -> {
                    animTick += 0.18f
                    val pulse = 0.5f + 0.5f * kotlin.math.sin(animTick)
                    ringPaint.color = Color.argb((130 + 115 * pulse).toInt(), 247, 234, 204)
                    canvas.drawCircle(cx, cy, radius * (0.94f + 0.10f * pulse), ringPaint)
                    postInvalidateOnAnimation()
                }
                AgentPhase.THINKING, AgentPhase.ACTING -> {
                    animTick = (animTick + 7f) % 360f
                    ringPaint.color = Color.parseColor("#CCF5F1E7")
                    val inset = radius * 0.10f
                    arcRect.set(cx - radius - inset, cy - radius - inset, cx + radius + inset, cy + radius + inset)
                    canvas.drawArc(arcRect, animTick, 110f, false, ringPaint)
                    postInvalidateOnAnimation()
                }
                else -> {
                    ringPaint.color = Color.parseColor("#AAFFFFFF")
                    canvas.drawCircle(cx, cy, radius, ringPaint)
                }
            }

            bgPaint.color = baseColor
            canvas.drawCircle(cx, cy, radius * 0.90f, bgPaint)

            iconPaint.color = Color.WHITE
            iconPaint.style = Paint.Style.FILL
            when (phase) {
                AgentPhase.IDLE, AgentPhase.LISTENING -> {
                    val mw = radius * 0.24f
                    val mh = radius * 0.42f
                    canvas.drawRoundRect(RectF(cx - mw, cy - mh * 0.9f, cx + mw, cy + mh * 0.35f), mw, mw, iconPaint)
                    iconPaint.style = Paint.Style.STROKE
                    iconPaint.strokeWidth = radius * 0.10f
                    canvas.drawArc(RectF(cx - mw * 1.65f, cy - mh * 0.4f, cx + mw * 1.65f, cy + mh * 0.72f), 0f, 180f, false, iconPaint)
                    canvas.drawLine(cx, cy + mh * 0.72f, cx, cy + mh * 1.05f, iconPaint)
                    canvas.drawLine(cx - mw * 1.1f, cy + mh * 1.05f, cx + mw * 1.1f, cy + mh * 1.05f, iconPaint)
                }
                AgentPhase.SPEAKING -> {
                    iconPaint.style = Paint.Style.STROKE
                    iconPaint.strokeWidth = radius * 0.12f
                    val wave1 = 0.45f + 0.55f * kotlin.math.abs(kotlin.math.sin(animTick * 1.2f))
                    val wave2 = 0.45f + 0.55f * kotlin.math.abs(kotlin.math.sin(animTick * 1.2f + 1.0f))
                    val wave3 = 0.45f + 0.55f * kotlin.math.abs(kotlin.math.sin(animTick * 1.2f + 2.0f))
                    val barStep = radius * 0.28f
                    canvas.drawLine(cx - barStep, cy - radius * 0.30f * wave1, cx - barStep, cy + radius * 0.30f * wave1, iconPaint)
                    canvas.drawLine(cx, cy - radius * 0.44f * wave2, cx, cy + radius * 0.44f * wave2, iconPaint)
                    canvas.drawLine(cx + barStep, cy - radius * 0.30f * wave3, cx + barStep, cy + radius * 0.30f * wave3, iconPaint)
                }
                AgentPhase.THINKING, AgentPhase.ACTING -> {
                    val s = radius * 0.28f
                    canvas.drawRoundRect(RectF(cx - s, cy - s, cx + s, cy + s), s * 0.28f, s * 0.28f, iconPaint)
                }
                AgentPhase.DONE -> {
                    iconPaint.style = Paint.Style.STROKE
                    iconPaint.strokeWidth = radius * 0.14f
                    canvas.drawLine(cx - radius * 0.32f, cy, cx - radius * 0.06f, cy + radius * 0.26f, iconPaint)
                    canvas.drawLine(cx - radius * 0.06f, cy + radius * 0.26f, cx + radius * 0.34f, cy - radius * 0.24f, iconPaint)
                }
                AgentPhase.ERROR -> {
                    iconPaint.style = Paint.Style.STROKE
                    iconPaint.strokeWidth = radius * 0.13f
                    val d = radius * 0.26f
                    canvas.drawLine(cx - d, cy - d, cx + d, cy + d, iconPaint)
                    canvas.drawLine(cx + d, cy - d, cx - d, cy + d, iconPaint)
                }
            }
        }
    }
}
