package com.example.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Full-screen translucent region-picker overlay.
 * The user drags a box over any part of the screen (name, sticker, URL, product card)
 * and taps "اصطاد الجزء ده" to capture and crop that exact normalized RectF (0f..1f).
 */
class RegionSelectOverlay(
    private val context: Context,
    private val onConfirmRegion: (RectF) -> Unit,
    private val onCancel: () -> Unit
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var rootView: FrameLayout? = null
    private var canvasView: SelectionCanvasView? = null
    private var confirmBtn: TextView? = null
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()

    fun show() {
        if (rootView != null) return

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )

        val root = FrameLayout(context)

        val selectionView = SelectionCanvasView(context) { hasValidBox ->
            confirmBtn?.isEnabled = hasValidBox
            confirmBtn?.alpha = if (hasValidBox) 1f else 0.45f
        }
        canvasView = selectionView
        root.addView(
            selectionView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        // Top instruction banner
        val hintBanner = TextView(context).apply {
            text = "اسحب بإصبعك لتحديد الجزء المطلوب على الشاشة"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#D921251E"))
                setStroke(dp(1), Color.parseColor("#FFD8603D"))
            }
        }
        root.addView(
            hintBanner,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = dp(52)
            }
        )

        // Bottom controls (Cancel / Hunt Selected Region)
        val controlsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(26).toFloat()
                setColor(Color.parseColor("#E621251E"))
                setStroke(dp(1), Color.parseColor("#8EBDCF"))
            }
        }

        val cancelButton = TextView(context).apply {
            text = "إلغاء"
            setTextColor(Color.parseColor("#FFFADAD6"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(18), dp(10), dp(18), dp(10))
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18).toFloat()
                setColor(Color.parseColor("#33FFFFFF"))
            }
            setOnClickListener {
                dismiss()
                onCancel()
            }
        }

        val huntButton = TextView(context).apply {
            text = "اصطاد الجزء ده"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            paint.isFakeBoldText = true
            setPadding(dp(20), dp(10), dp(20), dp(10))
            gravity = Gravity.CENTER
            isEnabled = false
            alpha = 0.45f
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18).toFloat()
                setColor(Color.parseColor("#FFD8603D"))
            }
            setOnClickListener {
                val normalized = canvasView?.getNormalizedSelection()
                if (normalized != null) {
                    dismiss()
                    onConfirmRegion(normalized)
                }
            }
        }
        confirmBtn = huntButton

        controlsRow.addView(cancelButton)
        controlsRow.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(10), 1)
        })
        controlsRow.addView(huntButton)

        root.addView(
            controlsRow,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = dp(52)
            }
        )

        rootView = root
        runCatching { windowManager.addView(root, params) }
    }

    fun dismiss() {
        rootView?.let { view ->
            runCatching { windowManager.removeView(view) }
        }
        rootView = null
        canvasView = null
        confirmBtn = null
    }

    private class SelectionCanvasView(
        context: Context,
        private val onSelectionChanged: (Boolean) -> Unit
    ) : View(context) {
        private var startX = 0f
        private var startY = 0f
        private var endX = 0f
        private var endY = 0f
        private var hasRect = false
        private val selectionRect = RectF()
        private val dimPath = Path()

        private val scrimPaint = Paint().apply {
            color = Color.parseColor("#88000000")
            style = Paint.Style.FILL
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFD8603D")
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }
        private val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFFFFCF5")
            style = Paint.Style.STROKE
            strokeWidth = 10f
            strokeCap = Paint.Cap.ROUND
        }

        private val minBoxPx = 42f * context.resources.displayMetrics.density

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.x
                    startY = event.y
                    endX = event.x
                    endY = event.y
                    hasRect = false
                    updateRect()
                    onSelectionChanged(false)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    endX = event.x.coerceIn(0f, width.toFloat())
                    endY = event.y.coerceIn(0f, height.toFloat())
                    updateRect()
                    hasRect = selectionRect.width() >= minBoxPx && selectionRect.height() >= minBoxPx
                    onSelectionChanged(hasRect)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    endX = event.x.coerceIn(0f, width.toFloat())
                    endY = event.y.coerceIn(0f, height.toFloat())
                    updateRect()
                    hasRect = selectionRect.width() >= minBoxPx && selectionRect.height() >= minBoxPx
                    onSelectionChanged(hasRect)
                    invalidate()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        private fun updateRect() {
            selectionRect.set(
                min(startX, endX),
                min(startY, endY),
                max(startX, endX),
                max(startY, endY)
            )
        }

        fun getNormalizedSelection(): RectF? {
            if (!hasRect || width <= 0 || height <= 0) return null
            if (abs(selectionRect.width()) < minBoxPx || abs(selectionRect.height()) < minBoxPx) return null
            return RectF(
                (selectionRect.left / width.toFloat()).coerceIn(0f, 1f),
                (selectionRect.top / height.toFloat()).coerceIn(0f, 1f),
                (selectionRect.right / width.toFloat()).coerceIn(0f, 1f),
                (selectionRect.bottom / height.toFloat()).coerceIn(0f, 1f)
            )
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            dimPath.reset()
            dimPath.fillType = Path.FillType.EVEN_ODD
            dimPath.addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)

            if (selectionRect.width() > 6f && selectionRect.height() > 6f) {
                dimPath.addRoundRect(selectionRect, 20f, 20f, Path.Direction.CCW)
                canvas.drawPath(dimPath, scrimPaint)
                canvas.drawRoundRect(selectionRect, 20f, 20f, borderPaint)

                val c = min(38f, min(selectionRect.width(), selectionRect.height()) * 0.25f)
                // 4 tactile clay crosshair corner brackets
                canvas.drawLine(selectionRect.left, selectionRect.top, selectionRect.left + c, selectionRect.top, cornerPaint)
                canvas.drawLine(selectionRect.left, selectionRect.top, selectionRect.left, selectionRect.top + c, cornerPaint)

                canvas.drawLine(selectionRect.right, selectionRect.top, selectionRect.right - c, selectionRect.top, cornerPaint)
                canvas.drawLine(selectionRect.right, selectionRect.top, selectionRect.right, selectionRect.top + c, cornerPaint)

                canvas.drawLine(selectionRect.left, selectionRect.bottom, selectionRect.left + c, selectionRect.bottom, cornerPaint)
                canvas.drawLine(selectionRect.left, selectionRect.bottom, selectionRect.left, selectionRect.bottom - c, cornerPaint)

                canvas.drawLine(selectionRect.right, selectionRect.bottom, selectionRect.right - c, selectionRect.bottom, cornerPaint)
                canvas.drawLine(selectionRect.right, selectionRect.bottom, selectionRect.right, selectionRect.bottom - c, cornerPaint)
            } else {
                canvas.drawPath(dimPath, scrimPaint)
            }
        }
    }
}
