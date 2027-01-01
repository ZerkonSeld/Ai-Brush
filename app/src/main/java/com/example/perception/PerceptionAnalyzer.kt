package com.example.perception

import android.graphics.Bitmap
import com.example.domain.CalibrationMap
import com.example.domain.NormalizedPoint
import com.example.domain.NormalizedRect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Lapis 1: Persepsi piksel screenshot.
 * Aturan keras: yang tidak terlihat jelas = null. Jangan pernah menebak!
 */
object PerceptionAnalyzer {

    private const val SAMPLE_COLS = 96
    private const val SAMPLE_ROWS = 96

    fun analyzeBitmap(bitmap: Bitmap): CalibrationMap {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) {
            return CalibrationMap(notes = listOf("Bitmap kosong."))
        }
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        return analyzePixels(pixels, w, h)
    }

    /**
     * Analisis murni berbasis array ARGB (bisa diuji deterministik di JVM).
     */
    fun analyzePixels(argb: IntArray, width: Int, height: Int): CalibrationMap {
        if (width < 20 || height < 20 || argb.size < width * height) {
            return CalibrationMap(
                sourceWidth = width,
                sourceHeight = height,
                notes = listOf("Resolusi terlalu kecil untuk deteksi andal — semua alat diset null.")
            )
        }

        val notes = mutableListOf<String>()

        // 1. Deteksi canvas: area terang, saturasi rendah, kontigu terbesar (>= 18% layar)
        val gridCols = min(SAMPLE_COLS, width)
        val gridRows = min(SAMPLE_ROWS, height)
        val isCanvasLike = BooleanArray(gridCols * gridRows)
        val isColorSaturated = BooleanArray(gridCols * gridRows)
        val isVeryDark = BooleanArray(gridCols * gridRows)

        for (gy in 0 until gridRows) {
            val py = ((gy + 0.5f) * height / gridRows).toInt().coerceIn(0, height - 1)
            for (gx in 0 until gridCols) {
                val px = ((gx + 0.5f) * width / gridCols).toInt().coerceIn(0, width - 1)
                val color = argb[py * width + px]
                val r = (color ushr 16) and 0xFF
                val g = (color ushr 8) and 0xFF
                val b = color and 0xFF
                val maxC = max(r, max(g, b))
                val minC = min(r, min(g, b))
                val sat = if (maxC == 0) 0f else (maxC - minC).toFloat() / maxC
                val lum = (0.299f * r + 0.587f * g + 0.114f * b) / 255f

                val idx = gy * gridCols + gx
                isCanvasLike[idx] = lum >= 0.86f && sat <= 0.11f
                isColorSaturated[idx] = sat >= 0.45f && lum in 0.15f..0.90f
                isVeryDark[idx] = lum <= 0.16f && sat <= 0.25f
            }
        }

        val canvasRect = findLargestRectComponent(isCanvasLike, gridCols, gridRows, minFillRatio = 0.72f, minAreaFraction = 0.18f)
        if (canvasRect == null) {
            notes.add("Canvas tidak terlihat jelas — diset null (geser manual jika perlu).")
        } else {
            notes.add("Canvas terdeteksi dari area terang kontigu.")
        }

        // 2. Deteksi panel warna: pita/klaster piksel multi-hue saturasi tinggi DI LUAR canvas
        val colorOutsideMask = BooleanArray(gridCols * gridRows)
        for (gy in 0 until gridRows) {
            val ny = (gy + 0.5f) / gridRows
            for (gx in 0 until gridCols) {
                val nx = (gx + 0.5f) / gridCols
                val idx = gy * gridCols + gx
                val outside = canvasRect == null || !canvasRect.contains(nx, ny)
                colorOutsideMask[idx] = outside && isColorSaturated[idx]
            }
        }

        val colorPanelRect = findColorPaletteCluster(colorOutsideMask, argb, width, height, gridCols, gridRows)
        val colorPanelPoint = colorPanelRect?.let {
            NormalizedPoint((it.left + it.right) * 0.5f, (it.top + it.bottom) * 0.5f)
        }
        if (colorPanelPoint == null) {
            notes.add("Panel warna tidak terlihat jelas — diset null.")
        } else {
            notes.add("Panel warna terdeteksi dari klaster multi-hue.")
        }

        // 3. Deteksi swatch hitam: hanya dicari jika panel warna benar-benar terdeteksi
        val blackColorPoint = if (colorPanelRect != null) {
            findBlackSwatchInPanel(colorPanelRect, isVeryDark, gridCols, gridRows)
        } else {
            null
        }
        if (blackColorPoint == null) {
            notes.add("Warna hitam tidak terlihat jelas — diset null.")
        }

        // 4. Deteksi pensil & slider ukuran secara sangat konservatif:
        //    tidak menebak jika tidak ada bukti visual kuat di luar canvas.
        val pencilPoint: NormalizedPoint? = null
        val sizeSliderRect: NormalizedRect? = null
        notes.add("Ikon pensil diset null — verifikasi atau geser marker manual.")
        notes.add("Slider ukuran diset null — verifikasi atau geser marker manual.")

        return CalibrationMap(
            canvas = canvasRect,
            pencil = pencilPoint,
            colorPanel = colorPanelPoint,
            blackColor = blackColorPoint,
            sizeSlider = sizeSliderRect,
            forbiddenZones = emptyList(),
            confirmedByUser = false,
            sourceWidth = width,
            sourceHeight = height,
            notes = notes
        )
    }

    private fun findLargestRectComponent(
        mask: BooleanArray,
        cols: Int,
        rows: Int,
        minFillRatio: Float,
        minAreaFraction: Float
    ): NormalizedRect? {
        val visited = BooleanArray(cols * rows)
        val queueX = IntArray(cols * rows)
        val queueY = IntArray(cols * rows)

        var bestArea = 0
        var bestRect: NormalizedRect? = null
        val minCells = (cols * rows * minAreaFraction).toInt()

        for (sy in 0 until rows) {
            for (sx in 0 until cols) {
                val startIdx = sy * cols + sx
                if (!mask[startIdx] || visited[startIdx]) continue

                var head = 0
                var tail = 0
                queueX[tail] = sx
                queueY[tail] = sy
                tail++
                visited[startIdx] = true

                var minX = sx
                var maxX = sx
                var minY = sy
                var maxY = sy
                var count = 0

                while (head < tail) {
                    val cx = queueX[head]
                    val cy = queueY[head]
                    head++
                    count++
                    if (cx < minX) minX = cx
                    if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy
                    if (cy > maxY) maxY = cy

                    val neighbors = arrayOf(
                        cx - 1 to cy,
                        cx + 1 to cy,
                        cx to cy - 1,
                        cx to cy + 1
                    )
                    for ((nx, ny) in neighbors) {
                        if (nx in 0 until cols && ny in 0 until rows) {
                            val ni = ny * cols + nx
                            if (mask[ni] && !visited[ni]) {
                                visited[ni] = true
                                queueX[tail] = nx
                                queueY[tail] = ny
                                tail++
                            }
                        }
                    }
                }

                val bboxW = maxX - minX + 1
                val bboxH = maxY - minY + 1
                val bboxArea = bboxW * bboxH
                val fillRatio = if (bboxArea == 0) 0f else count.toFloat() / bboxArea

                if (count >= minCells && fillRatio >= minFillRatio && count > bestArea) {
                    bestArea = count
                    bestRect = NormalizedRect(
                        left = minX.toFloat() / cols,
                        top = minY.toFloat() / rows,
                        right = (maxX + 1).toFloat() / cols,
                        bottom = (maxY + 1).toFloat() / rows
                    )
                }
            }
        }
        return bestRect
    }

    private fun findColorPaletteCluster(
        mask: BooleanArray,
        argb: IntArray,
        width: Int,
        height: Int,
        cols: Int,
        rows: Int
    ): NormalizedRect? {
        val visited = BooleanArray(cols * rows)
        val queueX = IntArray(cols * rows)
        val queueY = IntArray(cols * rows)

        var bestScore = 0
        var bestRect: NormalizedRect? = null

        for (sy in 0 until rows) {
            for (sx in 0 until cols) {
                val startIdx = sy * cols + sx
                if (!mask[startIdx] || visited[startIdx]) continue

                var head = 0
                var tail = 0
                queueX[tail] = sx
                queueY[tail] = sy
                tail++
                visited[startIdx] = true

                var minX = sx
                var maxX = sx
                var minY = sy
                var maxY = sy
                val hueBuckets = BooleanArray(12)
                var count = 0

                while (head < tail) {
                    val cx = queueX[head]
                    val cy = queueY[head]
                    head++
                    count++
                    if (cx < minX) minX = cx
                    if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy
                    if (cy > maxY) maxY = cy

                    val px = ((cx + 0.5f) * width / cols).toInt().coerceIn(0, width - 1)
                    val py = ((cy + 0.5f) * height / rows).toInt().coerceIn(0, height - 1)
                    val hue = computeHue(argb[py * width + px])
                    hueBuckets[(hue / 30f).toInt().coerceIn(0, 11)] = true

                    for (dy in -3..3) {
                        for (dx in -3..3) {
                            if (dx == 0 && dy == 0) continue
                            val nx = cx + dx
                            val ny = cy + dy
                            if (nx in 0 until cols && ny in 0 until rows) {
                                val ni = ny * cols + nx
                                if (mask[ni] && !visited[ni]) {
                                    visited[ni] = true
                                    queueX[tail] = nx
                                    queueY[tail] = ny
                                    tail++
                                }
                            }
                        }
                    }
                }

                val distinctHues = hueBuckets.count { it }
                val normW = (maxX - minX + 1).toFloat() / cols
                val normH = (maxY - minY + 1).toFloat() / rows
                val isTallSidebarStack = normH > 0.34f && normW < 0.25f
                val isOversizedSceneProp = normW * normH > 0.22f
                if (distinctHues >= 4 && count >= 12 && !isTallSidebarStack && !isOversizedSceneProp) {
                    val score = distinctHues * 100 + count
                    if (score > bestScore) {
                        bestScore = score
                        bestRect = NormalizedRect(
                            left = (minX.toFloat() / cols).coerceIn(0f, 1f),
                            top = (minY.toFloat() / rows).coerceIn(0f, 1f),
                            right = ((maxX + 1).toFloat() / cols).coerceIn(0f, 1f),
                            bottom = ((maxY + 1).toFloat() / rows).coerceIn(0f, 1f)
                        )
                    }
                }
            }
        }
        return bestRect
    }

    private fun findBlackSwatchInPanel(
        panel: NormalizedRect,
        isVeryDark: BooleanArray,
        cols: Int,
        rows: Int
    ): NormalizedPoint? {
        val padX = 0.20f
        val padY = 0.04f
        val x0 = ((panel.left - padX).coerceIn(0f, 1f) * cols).toInt()
        val x1 = ((panel.right + padX).coerceIn(0f, 1f) * cols).toInt().coerceAtMost(cols - 1)
        val y0 = ((panel.top - padY).coerceIn(0f, 1f) * rows).toInt()
        val y1 = ((panel.bottom + padY).coerceIn(0f, 1f) * rows).toInt().coerceAtMost(rows - 1)

        var sumX = 0f
        var sumY = 0f
        var count = 0
        for (gy in y0..y1) {
            for (gx in x0..x1) {
                if (isVeryDark[gy * cols + gx]) {
                    sumX += (gx + 0.5f) / cols
                    sumY += (gy + 0.5f) / rows
                    count++
                }
            }
        }
        return if (count >= 2) NormalizedPoint(sumX / count, sumY / count) else null
    }

    private fun computeHue(color: Int): Float {
        val r = ((color ushr 16) and 0xFF) / 255f
        val g = ((color ushr 8) and 0xFF) / 255f
        val b = (color and 0xFF) / 255f
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val delta = maxC - minC
        if (delta < 0.001f) return 0f
        val raw = when {
            abs(maxC - r) < 0.0001f -> 60f * (((g - b) / delta) % 6f)
            abs(maxC - g) < 0.0001f -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }
        return if (raw < 0f) raw + 360f else raw
    }
}
