package com.example.composition

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

/**
 * Representasi target beresolusi tinggi (default 768x768, agar panduan 560x560 tidak kehilangan detail sumber HD) untuk scribble art realistis:
 * - darkness[i] in 0..1 (0 = putih bersih kertas, 1 = hitam pekat tinta)
 * - edgeMag[i] in 0..1 (kekuatan tepi Sobel untuk contour mata/hidung/bibir/rambut)
 * - tangentX/Y[i] = vektor unit Edge Tangent Flow (ETF) yang sudah dihaluskan
 *   sehingga arah arsiran mengikuti kontur 3D asli!
 */
class HighResField(
    val size: Int,
    val darkness: FloatArray,
    val edgeMag: FloatArray,
    val tangentX: FloatArray,
    val tangentY: FloatArray
) {
    fun getDarkness(x: Int, y: Int): Float {
        if (x !in 0 until size || y !in 0 until size) return 0f
        return darkness[y * size + x]
    }

    fun sampleDarkness(fx: Float, fy: Float): Float {
        val x0 = fx.toInt().coerceIn(0, size - 1)
        val y0 = fy.toInt().coerceIn(0, size - 1)
        val x1 = (x0 + 1).coerceAtMost(size - 1)
        val y1 = (y0 + 1).coerceAtMost(size - 1)
        val tx = (fx - x0).coerceIn(0f, 1f)
        val ty = (fy - y0).coerceIn(0f, 1f)
        val top = darkness[y0 * size + x0] * (1f - tx) + darkness[y0 * size + x1] * tx
        val bot = darkness[y1 * size + x0] * (1f - tx) + darkness[y1 * size + x1] * tx
        return top * (1f - ty) + bot * ty
    }

    fun sampleEdge(fx: Float, fy: Float): Float {
        val x = fx.toInt().coerceIn(0, size - 1)
        val y = fy.toInt().coerceIn(0, size - 1)
        return edgeMag[y * size + x]
    }

    fun sampleTangent(fx: Float, fy: Float): Pair<Float, Float> {
        val x = fx.toInt().coerceIn(0, size - 1)
        val y = fy.toInt().coerceIn(0, size - 1)
        val idx = y * size + x
        return tangentX[idx] to tangentY[idx]
    }

    /** Turunkan ke DarknessGrid 50x50 agar kompatibel penuh dengan SceneIR & live re-measure. */
    fun toDarknessGrid50(): DarknessGrid {
        val out = DarknessGrid(50)
        for (gy in 0 until 50) {
            val y0 = gy * size / 50
            val y1 = ((gy + 1) * size / 50).coerceAtLeast(y0 + 1).coerceAtMost(size)
            for (gx in 0 until 50) {
                val x0 = gx * size / 50
                val x1 = ((gx + 1) * size / 50).coerceAtLeast(x0 + 1).coerceAtMost(size)
                var sum = 0f
                var cnt = 0
                for (py in y0 until y1) {
                    val row = py * size
                    for (px in x0 until x1) {
                        sum += darkness[row + px]
                        cnt++
                    }
                }
                out.set(gx, gy, if (cnt == 0) 0f else sum / cnt)
            }
        }
        return out
    }

    /** Render preview grayscale target untuk perbandingan target vs render scribble. */
    fun toGrayscaleArgb(width: Int = 640, height: Int = 640): IntArray {
        val out = IntArray(width * height)
        for (py in 0 until height) {
            val fy = py.toFloat() * (size - 1) / (height - 1).coerceAtLeast(1)
            val row = py * width
            for (px in 0 until width) {
                val fx = px.toFloat() * (size - 1) / (width - 1).coerceAtLeast(1)
                val d = sampleDarkness(fx, fy).coerceIn(0f, 1f)
                val v = (248 - (d * 228f)).toInt().coerceIn(14, 250)
                out[row + px] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
        }
        return out
    }

    companion object {
        const val DEFAULT_SIZE = 768

        /**
         * Bangun HighResField dari piksel ARGB gambar apa pun (dengan padding letterbox putih
         * agar rasio aspek foto asli tetap terjaga utuh!).
         */
        fun fromArgb(
            argb: IntArray,
            srcW: Int,
            srcH: Int,
            targetSize: Int = DEFAULT_SIZE,
            contrastGamma: Float = 1.18f,
            whiteClipPercentile: Float = 0.88f
        ): HighResField {
            val n = targetSize * targetSize
            val rawLum = FloatArray(n) { 1f }

            var drawnX0 = 0
            var drawnX1 = targetSize - 1
            var drawnY0 = 0
            var drawnY1 = targetSize - 1

            if (srcW > 0 && srcH > 0 && argb.size >= srcW * srcH) {
                // Letterbox mempertahankan proporsi asli (tanpa distorsi wajah!)
                val padRatio = 0.94f
                val scale = minOf(
                    (targetSize * padRatio) / srcW.toFloat(),
                    (targetSize * padRatio) / srcH.toFloat()
                )
                val drawW = srcW * scale
                val drawH = srcH * scale
                val offX = (targetSize - drawW) * 0.5f
                val offY = (targetSize - drawH) * 0.5f
                drawnX0 = offX.toInt().coerceIn(0, targetSize - 1)
                drawnX1 = (offX + drawW).toInt().coerceIn(drawnX0, targetSize - 1)
                drawnY0 = offY.toInt().coerceIn(0, targetSize - 1)
                drawnY1 = (offY + drawH).toInt().coerceIn(drawnY0, targetSize - 1)

                for (y in 0 until targetSize) {
                    val syFloat = (y - offY) / scale
                    if (syFloat < 0f || syFloat >= srcH) continue
                    val sy0 = syFloat.toInt().coerceIn(0, srcH - 1)
                    val sy1 = (sy0 + 1).coerceAtMost(srcH - 1)
                    val row = y * targetSize
                    for (x in 0 until targetSize) {
                        val sxFloat = (x - offX) / scale
                        if (sxFloat < 0f || sxFloat >= srcW) continue
                        val sx0 = sxFloat.toInt().coerceIn(0, srcW - 1)
                        val sx1 = (sx0 + 1).coerceAtMost(srcW - 1)
                        // Box average ringan untuk anti-aliasing
                        val lum = (lumOf(argb[sy0 * srcW + sx0]) +
                            lumOf(argb[sy0 * srcW + sx1]) +
                            lumOf(argb[sy1 * srcW + sx0]) +
                            lumOf(argb[sy1 * srcW + sx1])) * 0.25f
                        rawLum[row + x] = lum
                    }
                }
            }

            // Deteksi apakah latar foto asli dominan kertas/backdrop terang (untuk menghapus vignette abu-abu di tepi foto!)
            var borderSum = 0f
            var borderCnt = 0
            val bMarginX = ((drawnX1 - drawnX0) * 0.06f).toInt().coerceAtLeast(4)
            val bMarginY = ((drawnY1 - drawnY0) * 0.06f).toInt().coerceAtLeast(4)
            for (y in drawnY0..drawnY1) {
                val isYBorder = y < drawnY0 + bMarginY || y > drawnY1 - bMarginY
                val row = y * targetSize
                for (x in drawnX0..drawnX1) {
                    if (isYBorder || x < drawnX0 + bMarginX || x > drawnX1 - bMarginX) {
                        borderSum += rawLum[row + x]
                        borderCnt++
                    }
                }
            }
            val borderMean = if (borderCnt > 0) borderSum / borderCnt else 0.5f

            val normLumArr = FloatArray(n)
            if (borderMean > 0.56f) {
                // Estimasi permukaan iluminasi kertas kasar (grid 8x8 memakai persentil ke-92 per blok)
                val grid = 8
                val cell = targetSize / grid
                val bg = FloatArray(grid * grid)
                val tmpHist = IntArray(256)
                for (gy in 0 until grid) {
                    for (gx in 0 until grid) {
                        tmpHist.fill(0)
                        var cnt = 0
                        val y0 = gy * cell
                        val y1 = if (gy == grid - 1) targetSize else y0 + cell
                        val x0 = gx * cell
                        val x1 = if (gx == grid - 1) targetSize else x0 + cell
                        for (py in y0 until y1) {
                            val rOff = py * targetSize
                            for (px in x0 until x1) {
                                tmpHist[(rawLum[rOff + px] * 255f).toInt().coerceIn(0, 255)]++
                                cnt++
                            }
                        }
                        val p92 = findPercentile(tmpHist, cnt, 0.92f)
                        bg[gy * grid + gx] = (p92 / 255f).coerceAtLeast(0.55f)
                    }
                }
                // Haluskan permukaan kertas agar tidak muncul artefak kotak
                val smoothBg = boxBlur3x3(boxBlur3x3(bg, grid), grid)
                for (y in 0 until targetSize) {
                    val fy = (y.toFloat() / targetSize) * (grid - 1)
                    val gy0 = fy.toInt().coerceIn(0, grid - 1)
                    val gy1 = (gy0 + 1).coerceAtMost(grid - 1)
                    val ty = fy - gy0
                    val row = y * targetSize
                    for (x in 0 until targetSize) {
                        val fx = (x.toFloat() / targetSize) * (grid - 1)
                        val gx0 = fx.toInt().coerceIn(0, grid - 1)
                        val gx1 = (gx0 + 1).coerceAtMost(grid - 1)
                        val tx = fx - gx0
                        val top = smoothBg[gy0 * grid + gx0] * (1f - tx) + smoothBg[gy0 * grid + gx1] * tx
                        val bot = smoothBg[gy1 * grid + gx0] * (1f - tx) + smoothBg[gy1 * grid + gx1] * tx
                        val localWhite = (top * (1f - ty) + bot * ty).coerceAtLeast(0.45f)
                        normLumArr[row + x] = (rawLum[row + x] / (localWhite * 0.96f)).coerceIn(0f, 1f)
                    }
                }
            } else {
                System.arraycopy(rawLum, 0, normLumArr, 0, n)
            }

            // Auto-levels akhir berbasis persentil agar kertas latar benar-benar 0.0 putih bersih
            // dan bayangan rambut/mata tetap hitam pekat (1.0)
            val hist = IntArray(256)
            for (v in normLumArr) hist[(v * 255f).toInt().coerceIn(0, 255)]++
            val effWhitePct = if (borderMean > 0.56f) 0.72f else whiteClipPercentile
            val whiteIdx = findPercentile(hist, n, effWhitePct).coerceAtLeast(155)
            val blackIdx = findPercentile(hist, n, 0.02f).coerceAtMost(whiteIdx - 45).coerceAtLeast(0)
            val span = (whiteIdx - blackIdx).coerceAtLeast(1).toFloat()

            val darkness = FloatArray(n)
            for (i in 0 until n) {
                val normLum = ((normLumArr[i] * 255f - blackIdx) / span).coerceIn(0f, 1f)
                val d = (1f - normLum).pow(contrastGamma)
                // White highlight gate tegas: latar & highlight dahi/hidung dibiarkan 0.0 bersih
                val gate = if (borderMean > 0.56f) 0.14f else 0.095f
                darkness[i] = if (d < gate) 0f else ((d - gate) / (1f - gate)).coerceIn(0f, 1f)
            }

            // Blur ringan 3x3 khusus sebelum Sobel agar noise kertas tidak jadi edge palsu
            val smoothD = boxBlur3x3(darkness, targetSize)

            // Sobel gradients -> Edge magnitude + raw tangent vectors
            val edgeMag = FloatArray(n)
            val gxArr = FloatArray(n)
            val gyArr = FloatArray(n)
            var maxEdge = 0.001f

            for (y in 1 until targetSize - 1) {
                val rPrev = (y - 1) * targetSize
                val rCur = y * targetSize
                val rNext = (y + 1) * targetSize
                for (x in 1 until targetSize - 1) {
                    val tl = smoothD[rPrev + x - 1]
                    val tc = smoothD[rPrev + x]
                    val tr = smoothD[rPrev + x + 1]
                    val ml = smoothD[rCur + x - 1]
                    val mr = smoothD[rCur + x + 1]
                    val bl = smoothD[rNext + x - 1]
                    val bc = smoothD[rNext + x]
                    val br = smoothD[rNext + x + 1]

                    val gx = -tl + tr - 2f * ml + 2f * mr - bl + br
                    val gy = -tl - 2f * tc - tr + bl + 2f * bc + br
                    val mag = hypot(gx, gy)
                    val idx = rCur + x
                    gxArr[idx] = gx
                    gyArr[idx] = gy
                    edgeMag[idx] = mag
                    if (mag > maxEdge) maxEdge = mag
                }
            }

            for (i in 0 until n) {
                edgeMag[i] = (edgeMag[i] / (maxEdge * 0.65f)).coerceIn(0f, 1f)
            }

            // Structure tensor orientation doubling (2*theta) -> haluskan 2 pass ETF
            val jxx = FloatArray(n)
            val jyy = FloatArray(n)
            val jxy = FloatArray(n)
            for (i in 0 until n) {
                val gx = gxArr[i]
                val gy = gyArr[i]
                jxx[i] = gx * gx
                jyy[i] = gy * gy
                jxy[i] = gx * gy
            }
            var sxx = jxx
            var syy = jyy
            var sxy = jxy
            repeat(3) {
                sxx = boxBlur3x3(sxx, targetSize)
                syy = boxBlur3x3(syy, targetSize)
                sxy = boxBlur3x3(sxy, targetSize)
            }

            val tx = FloatArray(n)
            val ty = FloatArray(n)
            for (i in 0 until n) {
                val a = sxx[i]
                val c = syy[i]
                val b = sxy[i]
                val energy = a + c
                if (energy < 0.0008f) {
                    // Area datar/halus: default ke aliran vertikal lembut khas ballpoint scribble
                    tx[i] = 0.14f
                    ty[i] = 0.99f
                } else {
                    // Vektor eigen terkecil = arah TANGEN tepi (sejajar kontur)
                    val angle = 0.5 * atan2((2f * b).toDouble(), (a - c).toDouble()) + Math.PI * 0.5
                    tx[i] = cos(angle).toFloat()
                    ty[i] = sin(angle).toFloat()
                }
            }

            return HighResField(targetSize, darkness, edgeMag, tx, ty)
        }

        private fun lumOf(argb: Int): Float {
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            return (0.299f * r + 0.587f * g + 0.114f * b) / 255f
        }

        private fun findPercentile(hist: IntArray, total: Int, p: Float): Int {
            val target = (total * p).toInt()
            var acc = 0
            for (i in 0..255) {
                acc += hist[i]
                if (acc >= target) return i
            }
            return 255
        }

        private fun boxBlur3x3(src: FloatArray, size: Int): FloatArray {
            val out = FloatArray(src.size)
            for (y in 0 until size) {
                val y0 = (y - 1).coerceAtLeast(0)
                val y1 = (y + 1).coerceAtMost(size - 1)
                for (x in 0 until size) {
                    val x0 = (x - 1).coerceAtLeast(0)
                    val x1 = (x + 1).coerceAtMost(size - 1)
                    var sum = 0f
                    var cnt = 0
                    for (yy in y0..y1) {
                        val row = yy * size
                        for (xx in x0..x1) {
                            sum += src[row + xx]
                            cnt++
                        }
                    }
                    out[y * size + x] = sum / cnt
                }
            }
            return out
        }
    }
}
