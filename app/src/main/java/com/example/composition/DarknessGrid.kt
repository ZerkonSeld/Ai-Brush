package com.example.composition

import com.example.domain.RegionBox
import com.example.domain.RegionDeficit
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Representasi kegelapan 50x50 (0.0 = putih bersih, 1.0 = hitam pekat).
 * Menyediakan pengukuran error global & pemilihan SATU region defisit terbesar.
 */
class DarknessGrid(
    val size: Int = GRID_SIZE,
    val values: FloatArray = FloatArray(size * size)
) {
    fun get(x: Int, y: Int): Float {
        if (x !in 0 until size || y !in 0 until size) return 0f
        return values[y * size + x]
    }

    fun set(x: Int, y: Int, v: Float) {
        if (x in 0 until size && y in 0 until size) {
            values[y * size + x] = v.coerceIn(0f, 1f)
        }
    }

    fun addInk(x: Int, y: Int, delta: Float) {
        if (x in 0 until size && y in 0 until size) {
            val idx = y * size + x
            // Simulasi akumulasi tinta realistis (soft saturation)
            val prev = values[idx]
            values[idx] = (prev + delta * (1f - prev * 0.45f)).coerceIn(0f, 1f)
        }
    }

    fun copy(): DarknessGrid = DarknessGrid(size, values.copyOf())

    /** Mean Absolute Error terhadap grid target. */
    fun meanAbsoluteError(target: DarknessGrid): Float {
        var sum = 0f
        val n = size * size
        for (i in 0 until n) {
            sum += abs(target.values[i] - values[i])
        }
        return sum / n
    }

    /** Mean Squared Error terhadap grid target. */
    fun meanSquaredError(target: DarknessGrid): Float {
        var sum = 0f
        val n = size * size
        for (i in 0 until n) {
            val d = target.values[i] - values[i]
            sum += d * d
        }
        return sum / n
    }

    /** Rata-rata kegelapan pada kotak region tertentu. */
    fun regionMean(box: RegionBox): Float {
        val x0 = box.minX.coerceIn(0, size - 1)
        val x1 = box.maxX.coerceIn(x0 + 1, size)
        val y0 = box.minY.coerceIn(0, size - 1)
        val y1 = box.maxY.coerceIn(y0 + 1, size)
        var sum = 0f
        var count = 0
        for (y in y0 until y1) {
            for (x in x0 until x1) {
                sum += values[y * size + x]
                count++
            }
        }
        return if (count == 0) 0f else sum / count
    }

    /**
     * Error grid (mis. 10x10 region berukuran 5x5 grid) untuk memilih region dengan
     * defisit kegelapan terbesar (target - current > 0).
     */
    fun computeDeficits(
        target: DarknessGrid,
        angleFieldDeg: FloatArray? = null,
        cellSize: Int = 5,
        minDeficit: Float = 0.045f
    ): List<RegionDeficit> {
        val deficits = mutableListOf<RegionDeficit>()
        var y = 0
        while (y < size) {
            var x = 0
            while (x < size) {
                val maxX = (x + cellSize).coerceAtMost(size)
                val maxY = (y + cellSize).coerceAtMost(size)
                val box = RegionBox("R_${x}_${y}", x, y, maxX, maxY)
                val curMean = regionMean(box)
                val tgtMean = target.regionMean(box)
                val deficit = tgtMean - curMean
                if (deficit >= minDeficit) {
                    val angle = if (angleFieldDeg != null) {
                        averageAngleDeg(angleFieldDeg, box)
                    } else {
                        computeGradientTangentDeg(target, box)
                    }
                    deficits.add(
                        RegionDeficit(
                            box = box,
                            currentDarkness = curMean,
                            targetDarkness = tgtMean,
                            deficit = deficit,
                            preferredAngleDeg = angle
                        )
                    )
                }
                x += cellSize
            }
            y += cellSize
        }
        return deficits.sortedByDescending { it.deficit }
    }

    private fun averageAngleDeg(field: FloatArray, box: RegionBox): Float {
        var sx = 0f
        var sy = 0f
        for (y in box.minY until box.maxY.coerceAtMost(size)) {
            for (x in box.minX until box.maxX.coerceAtMost(size)) {
                val rad = Math.toRadians((field[y * size + x] * 2f).toDouble())
                sx += cos(rad).toFloat()
                sy += sin(rad).toFloat()
            }
        }
        return Math.toDegrees(atan2(sy.toDouble(), sx.toDouble())).toFloat() * 0.5f
    }

    private fun computeGradientTangentDeg(target: DarknessGrid, box: RegionBox): Float {
        var gx = 0f
        var gy = 0f
        for (y in (box.minY + 1) until (box.maxY - 1).coerceAtMost(size - 1)) {
            for (x in (box.minX + 1) until (box.maxX - 1).coerceAtMost(size - 1)) {
                gx += target.get(x + 1, y) - target.get(x - 1, y)
                gy += target.get(x, y + 1) - target.get(x, y - 1)
            }
        }
        // Tangent tegak lurus terhadap gradien
        return if (gx == 0f && gy == 0f) 45f else Math.toDegrees(atan2(gx.toDouble(), (-gy).toDouble())).toFloat()
    }

    companion object {
        const val GRID_SIZE = 50

        /** Bangun DarknessGrid 50x50 dari array piksel ARGB. */
        fun fromArgb(argb: IntArray, width: Int, height: Int, gridSize: Int = GRID_SIZE): DarknessGrid {
            val grid = DarknessGrid(gridSize)
            if (width <= 0 || height <= 0 || argb.size < width * height) return grid
            for (gy in 0 until gridSize) {
                val y0 = gy * height / gridSize
                val y1 = ((gy + 1) * height / gridSize).coerceAtLeast(y0 + 1).coerceAtMost(height)
                for (gx in 0 until gridSize) {
                    val x0 = gx * width / gridSize
                    val x1 = ((gx + 1) * width / gridSize).coerceAtLeast(x0 + 1).coerceAtMost(width)
                    var sum = 0f
                    var count = 0
                    for (py in y0 until y1) {
                        for (px in x0 until x1) {
                            val c = argb[py * width + px]
                            val r = (c ushr 16) and 0xFF
                            val g = (c ushr 8) and 0xFF
                            val b = c and 0xFF
                            val lum = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
                            sum += (1f - lum)
                            count++
                        }
                    }
                    grid.set(gx, gy, if (count == 0) 0f else sum / count)
                }
            }
            return grid
        }
    }
}
