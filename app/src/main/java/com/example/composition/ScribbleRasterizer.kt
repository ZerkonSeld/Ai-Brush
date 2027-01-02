package com.example.composition

import com.example.domain.ExecutionPlan
import com.example.domain.GridPoint
import com.example.domain.ValidatedStroke
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Renderer raster scribble anti-aliased murni JVM/Android.
 * Menggunakan per-stroke max-coverage map agar tidak ada titik sambungan gelap (bead artifacts)
 * dan Catmull-Rom spline smoothing agar garis menyerupai tinta pena manusia yang mengalir.
 */
object ScribbleRasterizer {

    const val PAPER_COLOR: Int = 0xFFF5F2EB.toInt()
    const val INK_RGB: Int = 0x111114
    const val SCAFFOLD_RGB: Int = 0xD94E3B

    fun renderPlan(
        plan: ExecutionPlan,
        width: Int = 800,
        height: Int = 800,
        includeInternalScaffold: Boolean = false
    ): IntArray {
        val pixels = IntArray(width * height) { PAPER_COLOR }
        if (includeInternalScaffold) {
            for (s in plan.internalScaffold) {
                drawSingleContinuousStroke(pixels, width, height, s, SCAFFOLD_RGB, alphaScale = 0.48f, minRadiusPx = 0.65f)
            }
        }
        for (s in plan.executableStrokes) {
            drawSingleContinuousStroke(pixels, width, height, s, INK_RGB, alphaScale = 0.90f, minRadiusPx = 0.36f)
        }
        return pixels
    }

    /**
     * Render heatmap Error Grid 10x10 di atas kertas studio untuk mode perbandingan Error Grid.
     */
    fun renderErrorGridHeatmap(
        currentGrid: DarknessGrid,
        targetGrid: DarknessGrid,
        width: Int = 800,
        height: Int = 800
    ): IntArray {
        val pixels = IntArray(width * height) { PAPER_COLOR }
        val cellW = width / 10f
        val cellH = height / 10f

        for (gy in 0 until 10) {
            for (gx in 0 until 10) {
                val box = com.example.domain.RegionBox(
                    id = "R_${gx * 5}_${gy * 5}",
                    minX = gx * 5,
                    minY = gy * 5,
                    maxX = ((gx + 1) * 5).coerceAtMost(50),
                    maxY = ((gy + 1) * 5).coerceAtMost(50)
                )
                val curMean = currentGrid.regionMean(box)
                val tgtMean = targetGrid.regionMean(box)
                val deficit = (tgtMean - curMean).coerceIn(-1f, 1f)

                val heatColor = when {
                    deficit <= 0.02f -> 0x2D6A4F // VerifiedGreen
                    deficit <= 0.15f -> 0x9C5D0E // HonestAmber
                    else -> 0xC84331             // VermilionAccent
                }

                val x0 = (gx * cellW).toInt().coerceIn(0, width - 1)
                val x1 = ((gx + 1) * cellW).toInt().coerceIn(x0 + 1, width)
                val y0 = (gy * cellH).toInt().coerceIn(0, height - 1)
                val y1 = ((gy + 1) * cellH).toInt().coerceIn(y0 + 1, height)

                val sr = (heatColor ushr 16) and 0xFF
                val sg = (heatColor ushr 8) and 0xFF
                val sb = heatColor and 0xFF
                val alpha = (0.28f + kotlin.math.abs(deficit) * 0.45f).coerceIn(0.2f, 0.75f)

                for (y in y0 until y1) {
                    val row = y * width
                    for (x in x0 until x1) {
                        val dst = pixels[row + x]
                        val dr = (dst ushr 16) and 0xFF
                        val dg = (dst ushr 8) and 0xFF
                        val db = dst and 0xFF
                        val inv = 1f - alpha
                        val nr = (dr * inv + sr * alpha).toInt().coerceIn(0, 255)
                        val ng = (dg * inv + sg * alpha).toInt().coerceIn(0, 255)
                        val nb = (db * inv + sb * alpha).toInt().coerceIn(0, 255)
                        pixels[row + x] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
                    }
                }
            }
        }
        return pixels
    }

    private fun drawSingleContinuousStroke(
        pixels: IntArray,
        w: Int,
        h: Int,
        stroke: ValidatedStroke,
        rgb: Int,
        alphaScale: Float,
        minRadiusPx: Float
    ) {
        val rawPts = stroke.points
        if (rawPts.size < 2) return
        val samplesPerSeg = if (rawPts.size > 20) 3 else 5
        val dense = subdivideCatmullRom(rawPts, samplesPerSegment = samplesPerSeg)
        val scaleX = w / 50f
        val scaleY = h / 50f
        val baseRadius = (stroke.widthGrid * min(scaleX, scaleY) * 0.14f).coerceAtLeast(minRadiusPx)

        // Tentukan bounding box stroke untuk per-stroke alpha map (hemat memori & super cepat)
        var bMinX = w - 1
        var bMaxX = 0
        var bMinY = h - 1
        var bMaxY = 0
        val pad = ceil(baseRadius + 1.5f).toInt()
        for (p in dense) {
            val px = (p.x * scaleX).toInt()
            val py = (p.y * scaleY).toInt()
            if (px - pad < bMinX) bMinX = px - pad
            if (px + pad > bMaxX) bMaxX = px + pad
            if (py - pad < bMinY) bMinY = py - pad
            if (py + pad > bMaxY) bMaxY = py + pad
        }
        bMinX = bMinX.coerceIn(0, w - 1)
        bMaxX = bMaxX.coerceIn(bMinX, w - 1)
        bMinY = bMinY.coerceIn(0, h - 1)
        bMaxY = bMaxY.coerceIn(bMinY, h - 1)

        val bw = bMaxX - bMinX + 1
        val bh = bMaxY - bMinY + 1
        val coverage = FloatArray(bw * bh)

        val totalSegs = dense.lastIndex.coerceAtLeast(1)
        for (i in 0 until dense.lastIndex) {
            val t = (i + 0.5f) / totalSegs
            // Taper halus seperti ayunan pena manusia (ujung runcing, badan tegas)
            val taper = 0.45f + 0.55f * sin(t * Math.PI).toFloat()
            val r = (baseRadius * taper).coerceAtLeast(minRadiusPx * 0.85f)
            val segAlpha = (stroke.pressure * alphaScale * (0.58f + 0.42f * taper)).coerceIn(0.10f, 0.96f)
            stampSegmentMax(
                coverage = coverage,
                bw = bw,
                bh = bh,
                ox = bMinX,
                oy = bMinY,
                x0 = dense[i].x * scaleX,
                y0 = dense[i].y * scaleY,
                x1 = dense[i + 1].x * scaleX,
                y1 = dense[i + 1].y * scaleY,
                radius = r,
                alpha = segAlpha
            )
        }

        // Composite per-stroke buffer sekali saja ke canvas (ZERO joint dots!)
        val sr = (rgb ushr 16) and 0xFF
        val sg = (rgb ushr 8) and 0xFF
        val sb = rgb and 0xFF
        for (ly in 0 until bh) {
            val rowOff = (bMinY + ly) * w + bMinX
            val covOff = ly * bw
            for (lx in 0 until bw) {
                val a = coverage[covOff + lx]
                if (a <= 0.004f) continue
                val idx = rowOff + lx
                val dst = pixels[idx]
                val dr = (dst ushr 16) and 0xFF
                val dg = (dst ushr 8) and 0xFF
                val db = dst and 0xFF
                val inv = 1f - a
                val nr = (dr * inv + sr * a).toInt().coerceIn(0, 255)
                val ng = (dg * inv + sg * a).toInt().coerceIn(0, 255)
                val nb = (db * inv + sb * a).toInt().coerceIn(0, 255)
                pixels[idx] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
            }
        }
    }

    private fun stampSegmentMax(
        coverage: FloatArray,
        bw: Int,
        bh: Int,
        ox: Int,
        oy: Int,
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        radius: Float,
        alpha: Float
    ) {
        val reach = radius + 0.48f
        val minX = floor(min(x0, x1) - reach).toInt() - ox
        val maxX = ceil(max(x0, x1) + reach).toInt() - ox
        val minY = floor(min(y0, y1) - reach).toInt() - oy
        val maxY = ceil(max(y0, y1) + reach).toInt() - oy

        val xStart = minX.coerceIn(0, bw - 1)
        val xEnd = maxX.coerceIn(0, bw - 1)
        val yStart = minY.coerceIn(0, bh - 1)
        val yEnd = maxY.coerceIn(0, bh - 1)

        val dx = x1 - x0
        val dy = y1 - y0
        val lenSq = dx * dx + dy * dy

        for (ly in yStart..yEnd) {
            val fy = oy + ly + 0.5f
            val rowOff = ly * bw
            for (lx in xStart..xEnd) {
                val fx = ox + lx + 0.5f
                val t = if (lenSq < 0.0001f) 0f else (((fx - x0) * dx + (fy - y0) * dy) / lenSq).coerceIn(0f, 1f)
                val dist = hypot(fx - (x0 + t * dx), fy - (y0 + t * dy))
                if (dist <= reach) {
                    val aa = ((reach - dist) / 0.72f).coerceIn(0f, 1f)
                    val valA = aa * alpha
                    val cIdx = rowOff + lx
                    if (valA > coverage[cIdx]) coverage[cIdx] = valA
                }
            }
        }
    }

    private fun subdivideCatmullRom(rawPts: List<GridPoint>, samplesPerSegment: Int): List<GridPoint> {
        if (rawPts.size < 3) return rawPts
        // Sudut tajam diduplikasi sebagai titik kontrol agar Catmull-Rom
        // tidak membulatkan sudut kotak di preview/simulasi.
        val corners = com.example.execution.StrokeStabilizer.sharpCornerIndices(rawPts).toSet()
        val pts = ArrayList<GridPoint>(rawPts.size + corners.size)
        rawPts.forEachIndexed { idx, pt ->
            pts.add(pt)
            if (idx in corners) pts.add(pt)
        }
        val out = ArrayList<GridPoint>((pts.size - 1) * samplesPerSegment + 1)
        for (i in 0 until pts.lastIndex) {
            val p0 = pts[(i - 1).coerceAtLeast(0)]
            val p1 = pts[i]
            val p2 = pts[i + 1]
            val p3 = pts[(i + 2).coerceAtMost(pts.lastIndex)]
            for (s in 0 until samplesPerSegment) {
                val t = s.toFloat() / samplesPerSegment
                val t2 = t * t
                val t3 = t2 * t
                val x = 0.5f * ((2f * p1.x) + (-p0.x + p2.x) * t +
                    (2f * p0.x - 5f * p1.x + 4f * p2.x - p3.x) * t2 +
                    (-p0.x + 3f * p1.x - 3f * p2.x + p3.x) * t3)
                val y = 0.5f * ((2f * p1.y) + (-p0.y + p2.y) * t +
                    (2f * p0.y - 5f * p1.y + 4f * p2.y - p3.y) * t2 +
                    (-p0.y + 3f * p1.y - 3f * p2.y + p3.y) * t3)
                out.add(GridPoint(x.coerceIn(0f, 50f), y.coerceIn(0f, 50f)))
            }
        }
        out.add(pts.last())
        return out
    }
}
