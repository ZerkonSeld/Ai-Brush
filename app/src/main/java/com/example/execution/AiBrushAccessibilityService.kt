package com.example.execution

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Looper
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.example.composition.DarknessGrid
import com.example.domain.CalibrationMap
import com.example.domain.ExecutionPlan
import com.example.domain.ExecutionStatus
import com.example.domain.NormalizedRect
import com.example.domain.RegionBox
import com.example.domain.ValidatedStroke
import com.example.mcp.McpChatMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * Lapis 5: Eksekusi gesture nyata menggunakan AccessibilityService.dispatchGesture.
 * - Loop real-time ambil screenshot per region (API 30+) untuk mengukur kegelapan pixel nyata.
 * - Menghentikan penambahan stroke di region bila target kegelapan pixel sudah tercapai.
 * - Tidak membaca memori aplikasi lain dan memeriksa SafetyGuard pada SETIAP stroke.
 * - Menampilkan Pill kecil jujur (Tahap + Persen + Pause/Stop saja).
 */
class AiBrushAccessibilityService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var executionJob: Job? = null
    @Volatile private var paused = false
    @Volatile private var stopped = false

    private var windowManager: WindowManager? = null
    private var pillView: LinearLayout? = null
    private var pillLabel: TextView? = null
    private var pillPauseBtn: Button? = null
    private var floatingBrush: FloatingBrushOverlay? = null
    private var regionPickerView: FrameLayout? = null

    /**
     * MCP draw_strokes berjalan di thread IO server; menyentuh View overlay
     * dari sana melempar CalledFromWrongThreadException dan membunuh proses.
     * Semua sentuhan View WAJIB lewat sini.
     */
    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else scope.launch { block() }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(WindowManager::class.java)
        windowManager?.let { wm ->
            floatingBrush = FloatingBrushOverlay(
                context = this,
                windowManager = wm,
                onDrawClick = {
                    val res = ExecutionBus.startCurrentPlanFromOverlay()
                    if (res.isFailure) {
                        floatingBrush?.showTransientMessage(
                            res.exceptionOrNull()?.message ?: "Tidak bisa menggambar"
                        )
                    }
                },
                onScanClick = { scanLiveScreenAndUpdateCalibration() },
                onConfirmClick = {
                    val res = ExecutionBus.confirmCurrentCalibration()
                    floatingBrush?.showTransientMessage(
                        if (res.isSuccess) "Kalibrasi disimpan — tekan Gambar"
                        else res.exceptionOrNull()?.message ?: "Gagal menyimpan kalibrasi"
                    )
                },
                onToggleMcpClick = {
                    val res = ExecutionBus.toggleMcpServer()
                    if (res.isFailure) {
                        floatingBrush?.showTransientMessage("MCP gagal: ${res.exceptionOrNull()?.message?.take(22)}")
                    } else {
                        val on = res.getOrDefault(false)
                        floatingBrush?.showTransientMessage(if (on) "MCP ON :20129" else "MCP OFF")
                    }
                },
                onStartFunnelClick = {
                    ExecutionBus.requestStartFunnelFromOverlay()
                    val fCfg = ExecutionBus.funnelConfig.value
                    floatingBrush?.showTransientMessage(
                        if (fCfg.enabled && !fCfg.publicBaseUrl.isNullOrBlank()) {
                            "Funnel aktif: ${fCfg.publicBaseUrl}"
                        } else {
                            "Menyalakan Funnel & MCP..."
                        }
                    )
                },
                onStopClick = { stopExecution() },
                onCloseClick = { ExecutionBus.setFloatingBrushVisible(false) },
                onSendChatClick = { msg ->
                    if (!ExecutionBus.mcpState.value.isRunning) {
                        ExecutionBus.startMcpServer()
                    }
                    ExecutionBus.sendUserChatMessage(msg)
                },
                onChatOpened = {
                    ExecutionBus.markAgentRepliesSeenByUser()
                },
                onRegionPresetClick = { preset ->
                    val updated = ExecutionBus.updateDrawRegionPreset(preset)
                    floatingBrush?.showTransientMessage(
                        if (updated.drawRegionEnabled) {
                            "Region aktif: ${updated.regionSummaryLabel()} ${updated.activeGridBounds()?.formatRange().orEmpty()}"
                        } else {
                            "Region dimatikan (seluruh canvas aktif)"
                        }
                    )
                },
                onPickRegionBoxClick = {
                    openRegionBoxPickerOverlay()
                }
            )
        }
        ExecutionBus.attachService(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Hanya package foreground yang dicatat (untuk profil kalibrasi per
        // aplikasi + jeda saat aplikasi berubah). Isi/teks game tidak dibaca.
        val pkg = event?.packageName?.toString()
        if (!pkg.isNullOrBlank() && pkg != packageName) {
            ExecutionBus.noteForegroundPackage(pkg)
        }
    }

    /** Ketuk titik input lalu isi teks via node editable yang fokus. */
    suspend fun setTextAtNormalized(point: com.example.domain.NormalizedPoint, text: String): Boolean {
        if (!dispatchTapAtNormalized(point)) return false
        kotlinx.coroutines.delay(450)
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT)
        val target = focused ?: findEditableNode(root)
        if (target == null) return false
        val args = android.os.Bundle().apply {
            putCharSequence(
                android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                text
            )
        }
        val ok = target.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (ok) {
            kotlinx.coroutines.delay(250)
            // Enter untuk menerapkan (bila node mendukung IME enter / klik).
            try {
                target.performAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            } catch (_: Exception) {
            }
        }
        return ok
    }

    /** Teks terlihat di jendela aktif (tema/timer Speed Draw). Baca saja, maks 80 node. */
    fun readVisibleTexts(): List<String> {
        val root = rootInActiveWindow ?: return emptyList()
        val out = mutableListOf<String>()
        fun walk(node: android.view.accessibility.AccessibilityNodeInfo, depth: Int) {
            if (out.size >= 80 || depth > 12) return
            node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out += it }
            node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out += it }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { walk(it, depth + 1) }
            }
        }
        walk(root, 0)
        return out
    }

    private fun findEditableNode(
        node: android.view.accessibility.AccessibilityNodeInfo
    ): android.view.accessibility.AccessibilityNodeInfo? {
        if (node.isEditable) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findEditableNode(child)?.let { return it }
        }
        return null
    }

    override fun onInterrupt() {
        stopExecution()
    }

    override fun onDestroy() {
        stopExecution()
        removePill()
        dismissRegionBoxPickerOverlay()
        floatingBrush?.hide()
        floatingBrush = null
        ExecutionBus.detachService()
        scope.cancel()
        super.onDestroy()
    }

    fun setFloatingBrushVisible(visible: Boolean) {
        scope.launch {
            if (visible) {
                val res = floatingBrush?.show()
                if (res != null && res.isFailure) {
                    val reason = res.exceptionOrNull()?.message ?: "Overlay ditolak sistem."
                    ExecutionBus.reportOverlayError(reason)
                } else {
                    val fCfg = ExecutionBus.funnelConfig.value
                    floatingBrush?.updateMcpRunning(
                        ExecutionBus.mcpState.value.isRunning,
                        fCfg.enabled && !fCfg.publicBaseUrl.isNullOrBlank()
                    )
                    val cal = ExecutionBus.activeCalibration.value
                    floatingBrush?.updateRegionState(cal.regionSummaryLabel(), cal.drawRegionEnabled)
                    floatingBrush?.updateChatMessages(
                        ExecutionBus.chatMessages.value,
                        ExecutionBus.unreadAgentReplyCount.value
                    )
                }
            } else {
                dismissRegionBoxPickerOverlay()
                floatingBrush?.hide()
            }
        }
    }

    fun updateFloatingBrushMcpState(running: Boolean, funnelIsActive: Boolean = false) {
        runOnMain {
            floatingBrush?.updateMcpRunning(running, funnelIsActive)
        }
    }

    fun updateFloatingBrushRegion(label: String, enabled: Boolean) {
        runOnMain {
            floatingBrush?.updateRegionState(label, enabled)
        }
    }

    fun updateFloatingBrushChat(messages: List<McpChatMessage>, unreadAgentCount: Int) {
        runOnMain {
            floatingBrush?.updateChatMessages(messages, unreadAgentCount)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun openRegionBoxPickerOverlay() {
        runOnMain {
            val wm = windowManager ?: return@runOnMain
            val cal = ExecutionBus.activeCalibration.value
            val canvasBounds = cal.canvas
            if (canvasBounds == null) {
                floatingBrush?.showTransientMessage("Scan canvas dulu sebelum atur region bebas.")
                return@runOnMain
            }
            dismissRegionBoxPickerOverlay()

            val metrics = getRealDisplayMetrics()
            val screenW = metrics.widthPixels.toFloat().coerceAtLeast(1f)
            val screenH = metrics.heightPixels.toFloat().coerceAtLeast(1f)
            val minW = (canvasBounds.width * 0.10f).coerceAtLeast(0.05f)
            val minH = (canvasBounds.height * 0.10f).coerceAtLeast(0.05f)

            var editingRect = cal.screenAllowedDrawRect() ?: NormalizedRect(
                left = canvasBounds.left + canvasBounds.width * 0.2f,
                top = canvasBounds.top + canvasBounds.height * 0.2f,
                right = canvasBounds.left + canvasBounds.width * 0.8f,
                bottom = canvasBounds.top + canvasBounds.height * 0.8f
            )

            // 0=NONE, 1=TL, 2=TR, 3=BL, 4=BR, 5=MOVE
            var grabMode = 0
            var downNx = 0f
            var downNy = 0f
            var startRect = editingRect

            val gridInfoView = TextView(this).apply {
                textSize = 11f
                setTextColor(Color.parseColor("#FFF5C36A"))
            }

            fun refreshGridInfo() {
                val rel = cal.screenRegionToCanvasRelative(editingRect)
                gridInfoView.text = if (rel != null) {
                    val gx0 = (rel.left * 50f).toInt()
                    val gy0 = (rel.top * 50f).toInt()
                    val gx1 = (rel.right * 50f).toInt()
                    val gy1 = (rel.bottom * 50f).toInt()
                    "X:$gx0..$gx1, Y:$gy0..$gy1"
                } else {
                    "Seret sudut / dalam kotak"
                }
            }
            refreshGridInfo()

            val boxView = object : View(this) {
                private val canvasOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = 4f
                    color = Color.parseColor("#992D6A4F")
                }
                private val regionFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    color = Color.parseColor("#33F5C36A")
                }
                private val regionStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = 5f
                    color = Color.parseColor("#FFF5C36A")
                }
                private val handleOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    color = Color.parseColor("#FFF5C36A")
                }
                private val handleInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    color = Color.WHITE
                }

                override fun onDraw(canvas: Canvas) {
                    super.onDraw(canvas)
                    canvas.drawRect(
                        canvasBounds.left * width,
                        canvasBounds.top * height,
                        canvasBounds.right * width,
                        canvasBounds.bottom * height,
                        canvasOutlinePaint
                    )
                    val l = editingRect.left * width
                    val t = editingRect.top * height
                    val r = editingRect.right * width
                    val b = editingRect.bottom * height
                    canvas.drawRect(l, t, r, b, regionFillPaint)
                    canvas.drawRect(l, t, r, b, regionStrokePaint)
                    for ((hx, hy) in listOf(l to t, r to t, l to b, r to b)) {
                        canvas.drawCircle(hx, hy, 18f, handleOuterPaint)
                        canvas.drawCircle(hx, hy, 8f, handleInnerPaint)
                    }
                }
            }

            boxView.setOnTouchListener { _, ev ->
                val nx = (ev.rawX / screenW).coerceIn(canvasBounds.left, canvasBounds.right)
                val ny = (ev.rawY / screenH).coerceIn(canvasBounds.top, canvasBounds.bottom)
                when (ev.action) {
                    MotionEvent.ACTION_DOWN -> {
                        downNx = nx
                        downNy = ny
                        startRect = editingRect
                        val tol = 0.06f
                        grabMode = when {
                            kotlin.math.hypot(nx - editingRect.left, ny - editingRect.top) <= tol -> 1
                            kotlin.math.hypot(nx - editingRect.right, ny - editingRect.top) <= tol -> 2
                            kotlin.math.hypot(nx - editingRect.left, ny - editingRect.bottom) <= tol -> 3
                            kotlin.math.hypot(nx - editingRect.right, ny - editingRect.bottom) <= tol -> 4
                            editingRect.contains(nx, ny) -> 5
                            else -> 0
                        }
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        editingRect = when (grabMode) {
                            1 -> NormalizedRect(
                                left = nx.coerceIn(canvasBounds.left, startRect.right - minW),
                                top = ny.coerceIn(canvasBounds.top, startRect.bottom - minH),
                                right = startRect.right,
                                bottom = startRect.bottom
                            )
                            2 -> NormalizedRect(
                                left = startRect.left,
                                top = ny.coerceIn(canvasBounds.top, startRect.bottom - minH),
                                right = nx.coerceIn(startRect.left + minW, canvasBounds.right),
                                bottom = startRect.bottom
                            )
                            3 -> NormalizedRect(
                                left = nx.coerceIn(canvasBounds.left, startRect.right - minW),
                                top = startRect.top,
                                right = startRect.right,
                                bottom = ny.coerceIn(startRect.top + minH, canvasBounds.bottom)
                            )
                            4 -> NormalizedRect(
                                left = startRect.left,
                                top = startRect.top,
                                right = nx.coerceIn(startRect.left + minW, canvasBounds.right),
                                bottom = ny.coerceIn(startRect.top + minH, canvasBounds.bottom)
                            )
                            5 -> {
                                val dx = nx - downNx
                                val dy = ny - downNy
                                val w = startRect.width
                                val h = startRect.height
                                val nl = (startRect.left + dx).coerceIn(canvasBounds.left, (canvasBounds.right - w).coerceAtLeast(canvasBounds.left))
                                val nt = (startRect.top + dy).coerceIn(canvasBounds.top, (canvasBounds.bottom - h).coerceAtLeast(canvasBounds.top))
                                NormalizedRect(nl, nt, (nl + w).coerceAtMost(canvasBounds.right), (nt + h).coerceAtMost(canvasBounds.bottom))
                            }
                            else -> NormalizedRect(
                                left = minOf(downNx, nx),
                                top = minOf(downNy, ny),
                                right = maxOf(downNx, nx).coerceAtLeast((minOf(downNx, nx) + minW).coerceAtMost(canvasBounds.right)),
                                bottom = maxOf(downNy, ny).coerceAtLeast((minOf(downNy, ny) + minH).coerceAtMost(canvasBounds.bottom))
                            )
                        }
                        refreshGridInfo()
                        boxView.invalidate()
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (editingRect.width < minW || editingRect.height < minH) {
                            editingRect = startRect
                        }
                        refreshGridInfo()
                        boxView.invalidate()
                        true
                    }
                    else -> false
                }
            }

            val container = FrameLayout(this).apply {
                setBackgroundColor(Color.parseColor("#2A000000"))
                addView(
                    boxView,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                )
            }

            val topBarBg = GradientDrawable().apply {
                setColor(Color.parseColor("#F016161A"))
                cornerRadius = 32f
                setStroke(2, Color.parseColor("#FFF5C36A"))
            }
            val topBar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = topBarBg
                setPadding(20, 10, 16, 10)
            }
            val applyBtn = TextView(this).apply {
                text = "Terapkan"
                textSize = 12f
                setTextColor(Color.parseColor("#8CE99A"))
                setPadding(16, 6, 12, 6)
                setOnClickListener {
                    val rel = cal.screenRegionToCanvasRelative(editingRect)
                    dismissRegionBoxPickerOverlay()
                    if (rel == null) {
                        floatingBrush?.showTransientMessage("Kotak region terlalu kecil atau di luar canvas.")
                    } else {
                        val updated = ExecutionBus.setCustomDrawRegion(rel)
                        floatingBrush?.showTransientMessage(
                            "Region bebas aktif ${updated.activeGridBounds()?.formatRange().orEmpty()}"
                        )
                    }
                }
            }
            val offBtn = TextView(this).apply {
                text = "Penuh"
                textSize = 12f
                setTextColor(Color.parseColor("#ADB5BD"))
                setPadding(12, 6, 12, 6)
                setOnClickListener {
                    ExecutionBus.updateDrawRegionPreset(com.example.domain.DrawRegionPreset.FULL)
                    dismissRegionBoxPickerOverlay()
                    floatingBrush?.showTransientMessage("Region dimatikan (seluruh canvas)")
                }
            }
            val cancelBtn = TextView(this).apply {
                text = "Batal"
                textSize = 12f
                setTextColor(Color.parseColor("#F07167"))
                setPadding(12, 6, 8, 6)
                setOnClickListener {
                    dismissRegionBoxPickerOverlay()
                    floatingBrush?.setExpanded(true)
                }
            }
            topBar.addView(gridInfoView)
            topBar.addView(applyBtn)
            topBar.addView(offBtn)
            topBar.addView(cancelBtn)
            container.addView(
                topBar,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.CENTER_HORIZONTAL
                ).apply { topMargin = 76 }
            )

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )

            try {
                wm.addView(container, params)
                regionPickerView = container
            } catch (_: Exception) {
                regionPickerView = null
                floatingBrush?.showTransientMessage("Gagal membuka editor region bebas.")
            }
        }
    }

    private fun dismissRegionBoxPickerOverlay() {
        val view = regionPickerView ?: return
        try {
            windowManager?.removeView(view)
        } catch (_: Exception) {
        } finally {
            regionPickerView = null
        }
    }

    fun executeBatch(strokes: List<ValidatedStroke>, calibration: CalibrationMap, label: String): Boolean {
        val tempPlan = ExecutionPlan(
            theme = label,
            strokes = strokes,
            internalScaffold = emptyList(),
            decisionLogs = emptyList(),
            errorBefore = 0f,
            errorAfter = 0f,
            isAiGenerated = true,
            sourceLabel = label,
            macroFormsReady = true
        )
        return executePlan(tempPlan, calibration)
    }

    suspend fun dispatchTapAtNormalized(point: com.example.domain.NormalizedPoint): Boolean {
        val metrics = getRealDisplayMetrics()
        val sx = (point.x.coerceIn(0f, 1f) * metrics.widthPixels.toFloat().coerceAtLeast(1f))
        val sy = (point.y.coerceIn(0f, 1f) * metrics.heightPixels.toFloat().coerceAtLeast(1f))
        return suspendCancellableCoroutine { cont ->
            // Path titik tunggal (panjang nol) sering dibatalkan OS; beri
            // segmen sangat pendek agar gesture tap valid.
            val path = Path().apply { moveTo(sx, sy); lineTo(sx + 1f, sy + 1f) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, 80L))
                .build()
            val accepted = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null
            )
            if (!accepted && cont.isActive) {
                cont.resume(false)
            }
        }
    }

    private fun scanLiveScreenAndUpdateCalibration() {
        scope.launch {
            floatingBrush?.showTransientMessage("Mengambil layar...")
            val bmp = takeRawScreenshotBitmap()
            if (bmp == null) {
                floatingBrush?.showTransientMessage("Gagal (butuh Android 11+)")
                return@launch
            }
            val detected = withContext(Dispatchers.Default) {
                try {
                    com.example.perception.PerceptionAnalyzer.analyzeBitmap(bmp)
                } finally {
                    bmp.recycle()
                }
            }
            val merged = ExecutionBus.notifyCalibrationScanned(detected)
            val canvasMsg = when {
                merged.canvas == null -> "Canvas tidak terdeteksi — coba Scan lagi"
                merged.isReadyForExecution -> "Canvas OK — tekan Gambar"
                else -> "Canvas OK — tekan Simpan, lalu Gambar"
            }
            floatingBrush?.showTransientMessage(canvasMsg)
        }
    }

    /**
     * Ambil screenshot nyata layar untuk dikirim ke Vision AI melalui MCP (PNG base64).
     */
    suspend fun captureScreenPng(
        cropCanvas: Boolean,
        canvas: NormalizedRect?
    ): Result<com.example.mcp.CapturedFrame> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return Result.failure(IllegalStateException("takeScreenshot membutuhkan Android 11 (API 30) ke atas."))
        }
        val fullBitmap = takeRawScreenshotBitmap()
            ?: return Result.failure(IllegalStateException("OS gagal/membatasi laju takeScreenshot(). Coba lagi 1 detik kemudian."))

        return withContext(Dispatchers.Default) {
            try {
                val useCrop = cropCanvas && canvas != null && canvas.width > 0.05f && canvas.height > 0.05f
                val targetBmp = if (useCrop) {
                    val x = (canvas.left * fullBitmap.width).toInt().coerceIn(0, fullBitmap.width - 1)
                    val y = (canvas.top * fullBitmap.height).toInt().coerceIn(0, fullBitmap.height - 1)
                    val w = (canvas.width * fullBitmap.width).toInt().coerceIn(1, fullBitmap.width - x)
                    val h = (canvas.height * fullBitmap.height).toInt().coerceIn(1, fullBitmap.height - y)
                    Bitmap.createBitmap(fullBitmap, x, y, w, h)
                } else {
                    fullBitmap
                }

                val maxSide = 960
                val maxDim = maxOf(targetBmp.width, targetBmp.height)
                val outBmp = if (maxDim > maxSide) {
                    val ratio = maxSide.toFloat() / maxDim
                    val nw = (targetBmp.width * ratio).toInt().coerceAtLeast(1)
                    val nh = (targetBmp.height * ratio).toInt().coerceAtLeast(1)
                    Bitmap.createScaledBitmap(targetBmp, nw, nh, true).also {
                        if (targetBmp !== fullBitmap) targetBmp.recycle()
                    }
                } else {
                    targetBmp
                }

                val samplePx = IntArray(outBmp.width * outBmp.height)
                outBmp.getPixels(samplePx, 0, outBmp.width, 0, 0, outBmp.width, outBmp.height)
                var darkSum = 0f
                val step = (samplePx.size / 2500).coerceAtLeast(1)
                var cnt = 0
                var i = 0
                while (i < samplePx.size) {
                    val c = samplePx[i]
                    val lum = (0.299f * ((c ushr 16) and 0xFF) + 0.587f * ((c ushr 8) and 0xFF) + 0.114f * (c and 0xFF)) / 255f
                    darkSum += (1f - lum)
                    cnt++
                    i += step
                }
                val bos = java.io.ByteArrayOutputStream()
                outBmp.compress(Bitmap.CompressFormat.PNG, 90, bos)
                val w = outBmp.width
                val h = outBmp.height
                if (outBmp !== fullBitmap) outBmp.recycle()
                fullBitmap.recycle()

                Result.success(
                    com.example.mcp.CapturedFrame(
                        pngBytes = bos.toByteArray(),
                        width = w,
                        height = h,
                        cropMode = if (useCrop) "canvas" else "full",
                        darknessMean = if (cnt == 0) 0f else darkSum / cnt
                    )
                )
            } catch (e: Exception) {
                fullBitmap.recycle()
                Result.failure(e)
            }
        }
    }

    fun executePlan(plan: ExecutionPlan, calibration: CalibrationMap): Boolean {
        if (!calibration.isReadyForExecution) {
            ExecutionBus.updateStatus(
                ExecutionStatus(statusMessage = "Ditolak: kalibrasi canvas belum dikonfirmasi.")
            )
            return false
        }
        val canvas = calibration.canvas ?: return false
        val strokes = plan.executableStrokes
        if (strokes.isEmpty()) {
            ExecutionBus.updateStatus(
                ExecutionStatus(statusMessage = "Tidak ada stroke valid untuk digambar.")
            )
            return false
        }

        executionJob?.cancel()
        paused = false
        stopped = false
        runOnMain { floatingBrush?.setExpanded(false); showPill() }

        executionJob = scope.launch {
            val metrics = getRealDisplayMetrics()
            val screenW = metrics.widthPixels.toFloat().coerceAtLeast(1f)
            val screenH = metrics.heightPixels.toFloat().coerceAtLeast(1f)
            val durationScale = plan.budgetMode.gestureDurationScale
            val total = strokes.size
            val startPackage = ExecutionBus.foregroundPackage

            val satisfiedRegions = mutableSetOf<String>()
            var lastRegionId: String? = null
            var strokesInCurrentRegion = 0

            for ((idx, stroke) in strokes.withIndex()) {
                if (!isActive || stopped) break

                while (paused && isActive && !stopped) {
                    updatePill("Jeda · ${stroke.phase.displayName}", idx, total, isPaused = true)
                    delay(120)
                }
                if (!isActive || stopped) break
                while (canvasOccluded(canvas) && isActive && !stopped) {
                    updatePill("Jeda · jendela di atas canvas", idx, total, isPaused = true)
                    ExecutionBus.updateStatus(
                        ExecutionStatus(
                            phase = stroke.phase, completedStrokes = idx, totalStrokes = total,
                            isRunning = true, isPaused = true,
                            statusMessage = "Jeda: jendela melayang di atas canvas (privasi screenshot)."
                        )
                    )
                    delay(300)
                }
                if (!isActive || stopped) break
                while (IdlePolicy.shouldPauseForAppChange(startPackage, ExecutionBus.foregroundPackage)
                    && isActive && !stopped
                ) {
                    updatePill("Jeda · aplikasi berubah", idx, total, isPaused = true)
                    ExecutionBus.updateStatus(
                        ExecutionStatus(
                            phase = stroke.phase, completedStrokes = idx, totalStrokes = total,
                            isRunning = true, isPaused = true,
                            statusMessage = "Jeda: aplikasi foreground berubah dari $startPackage. Kembali ke aplikasi target untuk lanjut, atau Stop."
                        )
                    )
                    delay(400)
                }
                if (!isActive || stopped) break

                val regionId = stroke.decision.region
                if (regionId in satisfiedRegions) {
                    continue
                }

                // Loop real-time ambil screenshot & re-ukur kegelapan pixel nyata saat berganti region
                if (lastRegionId != null && regionId != lastRegionId && strokesInCurrentRegion > 0) {
                    val liveGrid = captureCanvasDarknessGrid(canvas)
                    if (liveGrid != null) {
                        val regionBox = parseRegionBoxFromId(lastRegionId)
                        if (regionBox != null) {
                            val liveMean = liveGrid.regionMean(regionBox)
                            val prevTarget = strokes.getOrNull(idx - 1)?.decision?.targetValue ?: 0.7f
                            if (prevTarget - liveMean <= 0.05f) {
                                satisfiedRegions.add(lastRegionId)
                            }
                            ExecutionBus.updateStatus(
                                ExecutionStatus(
                                    phase = stroke.phase,
                                    completedStrokes = idx,
                                    totalStrokes = total,
                                    isRunning = true,
                                    statusMessage = "Ukur pixel $lastRegionId: ${"%.2f".format(liveMean)}/${"%.2f".format(prevTarget)}"
                                )
                            )
                            updatePill("Ukur $lastRegionId", idx, total, isPaused = false)
                        }
                    } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                        ExecutionBus.updateStatus(
                            ExecutionStatus(
                                phase = stroke.phase,
                                completedStrokes = idx,
                                totalStrokes = total,
                                isRunning = true,
                                statusMessage = "Re-ukur pixel butuh Android 11+; lanjut stroke tervalidasi."
                            )
                        )
                    }
                    strokesInCurrentRegion = 0
                }
                lastRegionId = regionId

                when (val verdict = SafetyGuard.checkStroke(stroke, calibration)) {
                    is SafetyVerdict.Blocked -> {
                        ExecutionBus.updateStatus(
                            ExecutionStatus(
                                phase = stroke.phase,
                                completedStrokes = idx,
                                totalStrokes = total,
                                isRunning = true,
                                statusMessage = "Diblokir: ${verdict.reason}"
                            )
                        )
                        updatePill("Blokir · ${verdict.reason.take(20)}", idx, total, isPaused = false)
                        continue
                    }
                    SafetyVerdict.Allowed -> Unit
                }

                ExecutionBus.updateStatus(
                    ExecutionStatus(
                        phase = stroke.phase,
                        completedStrokes = idx,
                        totalStrokes = total,
                        isRunning = true,
                        isPaused = false,
                        statusMessage = "${plan.budgetMode.label} · ${stroke.phase.displayName} ($regionId)"
                    )
                )
                updatePill(stroke.phase.displayName, idx, total, isPaused = false)

                dispatchStabilizedStroke(stroke, canvas, screenW, screenH, durationScale)
                strokesInCurrentRegion++
                delay((55L * durationScale).toLong().coerceAtLeast(35L))
            }

            val finalStatus = if (stopped) {
                ExecutionStatus(
                    completedStrokes = ExecutionBus.status.value.completedStrokes,
                    totalStrokes = total,
                    isRunning = false,
                    isStopped = true,
                    statusMessage = "Dihentikan pengguna"
                )
            } else {
                ExecutionStatus(
                    phase = strokes.last().phase,
                    completedStrokes = total,
                    totalStrokes = total,
                    isRunning = false,
                    statusMessage = "Selesai (${plan.budgetMode.label})"
                )
            }
            ExecutionBus.updateStatus(finalStatus)
            delay(1200)
            removePill()
        }
        return true
    }

    /**
     * Ambil screenshot layar nyata (Android 11+) sebagai Bitmap software ARGB_8888.
     * Mengembalikan null jika OS < 30 atau OS membatasi laju screenshot (tidak pernah menebak).
     */
    private fun currentWindows(): List<ScreenWindow> {
        val m = getRealDisplayMetrics()
        val w = m.widthPixels.toFloat().coerceAtLeast(1f)
        val h = m.heightPixels.toFloat().coerceAtLeast(1f)
        return try {
            windows.map { win ->
                val r = Rect(); win.getBoundsInScreen(r)
                val pkg = try { win.root?.packageName?.toString() } catch (_: Exception) { null }
                ScreenWindow(
                    r.left / w, r.top / h, r.right / w, r.bottom / h,
                    isApplication = win.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION,
                    isOwnPackage = pkg == packageName,
                    isOverlayType = win.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION,
                    windowId = win.id
                )
            }
        } catch (_: Exception) { emptyList() }
    }

    /** True bila floating window lain menimpa canvas; stroke dijeda agar sentuhan tidak kena jendela itu. */
    fun canvasOccluded(canvas: NormalizedRect): Boolean =
        WindowOcclusion.occludesCanvas(currentWindows(), canvas)

    private suspend fun takeRawScreenshotBitmap(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val wins = currentWindows()
        // Android 14+: screenshot jendela target saja, floating/bubble tidak ikut.
        if (Build.VERSION.SDK_INT >= 34) {
            val target = WindowOcclusion.targetWindow(wins)
            if (target != null && target.windowId >= 0) {
                val bmp = suspendCancellableCoroutine<Bitmap?> { cont ->
                    try {
                        takeScreenshotOfWindow(target.windowId, mainExecutor, object : TakeScreenshotCallback {
                            override fun onSuccess(result: ScreenshotResult) {
                                val hw = result.hardwareBuffer
                                try {
                                    val wrapped = Bitmap.wrapHardwareBuffer(hw, result.colorSpace)
                                    val soft = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                                    wrapped?.recycle()
                                    if (cont.isActive) cont.resume(soft) else soft?.recycle()
                                } catch (_: Exception) { if (cont.isActive) cont.resume(null) }
                                finally { hw.close() }
                            }
                            override fun onFailure(errorCode: Int) { if (cont.isActive) cont.resume(null) }
                        })
                    } catch (_: Exception) { if (cont.isActive) cont.resume(null) }
                }
                if (bmp != null) return bmp
            }
        }
        val full = suspendCancellableCoroutine<Bitmap?> { cont ->
            try {
                takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                    override fun onSuccess(result: ScreenshotResult) {
                        val hw = result.hardwareBuffer
                        try {
                            val wrapped = Bitmap.wrapHardwareBuffer(hw, result.colorSpace)
                            val soft = wrapped?.copy(Bitmap.Config.ARGB_8888, true)
                            wrapped?.recycle()
                            if (cont.isActive) cont.resume(soft) else soft?.recycle()
                        } catch (_: Exception) { if (cont.isActive) cont.resume(null) }
                        finally { hw.close() }
                    }
                    override fun onFailure(errorCode: Int) { if (cont.isActive) cont.resume(null) }
                })
            } catch (_: Exception) { if (cont.isActive) cont.resume(null) }
        } ?: return null
        // Android 11-13 (HP Kazaya): tutup hitam area jendela lain sebelum dikirim ke AI.
        val blackouts = WindowOcclusion.blackoutRects(wins)
        if (blackouts.isNotEmpty()) {
            val c = Canvas(full); val paint = Paint().apply { color = Color.BLACK }
            for (b in blackouts) {
                c.drawRect(b.left * full.width, b.top * full.height, b.right * full.width, b.bottom * full.height, paint)
            }
        }
        return full
    }

    /**
     * Ambil screenshot layar nyata (Android 11+) lalu potong area canvas dan ukur DarknessGrid 50x50.
     * Mengembalikan null jika OS < 30 atau OS membatasi laju screenshot (tidak pernah menebak).
     */
    private suspend fun captureCanvasDarknessGrid(canvas: NormalizedRect): DarknessGrid? {
        val fullBitmap = takeRawScreenshotBitmap() ?: return null

        return withContext(Dispatchers.Default) {
            try {
                val x = (canvas.left * fullBitmap.width).toInt().coerceIn(0, fullBitmap.width - 1)
                val y = (canvas.top * fullBitmap.height).toInt().coerceIn(0, fullBitmap.height - 1)
                val w = (canvas.width * fullBitmap.width).toInt().coerceIn(1, fullBitmap.width - x)
                val h = (canvas.height * fullBitmap.height).toInt().coerceIn(1, fullBitmap.height - y)
                val crop = Bitmap.createBitmap(fullBitmap, x, y, w, h)
                val scaled = if (maxOf(w, h) > 250) {
                    Bitmap.createScaledBitmap(crop, 200, 200, true).also { crop.recycle() }
                } else crop
                val pixels = IntArray(scaled.width * scaled.height)
                scaled.getPixels(pixels, 0, scaled.width, 0, 0, scaled.width, scaled.height)
                val grid = DarknessGrid.fromArgb(pixels, scaled.width, scaled.height)
                scaled.recycle()
                grid
            } catch (_: Exception) {
                null
            } finally {
                fullBitmap.recycle()
            }
        }
    }

    private fun parseRegionBoxFromId(id: String): RegionBox? {
        if (!id.startsWith("R_")) return null
        val parts = id.split("_")
        if (parts.size != 3) return null
        val x = parts[1].toIntOrNull() ?: return null
        val y = parts[2].toIntOrNull() ?: return null
        return RegionBox(id, x, y, (x + 5).coerceAtMost(50), (y + 5).coerceAtMost(50))
    }

    fun togglePause() {
        paused = !paused
        val cur = ExecutionBus.status.value
        ExecutionBus.updateStatus(
            cur.copy(
                isPaused = paused,
                statusMessage = if (paused) "Dijeda" else "Melanjutkan ${cur.phase.displayName}"
            )
        )
        runOnMain { pillPauseBtn?.text = if (paused) "Lanjut" else "Jeda" }
    }

    fun stopExecution() {
        stopped = true
        paused = false
        executionJob?.cancel()
        removePill()
        val cur = ExecutionBus.status.value
        if (cur.isRunning) {
            ExecutionBus.updateStatus(
                cur.copy(isRunning = false, isPaused = false, isStopped = true, statusMessage = "Dihentikan")
            )
        }
    }

    private suspend fun dispatchStabilizedStroke(
        stroke: ValidatedStroke,
        canvas: NormalizedRect,
        screenW: Float,
        screenH: Float,
        durationScale: Float
    ): Boolean = suspendCancellableCoroutine { cont ->
        // Titik sudah divalidasi/dihaluskan validator; menghaluskan ulang di
        // sini memotong ujung garis (celah lingkaran/hidung). Pertahankan
        // titik apa adanya, hanya batasi jumlah dengan ujung tetap utuh.
        val smoothed = if (stroke.points.size <= 96) stroke.points else {
            val stride = (stroke.points.size + 95) / 96
            stroke.points.filterIndexed { i, _ -> i % stride == 0 || i == stroke.points.lastIndex }
        }
        if (smoothed.size < 2) {
            cont.resume(false)
            return@suspendCancellableCoroutine
        }

        val path = Path()
        smoothed.forEachIndexed { idx, pt ->
            val sx = (canvas.left + (pt.x / 50f) * canvas.width) * screenW
            val sy = (canvas.top + (pt.y / 50f) * canvas.height) * screenH
            if (idx == 0) path.moveTo(sx, sy) else path.lineTo(sx, sy)
        }
        // Dwell ujung: ulangi titik akhir agar sentuhan tidak terangkat
        // sebelum ujung garis teregister aplikasi target.
        smoothed.lastOrNull()?.let { pt ->
            val sx = (canvas.left + (pt.x / 50f) * canvas.width) * screenW
            val sy = (canvas.top + (pt.y / 50f) * canvas.height) * screenH
            path.lineTo(sx, sy)
        }

        val pathLen = StrokeStabilizer.pathLength(smoothed)
        val rawMs = (95f + pathLen * 11f) * durationScale
        val durationMs = rawMs.toLong().coerceIn(80L, 950L)
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
            .build()

        val accepted = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            },
            null
        )
        if (!accepted && cont.isActive) {
            cont.resume(false)
        }
    }

    private fun getRealDisplayMetrics(): DisplayMetrics {
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager?.defaultDisplay?.getRealMetrics(dm)
        // Samakan dengan ukuran bitmap screenshot (termasuk status/nav
        // bar) agar pemetaan normalized -> piksel dan rasio canvas cocok.
        ScreenSize.realPx(this)?.let { (w, h) ->
            dm.widthPixels = w
            dm.heightPixels = h
        }
        return dm
    }

    private fun showPill() {
        if (Looper.myLooper() != Looper.getMainLooper()) { runOnMain { showPill() }; return }
        if (pillView != null) return

        val wm = windowManager ?: return
        val bg = GradientDrawable().apply {
            setColor(Color.parseColor("#EE16161A"))
            cornerRadius = 48f
            setStroke(2, Color.parseColor("#66FAF7F2"))
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = bg
            setPadding(28, 12, 16, 12)
        }

        val label = TextView(this).apply {
            text = "Mulai · 0%"
            setTextColor(Color.parseColor("#FAF7F2"))
            textSize = 12f
        }
        val pauseBtn = Button(this).apply {
            text = "Jeda"
            textSize = 11f
            minHeight = 0
            minWidth = 0
            setBackgroundColor(Color.TRANSPARENT)
            setTextColor(Color.parseColor("#F5C36A"))
            setOnClickListener { togglePause() }
        }
        val stopBtn = Button(this).apply {
            text = "Stop"
            textSize = 11f
            minHeight = 0
            minWidth = 0
            setBackgroundColor(Color.TRANSPARENT)
            setTextColor(Color.parseColor("#F07167"))
            setOnClickListener { stopExecution() }
        }

        container.addView(label)
        container.addView(pauseBtn)
        container.addView(stopBtn)

        val type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 96
        }

        try {
            wm.addView(container, params)
            pillView = container
            pillLabel = label
            pillPauseBtn = pauseBtn
        } catch (_: Exception) {
            pillView = null
        }
    }

    private fun updatePill(stage: String, done: Int, total: Int, isPaused: Boolean) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            runOnMain { updatePill(stage, done, total, isPaused) }; return
        }
        val pct = if (total <= 0) 0 else ((done * 100f) / total).toInt().coerceIn(0, 100)
        pillLabel?.text = "$stage · $pct%"
        pillPauseBtn?.text = if (isPaused) "Lanjut" else "Jeda"
    }

    private fun removePill() {
        if (Looper.myLooper() != Looper.getMainLooper()) { runOnMain { removePill() }; return }
        val view = pillView ?: return
        try {
            windowManager?.removeView(view)
        } catch (_: Exception) {
        } finally {
            pillView = null
            pillLabel = null
            pillPauseBtn = null
        }
    }
}
