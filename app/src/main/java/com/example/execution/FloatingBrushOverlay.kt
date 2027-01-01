package com.example.execution

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/**
 * Floating Brush overlay ringkas & dapat digeser bebas di tepi layar.
 * - Kondisi tertutup: hanya 1 gelembung kecil ikon kuas + titik hijau MCP (tidak menutupi canvas game).
 * - Kondisi terbuka: panel mini Gambar / Scan / MCP / Stop / Tutup (auto-tutup saat menggambar!).
 */
class FloatingBrushOverlay(
    private val context: Context,
    private val windowManager: WindowManager,
    private val useAccessibilityOverlay: Boolean = true,
    private val onDrawClick: () -> Unit,
    private val onScanClick: () -> Unit,
    private val onConfirmClick: () -> Unit,
    private val onToggleMcpClick: () -> Unit,
    private val onStopClick: () -> Unit,
    private val onCloseClick: () -> Unit
) {
    private var rootView: LinearLayout? = null
    private var panelView: LinearLayout? = null
    private var bubbleView: TextView? = null
    private var mcpBtn: TextView? = null
    private var feedbackText: TextView? = null
    private var expanded = false
    private var mcpRunning = false

    val isShowing: Boolean get() = rootView != null

    @SuppressLint("ClickableViewAccessibility")
    fun show(): Result<Unit> {
        if (!useAccessibilityOverlay && !Settings.canDrawOverlays(context)) {
            return Result.failure(IllegalStateException("Izin 'Tampil di atas aplikasi lain' belum aktif."))
        }
        if (rootView != null) return Result.success(Unit)

        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val panelBg = GradientDrawable().apply {
            setColor(Color.parseColor("#F018191E"))
            cornerRadius = dp(18).toFloat()
            setStroke(dp(1), Color.parseColor("#55FAF7F2"))
        }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = panelBg
            setPadding(dp(8), dp(6), dp(8), dp(6))
            visibility = if (expanded) android.view.View.VISIBLE else android.view.View.GONE
        }

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        fun makeAction(label: String, textColor: String, onClick: () -> Unit): TextView =
            TextView(context).apply {
                text = label
                textSize = 11f
                setTextColor(Color.parseColor(textColor))
                setPadding(dp(10), dp(8), dp(10), dp(8))
                setOnClickListener { onClick() }
            }

        val drawBtn = makeAction("Gambar", "#8CE99A") {
            setExpanded(false)
            onDrawClick()
        }
        val scanBtn = makeAction("Scan", "#FAF7F2") {
            onScanClick()
        }
        val confirmBtn = makeAction("Simpan", "#F5C36A") {
            onConfirmClick()
        }
        val mcpToggle = makeAction(if (mcpRunning) "MCP:ON" else "MCP:OFF", if (mcpRunning) "#63E6BE" else "#F5C36A") {
            onToggleMcpClick()
        }
        val stopBtn = makeAction("Stop", "#F07167") {
            onStopClick()
        }
        val closeBtn = makeAction("✕", "#ADB5BD") {
            onCloseClick()
        }

        btnRow.addView(drawBtn)
        btnRow.addView(scanBtn)
        btnRow.addView(confirmBtn)
        btnRow.addView(mcpToggle)
        btnRow.addView(stopBtn)
        btnRow.addView(closeBtn)

        val statusHint = TextView(context).apply {
            text = "Siap di atas game"
            textSize = 10f
            setTextColor(Color.parseColor("#CCFAF7F2"))
            setPadding(dp(10), 0, dp(10), dp(2))
            visibility = android.view.View.GONE
        }

        panel.addView(btnRow)
        panel.addView(statusHint)

        val bubbleBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#EE16161A"))
            setStroke(dp(2), Color.parseColor(if (mcpRunning) "#63E6BE" else "#F5C36A"))
        }
        val bubble = TextView(context).apply {
            text = "✎"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#FAF7F2"))
            background = bubbleBg
            width = dp(48)
            height = dp(48)
            contentDescription = "Floating Brush AI Brush"
        }

        val spacer = android.view.View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(6), dp(1))
        }

        root.addView(panel)
        root.addView(spacer)
        root.addView(bubble)

        val type = when {
            useAccessibilityOverlay -> WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else -> {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(10)
            y = dp(180)
        }

        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragged = false

        bubble.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startX = params.x
                    startY = params.y
                    dragged = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = downRawX - ev.rawX // gravity END -> geser kiri menaikkan x
                    val dy = ev.rawY - downRawY
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) {
                        dragged = true
                        params.x = (startX + dx.toInt()).coerceAtLeast(0)
                        params.y = (startY + dy.toInt()).coerceAtLeast(dp(24))
                        try {
                            windowManager.updateViewLayout(root, params)
                        } catch (_: Exception) {
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragged) setExpanded(!expanded)
                    true
                }
                else -> false
            }
        }

        return try {
            windowManager.addView(root, params)
            rootView = root
            panelView = panel
            bubbleView = bubble
            mcpBtn = mcpToggle
            feedbackText = statusHint
            Result.success(Unit)
        } catch (e: Exception) {
            rootView = null
            Result.failure(e)
        }
    }

    fun setExpanded(open: Boolean) {
        expanded = open
        panelView?.visibility = if (open) android.view.View.VISIBLE else android.view.View.GONE
    }

    fun updateMcpRunning(running: Boolean) {
        mcpRunning = running
        mcpBtn?.apply {
            text = if (running) "MCP:ON" else "MCP:OFF"
            setTextColor(Color.parseColor(if (running) "#63E6BE" else "#F5C36A"))
        }
        val bg = bubbleView?.background as? GradientDrawable
        val density = context.resources.displayMetrics.density
        bg?.setStroke((2 * density).toInt(), Color.parseColor(if (running) "#63E6BE" else "#F5C36A"))
    }

    fun showTransientMessage(msg: String) {
        // Panel wajib terbuka: pesan di panel tertutup = gagal diam-diam.
        setExpanded(true)
        feedbackText?.apply {
            text = msg
            visibility = android.view.View.VISIBLE
        }
    }

    fun hide() {
        val view = rootView ?: return
        try {
            windowManager.removeView(view)
        } catch (_: Exception) {
        } finally {
            rootView = null
            panelView = null
            bubbleView = null
            mcpBtn = null
            feedbackText = null
            expanded = false
        }
    }
}
