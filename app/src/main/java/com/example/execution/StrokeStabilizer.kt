package com.example.execution

import com.example.domain.GridPoint
import kotlin.math.hypot

/**
 * Stabilizer smoothing agar gerakan brush terasa sengaja, panjang, halus,
 * dan mengurangi bulu liar / coretan acak berlebihan.
 */
object StrokeStabilizer {

    /**
     * Gabungan Chaikin corner smoothing (opsional) + decimator jarak minimum.
     */
    fun smooth(
        points: List<GridPoint>,
        iterations: Int = 1,
        minSpacingGrid: Float = 0.45f,
        maxPoints: Int = 24
    ): List<GridPoint> {
        if (points.size <= 2) return clampAll(points)

        var current = decimate(clampAll(points), minSpacingGrid)
        if (current.size <= 2) return current

        repeat(iterations.coerceIn(0, 2)) {
            if (current.size < 3) return@repeat
            val next = ArrayList<GridPoint>(current.size * 2)
            next.add(current.first())
            for (i in 0 until current.lastIndex) {
                val p0 = current[i]
                val p1 = current[i + 1]
                val q = GridPoint(
                    x = (0.75f * p0.x + 0.25f * p1.x).coerceIn(0f, 50f),
                    y = (0.75f * p0.y + 0.25f * p1.y).coerceIn(0f, 50f)
                )
                val r = GridPoint(
                    x = (0.25f * p0.x + 0.75f * p1.x).coerceIn(0f, 50f),
                    y = (0.25f * p0.y + 0.75f * p1.y).coerceIn(0f, 50f)
                )
                // Sertakan q/r segmen pertama & terakhir juga: membuangnya
                // memotong ujung garis dan membuka celah lingkaran tertutup.
                next.add(q)
                next.add(r)
            }
            next.add(current.last())
            current = decimate(next, minSpacingGrid)
        }

        return capPoints(current, maxPoints.coerceAtLeast(2))
    }

    /** Total panjang stroke pada koordinat grid 50x50. */
    fun pathLength(points: List<GridPoint>): Float {
        if (points.size < 2) return 0f
        var total = 0f
        for (i in 0 until points.lastIndex) {
            total += hypot(points[i + 1].x - points[i].x, points[i + 1].y - points[i].y)
        }
        return total
    }

    private fun clampAll(points: List<GridPoint>): List<GridPoint> =
        points.map { GridPoint(it.x.coerceIn(0f, 50f), it.y.coerceIn(0f, 50f)) }

    private fun decimate(points: List<GridPoint>, minSpacing: Float): List<GridPoint> {
        if (points.size <= 2) return points
        val out = ArrayList<GridPoint>(points.size)
        out.add(points.first())
        for (i in 1 until points.lastIndex) {
            val prev = out.last()
            val cur = points[i]
            if (hypot(cur.x - prev.x, cur.y - prev.y) >= minSpacing) {
                out.add(cur)
            }
        }
        out.add(points.last())
        return out
    }

    private fun capPoints(points: List<GridPoint>, maxPoints: Int): List<GridPoint> {
        if (points.size <= maxPoints) return points
        val out = ArrayList<GridPoint>(maxPoints)
        val step = (points.lastIndex.toFloat()) / (maxPoints - 1)
        for (i in 0 until maxPoints) {
            val idx = (i * step).toInt().coerceIn(0, points.lastIndex)
            out.add(points[idx])
        }
        return out
    }
}
