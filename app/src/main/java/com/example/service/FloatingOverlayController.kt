package com.example.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import com.example.R
import com.example.data.DisplayDialect
import kotlin.math.abs

private const val TAG = "FloatingOverlay"

class FloatingOverlayController(
    private val context: Context,
    private val onTogglePanel: () -> Unit,
    private val onClosePanel: () -> Unit,
    private val onTogglePause: () -> Unit,
    private val onStopService: () -> Unit,
    private val onToggleDialect: () -> Unit,
    private val onNewVideoSession: () -> Unit,
    private val onDismissToast: (Long) -> Unit,
    private val onOpenApp: () -> Unit
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val cairoTypeface: Typeface? = ResourcesCompat.getFont(context, R.font.cairo)

    private var bubbleView: View? = null
    private var bubbleRingView: FrameLayout? = null
    private var bubbleBadgeView: TextView? = null

    private var toastOverlayView: LinearLayout? = null
    private var toastItemsContainer: LinearLayout? = null
    private var toastStatusLine: TextView? = null

    private var panelOverlayView: LinearLayout? = null
    private var panelTitleView: TextView? = null
    private var panelDialectChip: TextView? = null
    private var panelPauseBtn: TextView? = null
    private var panelListContainer: LinearLayout? = null

    private var isShowing = false

    // Diff caches to prevent flicker or breaking touch/scroll
    private var lastBubbleVisualKey = -1
    private var lastBadgeCount = -1
    private var lastToastSignature = ""
    private var lastToastVisible: Boolean? = null
    private var lastStatusText = ""
    private var lastPanelOpen: Boolean? = null
    private var lastPanelSignature = ""
    private var lastPaused: Boolean? = null
    private var lastDialect: DisplayDialect? = null

    private val overlayType: Int
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        context.resources.displayMetrics
    ).toInt()

    private fun roundedBg(
        fillColor: Int,
        radiusDp: Int,
        strokeColor: Int? = null,
        strokeWidthDp: Int = 1
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radiusDp).toFloat()
        setColor(fillColor)
        if (strokeColor != null) {
            setStroke(dp(strokeWidthDp), strokeColor)
        }
    }

    fun show() {
        if (isShowing) return
        try {
            resetCaches()
            setupBubble()
            setupFiveSecondToastStrip()
            setupVideoSessionPanel()
            isShowing = true
        } catch (e: Exception) {
            Log.e(TAG, "Unable to attach overlay windows", e)
            hide()
        }
    }

    fun hide() {
        if (!isShowing) return
        listOf(bubbleView, toastOverlayView, panelOverlayView).forEach { v ->
            if (v != null) {
                try {
                    windowManager.removeView(v)
                } catch (_: Exception) {
                }
            }
        }
        bubbleView = null
        toastOverlayView = null
        panelOverlayView = null
        isShowing = false
        resetCaches()
    }

    private fun resetCaches() {
        lastBubbleVisualKey = -1
        lastBadgeCount = -1
        lastToastSignature = ""
        lastToastVisible = null
        lastStatusText = ""
        lastPanelOpen = null
        lastPanelSignature = ""
        lastPaused = null
        lastDialect = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupBubble() {
        val wrapper = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
        }

        val circle = FrameLayout(context).apply {
            background = roundedBg(
                fillColor = Color.parseColor("#E60D7377"),
                radiusDp = 30,
                strokeColor = Color.WHITE,
                strokeWidthDp = 2
            )
            elevation = dp(7).toFloat()
            contentDescription = context.getString(R.string.app_name)
        }
        bubbleRingView = circle

        val icon = ImageView(context).apply {
            setImageResource(R.drawable.ic_notif_wave)
            setColorFilter(Color.WHITE)
            setPadding(dp(13), dp(13), dp(13), dp(13))
            contentDescription = context.getString(R.string.app_name)
        }
        circle.addView(icon, FrameLayout.LayoutParams(dp(54), dp(54)))

        val badge = TextView(context).apply {
            text = "0"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = cairoTypeface ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = roundedBg(
                fillColor = Color.parseColor("#E07A2F"),
                radiusDp = 10,
                strokeColor = Color.WHITE,
                strokeWidthDp = 1
            )
            visibility = View.GONE
            elevation = dp(9).toFloat()
        }
        bubbleBadgeView = badge

        val circleLp = FrameLayout.LayoutParams(dp(54), dp(54)).apply {
            topMargin = dp(4)
            marginEnd = dp(4)
        }
        val badgeLp = FrameLayout.LayoutParams(dp(22), dp(22)).apply {
            gravity = Gravity.TOP or Gravity.END
        }

        wrapper.addView(circle, circleLp)
        wrapper.addView(badge, badgeLp)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(10)
            y = dp(180)
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var moved = false

        circle.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    val dm = context.resources.displayMetrics
                    val maxX = (dm.widthPixels - dp(62)).coerceAtLeast(0)
                    val maxY = (dm.heightPixels - dp(110)).coerceAtLeast(dp(40))
                    params.x = (initialX - dx).coerceIn(0, maxX)
                    params.y = (initialY + dy).coerceIn(dp(40), maxY)
                    try {
                        windowManager.updateViewLayout(wrapper, params)
                    } catch (_: Exception) {
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        onTogglePanel()
                    }
                    true
                }
                else -> false
            }
        }

        bubbleView = wrapper
        windowManager.addView(wrapper, params)
    }

    private fun setupFiveSecondToastStrip() {
        val wrapper = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
            setPadding(dp(12), dp(4), dp(12), dp(4))
        }

        // Tiny subtle status pill (shown only during errors or active translating)
        val statusView = TextView(context).apply {
            setTextColor(Color.parseColor("#E3F9FA"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = cairoTypeface ?: Typeface.DEFAULT_BOLD
            background = roundedBg(
                fillColor = Color.parseColor("#DC0B2628"),
                radiusDp = 14,
                strokeColor = Color.parseColor("#554FD1D4"),
                strokeWidthDp = 1
            )
            setPadding(dp(12), dp(4), dp(12), dp(4))
            visibility = View.GONE
            maxLines = 2
            gravity = Gravity.CENTER
            ellipsize = TextUtils.TruncateAt.END
        }
        toastStatusLine = statusView

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        toastItemsContainer = container

        wrapper.addView(statusView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(4) })
        wrapper.addView(container, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(156)
        }

        toastOverlayView = wrapper
        windowManager.addView(wrapper, params)
    }

    private fun setupVideoSessionPanel() {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            visibility = View.GONE
            background = roundedBg(
                fillColor = Color.parseColor("#F7FBF9F5"),
                radiusDp = 24,
                strokeColor = Color.parseColor("#CC0D7377"),
                strokeWidthDp = 2
            )
            elevation = dp(12).toFloat()
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }

        // Top Header Row
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }

        val title = TextView(context).apply {
            text = context.getString(R.string.overlay_panel_title)
            setTextColor(Color.parseColor("#0D7377"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = cairoTypeface ?: Typeface.DEFAULT_BOLD
        }
        panelTitleView = title

        val dialectChip = TextView(context).apply {
            text = context.getString(R.string.overlay_mode_baladi)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = cairoTypeface ?: Typeface.DEFAULT_BOLD
            background = roundedBg(Color.parseColor("#E07A2F"), radiusDp = 12)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            setOnClickListener { onToggleDialect() }
        }
        panelDialectChip = dialectChip

        val closeBtn = TextView(context).apply {
            text = "✕"
            setTextColor(Color.parseColor("#3E5557"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = cairoTypeface ?: Typeface.DEFAULT_BOLD
            setPadding(dp(12), dp(4), dp(6), dp(4))
            setOnClickListener { onClosePanel() }
        }

        header.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(dialectChip, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(6) })
        header.addView(closeBtn)

        // Action Controls Row
        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(0, dp(8), 0, dp(8))
        }

        fun makePillButton(label: String, bgHex: String, fgHex: String, onClick: () -> Unit): TextView {
            return TextView(context).apply {
                text = label
                setTextColor(Color.parseColor(fgHex))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = cairoTypeface ?: Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                background = roundedBg(Color.parseColor(bgHex), radiusDp = 12)
                setPadding(dp(10), dp(7), dp(10), dp(7))
                isSingleLine = true
                setOnClickListener { onClick() }
            }
        }

        val pauseBtn = makePillButton(context.getString(R.string.overlay_pause), "#D9EFEF", "#053335") {
            onTogglePause()
        }
        panelPauseBtn = pauseBtn

        val newPageBtn = makePillButton(context.getString(R.string.overlay_new_video), "#FDECE0", "#472003") {
            onNewVideoSession()
        }
        val openAppBtn = makePillButton(context.getString(R.string.overlay_open_app), "#E6ECEC", "#132223") {
            onClosePanel()
            onOpenApp()
        }
        val stopBtn = makePillButton(context.getString(R.string.overlay_stop), "#FFDAD6", "#93000A") {
            onStopService()
        }

        val lp = { marginEndDp: Int ->
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (marginEndDp > 0) marginEnd = dp(marginEndDp)
            }
        }
        controls.addView(pauseBtn, lp(6))
        controls.addView(newPageBtn, lp(6))
        controls.addView(openAppBtn, lp(6))
        controls.addView(stopBtn, lp(0))

        // Scrollable list of ALL terms explained during the CURRENT video
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
        }
        val listContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        panelListContainer = listContainer
        scroll.addView(listContainer)

        val maxListHeightPx = (context.resources.displayMetrics.heightPixels * 0.44f).toInt().coerceAtLeast(dp(220))

        card.addView(header)
        card.addView(controls)
        card.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            maxListHeightPx
        ))

        val params = WindowManager.LayoutParams(
            (context.resources.displayMetrics.widthPixels * 0.92f).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }

        panelOverlayView = card
        windowManager.addView(card, params)
    }

    @SuppressLint("ClickableViewAccessibility")
    fun render(state: OverlayRuntimeState) {
        if (!isShowing) return

        // 1. Update floating circle visual state + session term count badge
        val bubbleKey = when {
            state.isPaused -> 1
            state.lastError != null -> 2
            state.isTranslating -> 3
            state.speechDetected -> 4
            else -> 5
        }
        if (bubbleKey != lastBubbleVisualKey) {
            lastBubbleVisualKey = bubbleKey
            val bg = when (bubbleKey) {
                1 -> Color.parseColor("#CC475758")
                2 -> Color.parseColor("#E6B3261E")
                3 -> Color.parseColor("#F0E07A2F")
                4 -> Color.parseColor("#F014919B")
                else -> Color.parseColor("#E60D7377")
            }
            bubbleRingView?.background = roundedBg(
                fillColor = bg,
                radiusDp = 30,
                strokeColor = if (bubbleKey == 4) Color.parseColor("#FFFFC178") else Color.WHITE,
                strokeWidthDp = 2
            )
        }

        val count = state.sessionWords.size
        if (count != lastBadgeCount) {
            lastBadgeCount = count
            bubbleBadgeView?.visibility = if (count > 0) View.VISIBLE else View.GONE
            bubbleBadgeView?.text = if (count > 99) "99+" else count.toString()
        }

        // 2. Render 5-second pop-up toasts when panel is closed
        val showToastLayer = !state.isPanelOpen && (
            state.toastTags.isNotEmpty() || state.lastError != null || state.isTranslating
        )
        if (lastToastVisible != showToastLayer) {
            lastToastVisible = showToastLayer
            toastOverlayView?.visibility = if (showToastLayer) View.VISIBLE else View.GONE
        }

        val statusMsg = when {
            state.lastError != null -> state.lastError.take(84)
            state.isTranslating -> context.getString(R.string.overlay_status_translating)
            else -> ""
        }
        if (statusMsg != lastStatusText) {
            lastStatusText = statusMsg
            toastStatusLine?.text = statusMsg
            toastStatusLine?.visibility = if (statusMsg.isNotBlank()) View.VISIBLE else View.GONE
        }

        val toastSig = buildString {
            append(state.displayDialect.storageKey).append('|')
            state.toastTags.forEach { append(it.id).append(',') }
        }
        if (toastSig != lastToastSignature) {
            lastToastSignature = toastSig
            val tc = toastItemsContainer
            tc?.removeAllViews()
            if (tc != null) {
                state.toastTags.forEach { tag ->
                    val meaning = if (state.displayDialect == DisplayDialect.BALADI) {
                        tag.word.baladiMeaning
                    } else {
                        tag.word.fushaMeaning
                    }
                    val pill = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutDirection = View.LAYOUT_DIRECTION_RTL
                        background = roundedBg(
                            fillColor = Color.parseColor("#F00B2A2C"),
                            radiusDp = 16,
                            strokeColor = Color.parseColor("#AAE07A2F"),
                            strokeWidthDp = 1
                        )
                        setPadding(dp(14), dp(8), dp(14), dp(8))
                        elevation = dp(5).toFloat()
                    }
                    val topRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    val eng = TextView(context).apply {
                        text = tag.word.englishWord
                        setTextColor(Color.parseColor("#FFD2A4"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                        typeface = cairoTypeface ?: Typeface.DEFAULT_BOLD
                    }
                    val dot = TextView(context).apply {
                        text = "  •  "
                        setTextColor(Color.parseColor("#66FFFFFF"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    }
                    val ar = TextView(context).apply {
                        text = meaning
                        setTextColor(Color.WHITE)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                        typeface = cairoTypeface ?: Typeface.DEFAULT_BOLD
                    }
                    topRow.addView(eng)
                    topRow.addView(dot)
                    topRow.addView(ar)
                    pill.addView(topRow)

                    if (tag.word.simpleExplanation.isNotBlank()) {
                        val exp = TextView(context).apply {
                            text = tag.word.simpleExplanation
                            setTextColor(Color.parseColor("#D6F1F2"))
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                            typeface = cairoTypeface ?: Typeface.DEFAULT
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                            setPadding(0, dp(2), 0, 0)
                        }
                        pill.addView(exp)
                    }

                    // Tap or swipe horizontally to dismiss early
                    var downX = 0f
                    var swiped = false
                    pill.setOnTouchListener { view, event ->
                        when (event.action) {
                            MotionEvent.ACTION_DOWN -> {
                                downX = event.rawX
                                swiped = false
                                true
                            }
                            MotionEvent.ACTION_MOVE -> {
                                val dx = event.rawX - downX
                                if (abs(dx) > dp(10)) {
                                    view.translationX = dx
                                    view.alpha = (1f - abs(dx) / dp(120).toFloat()).coerceIn(0.25f, 1f)
                                    swiped = true
                                }
                                true
                            }
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                val dx = event.rawX - downX
                                if (!swiped || abs(dx) > dp(52)) {
                                    onDismissToast(tag.id)
                                } else {
                                    view.animate().translationX(0f).alpha(1f).setDuration(120).start()
                                }
                                true
                            }
                            else -> false
                        }
                    }

                    tc.addView(pill, LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(6) })
                }
            }
        }

        // 3. Render floating circle's Video Session Panel
        if (lastPanelOpen != state.isPanelOpen) {
            lastPanelOpen = state.isPanelOpen
            panelOverlayView?.visibility = if (state.isPanelOpen) View.VISIBLE else View.GONE
        }
        if (lastPaused != state.isPaused) {
            lastPaused = state.isPaused
            panelPauseBtn?.text = if (state.isPaused) {
                context.getString(R.string.overlay_resume)
            } else {
                context.getString(R.string.overlay_pause)
            }
        }
        if (lastDialect != state.displayDialect) {
            lastDialect = state.displayDialect
            panelDialectChip?.text = if (state.displayDialect == DisplayDialect.BALADI) {
                context.getString(R.string.overlay_mode_baladi)
            } else {
                context.getString(R.string.overlay_mode_fusha)
            }
        }

        val panelSig = buildString {
            append(state.displayDialect.storageKey)
            append('|').append(state.videoSessionNumber)
            append('|').append(state.detectedTopic).append('|')
            state.sessionWords.forEach { append(it.id).append(',') }
        }
        if (panelSig == lastPanelSignature) return
        lastPanelSignature = panelSig

        val topicSuffix = if (state.detectedTopic.isNotBlank()) " • ${state.detectedTopic}" else ""
        panelTitleView?.text = "${context.getString(R.string.overlay_panel_title)} (${state.sessionWords.size})$topicSuffix"

        val listContainer = panelListContainer ?: return
        listContainer.removeAllViews()

        if (state.sessionWords.isEmpty()) {
            val empty = TextView(context).apply {
                text = context.getString(R.string.overlay_panel_empty)
                setTextColor(Color.parseColor("#465B5C"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = cairoTypeface ?: Typeface.DEFAULT
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(28), dp(12), dp(28))
            }
            listContainer.addView(empty)
            return
        }

        state.sessionWords.forEach { tag ->
            val meaning = if (state.displayDialect == DisplayDialect.BALADI) {
                tag.word.baladiMeaning
            } else {
                tag.word.fushaMeaning
            }
            val secondary = if (state.displayDialect == DisplayDialect.BALADI) {
                tag.word.fushaMeaning
            } else {
                tag.word.baladiMeaning
            }

            val rowCard = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutDirection = View.LAYOUT_DIRECTION_RTL
                background = roundedBg(
                    fillColor = Color.WHITE,
                    radiusDp = 14,
                    strokeColor = Color.parseColor("#DBE4E4"),
                    strokeWidthDp = 1
                )
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }

            val topLine = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val eng = TextView(context).apply {
                text = tag.word.englishWord
                setTextColor(Color.parseColor("#0D7377"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = cairoTypeface ?: Typeface.DEFAULT_BOLD
            }
            val ar = TextView(context).apply {
                text = "  —  $meaning"
                setTextColor(Color.parseColor("#132223"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = cairoTypeface ?: Typeface.DEFAULT_BOLD
            }
            topLine.addView(eng)
            topLine.addView(ar)
            rowCard.addView(topLine)

            if (secondary.isNotBlank() && secondary != meaning) {
                val sec = TextView(context).apply {
                    text = if (state.displayDialect == DisplayDialect.BALADI) "فصحى: $secondary" else "بالبلدي: $secondary"
                    setTextColor(Color.parseColor("#5B7172"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    typeface = cairoTypeface ?: Typeface.DEFAULT
                }
                rowCard.addView(sec)
            }

            if (tag.word.simpleExplanation.isNotBlank()) {
                val exp = TextView(context).apply {
                    text = "المقصد: ${tag.word.simpleExplanation}"
                    setTextColor(Color.parseColor("#084C4F"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    typeface = cairoTypeface ?: Typeface.DEFAULT
                    background = roundedBg(Color.parseColor("#E5F3F3"), radiusDp = 10)
                    setPadding(dp(8), dp(5), dp(8), dp(5))
                }
                rowCard.addView(exp, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(5) })
            }

            listContainer.addView(rowCard, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) })
        }
    }
}
