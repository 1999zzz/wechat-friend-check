package com.wefriendcheck.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.wefriendcheck.app.model.ScanLifecycleState
import com.wefriendcheck.app.model.ScanProgress
import com.wefriendcheck.app.model.ScreenRect
import kotlin.math.abs

/**
 * Compact draggable overlay rendered via TYPE_ACCESSIBILITY_OVERLAY (requires no extra
 * SYSTEM_ALERT_WINDOW permission). Exposes its on-screen ScreenRect so the perception engine
 * excludes the pill's own text from classification and OCR results.
 */
class OverlayController(
    private val service: AccessibilityService,
    private val onTogglePause: () -> Unit,
    private val onDiagnostic: () -> Unit,
    private val onStop: () -> Unit,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = service.getSystemService(WindowManager::class.java)

    private var rootView: LinearLayout? = null
    private var statusLabel: TextView? = null
    private var pauseButton: TextView? = null
    private var stopButton: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var diagnosticOnlyMode: Boolean = false

    @Volatile
    private var cachedBounds: ScreenRect? = null

    fun getOverlayBoundsOnScreen(): ScreenRect? {
        val view = rootView ?: return null
        if (!view.isAttachedToWindow) return null
        return cachedBounds
    }

    @SuppressLint("ClickableViewAccessibility")
    fun show(diagnosticOnly: Boolean) {
        mainHandler.post {
            diagnosticOnlyMode = diagnosticOnly
            if (rootView != null) {
                updateButtonsForMode(diagnosticOnly)
                refreshBounds()
                return@post
            }

            val container = LinearLayout(service).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(16).toFloat()
                    setColor(Color.parseColor("#E61C2420"))
                    setStroke(dp(1), Color.parseColor("#6607C160"))
                }
                elevation = dp(6).toFloat()
            }

            val titleTv = TextView(service).apply {
                text = if (diagnosticOnly) "页面诊断悬浮球（可拖动）" else "准备就绪"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                maxLines = 2
            }
            statusLabel = titleTv
            container.addView(titleTv)

            val row = LinearLayout(service).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, 0)
            }

            val pauseBtn = makeChipButton("暂停", "#2E7D32") { onTogglePause() }
            val diagBtn = makeChipButton("诊断", "#1565C0") { onDiagnostic() }
            val stopBtn = makeChipButton(if (diagnosticOnly) "关闭" else "停止", "#C62828") { onStop() }

            pauseButton = pauseBtn
            stopButton = stopBtn

            row.addView(pauseBtn, buttonParams())
            row.addView(diagBtn, buttonParams(marginStartDp = 6))
            row.addView(stopBtn, buttonParams(marginStartDp = 6))
            container.addView(row)

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.END
                x = dp(12)
                y = dp(96)
            }

            var downRawX = 0f
            var downRawY = 0f
            var startX = 0
            var startY = 0
            var dragging = false

            container.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downRawX = event.rawX
                        downRawY = event.rawY
                        startX = params.x
                        startY = params.y
                        dragging = false
                        false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - downRawX).toInt()
                        val dy = (event.rawY - downRawY).toInt()
                        if (abs(dx) > dp(4) || abs(dy) > dp(4)) {
                            dragging = true
                            // Gravity is TOP|END, so moving right decreases x.
                            params.x = (startX - dx).coerceAtLeast(0)
                            params.y = (startY + dy).coerceAtLeast(0)
                            runCatching { windowManager.updateViewLayout(container, params) }
                            refreshBounds()
                            true
                        } else {
                            false
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        refreshBounds()
                        dragging
                    }
                    else -> false
                }
            }

            container.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                refreshBounds()
            }

            runCatching {
                windowManager.addView(container, params)
                rootView = container
                layoutParams = params
                updateButtonsForMode(diagnosticOnly)
                container.post { refreshBounds() }
                ScanRuntimeBus.updateOverlayVisible(true)
            }
        }
    }

    fun updateProgress(progress: ScanProgress) {
        mainHandler.post {
            if (diagnosticOnlyMode) return@post
            val countText = "${progress.checkedInSession}/${progress.sessionTarget}"
            val label = when (progress.lifecycle) {
                ScanLifecycleState.RUNNING -> "${countText} · ${progress.statusMessage.ifBlank { progress.currentContact }}"
                ScanLifecycleState.PAUSED_REST -> "休眠 ${progress.restRemainingSec}s · $countText"
                ScanLifecycleState.PAUSED_USER -> "已暂停 · $countText"
                ScanLifecycleState.PAUSED_BATCH_LIMIT -> "批次完成 · $countText"
                ScanLifecycleState.PAUSED_CIRCUIT_BREAKER -> "已熔断 · $countText"
                ScanLifecycleState.COMPLETED -> "已完成 · $countText"
                ScanLifecycleState.IDLE -> "待机中"
            }
            statusLabel?.text = label
            pauseButton?.text = if (progress.lifecycle == ScanLifecycleState.PAUSED_USER) "继续" else "暂停"
            refreshBounds()
        }
    }

    fun setDiagnosticStatus(message: String) {
        mainHandler.post {
            statusLabel?.text = message
            refreshBounds()
        }
    }

    fun hide() {
        mainHandler.post {
            val view = rootView
            if (view != null) {
                runCatching { windowManager.removeView(view) }
            }
            rootView = null
            statusLabel = null
            pauseButton = null
            stopButton = null
            layoutParams = null
            cachedBounds = null
            ScanRuntimeBus.updateOverlayVisible(false)
        }
    }

    private fun updateButtonsForMode(diagnosticOnly: Boolean) {
        pauseButton?.visibility = if (diagnosticOnly) View.GONE else View.VISIBLE
        stopButton?.text = if (diagnosticOnly) "关闭" else "停止"
    }

    private fun refreshBounds() {
        val view = rootView ?: return
        if (!view.isAttachedToWindow) return
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        val rect = ScreenRect(
            left = loc[0],
            top = loc[1],
            right = loc[0] + view.width,
            bottom = loc[1] + view.height,
        )
        if (rect.isValid) {
            cachedBounds = rect
        }
    }

    private fun makeChipButton(label: String, colorHex: String, onClick: () -> Unit): TextView {
        return TextView(service).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor(colorHex))
            }
            setOnClickListener { onClick() }
        }
    }

    private fun buttonParams(marginStartDp: Int = 0): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            if (marginStartDp > 0) {
                marginStart = dp(marginStartDp)
            }
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            service.resources.displayMetrics,
        ).toInt()
    }
}
