package com.example.execution

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Display
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.example.composition.DarknessGrid
import com.example.domain.CalibrationMap
import com.example.domain.ExecutionPlan
import com.example.domain.ExecutionStatus
import com.example.domain.NormalizedRect
import com.example.domain.RegionBox
import com.example.domain.ValidatedStroke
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

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(WindowManager::class.java)
        ExecutionBus.attachService(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Tidak membaca isi/teks game atau memori; piksel layar saja.
    }

    override fun onInterrupt() {
        stopExecution()
    }

    override fun onDestroy() {
        stopExecution()
        removePill()
        ExecutionBus.detachService()
        scope.cancel()
        super.onDestroy()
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
        showPill()

        executionJob = scope.launch {
            val metrics = getRealDisplayMetrics()
            val screenW = metrics.widthPixels.toFloat().coerceAtLeast(1f)
            val screenH = metrics.heightPixels.toFloat().coerceAtLeast(1f)
            val durationScale = plan.budgetMode.gestureDurationScale
            val total = strokes.size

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
     * Ambil screenshot layar nyata (Android 11+) lalu potong area canvas dan ukur DarknessGrid 50x50.
     * Mengembalikan null jika OS < 30 atau OS membatasi laju screenshot (tidak pernah menebak).
     */
    private suspend fun captureCanvasDarknessGrid(canvas: NormalizedRect): DarknessGrid? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val fullBitmap = suspendCancellableCoroutine<Bitmap?> { cont ->
            try {
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(result: ScreenshotResult) {
                            val hw = result.hardwareBuffer
                            try {
                                val wrapped = Bitmap.wrapHardwareBuffer(hw, result.colorSpace)
                                val soft = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                                wrapped?.recycle()
                                if (cont.isActive) cont.resume(soft) else soft?.recycle()
                            } catch (_: Exception) {
                                if (cont.isActive) cont.resume(null)
                            } finally {
                                hw.close()
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                )
            } catch (_: Exception) {
                if (cont.isActive) cont.resume(null)
            }
        } ?: return null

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
        pillPauseBtn?.text = if (paused) "Lanjut" else "Jeda"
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
        val smoothed = StrokeStabilizer.smooth(
            points = stroke.points,
            iterations = if (stroke.points.size > 24) 0 else 1,
            minSpacingGrid = 0.30f,
            maxPoints = 56
        )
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
        return dm
    }

    private fun showPill() {
        if (!Settings.canDrawOverlays(this)) return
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
        val pct = if (total <= 0) 0 else ((done * 100f) / total).toInt().coerceIn(0, 100)
        pillLabel?.text = "$stage · $pct%"
        pillPauseBtn?.text = if (isPaused) "Lanjut" else "Jeda"
    }

    private fun removePill() {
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
