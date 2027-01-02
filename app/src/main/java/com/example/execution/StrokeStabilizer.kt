package com.example.execution

import com.example.domain.GridPoint
import kotlin.math.acos
import kotlin.math.hypot

/**
 * Stabilizer smoothing RINGAN yang mempertahankan sudut tajam.
 *
 * Chaikin polos memotong sudut (kotak jadi bulat, temuan tes Kleki).
 * Di sini polyline dipecah di sudut tajam (sudut dalam <= 120 derajat,
 * mis. sudut kotak 90 derajat), tiap ruas dihaluskan sendiri, lalu
 * disambung kembali dengan titik sudut PERSIS aslinya. Kurva landai
 * tetap dihaluskan; zigzag/kotak tetap tajam secara default.
 * smoothing=false di validator melewati stabilizer ini sepenuhnya.
 */
object StrokeStabilizer {

    /** Sudut dalam maksimum (derajat) yang dianggap sudut tajam. */
    const val SHARP_CORNER_MAX_DEG = 120.0

    fun smooth(
        points: List<GridPoint>,
        iterations: Int = 1,
        minSpacingGrid: Float = 0.45f,
        maxPoints: Int = 24
    ): List<GridPoint> {
        if (points.size <= 2) return clampAll(points)
        val clamped = clampAll(points)
        val corners = sharpCornerIndices(clamped)
        // Pecah di sudut tajam: ruas [start..corner], [corner..next] dst.
        val cuts = (listOf(0) + corners + listOf(clamped.lastIndex)).distinct().sorted()
        val out = ArrayList<GridPoint>()
        for (c in 0 until cuts.lastIndex) {
            val segment = clamped.subList(cuts[c], cuts[c + 1] + 1)
            val smoothed = smoothSegment(segment, iterations, minSpacingGrid)
            if (out.isEmpty()) out.addAll(smoothed) else out.addAll(smoothed.drop(1))
        }
        return capPoints(out, maxPoints.coerceAtLeast(2), corners.map { clamped[it] })
    }

    /** Indeks titik sudut tajam (bukan ujung) pada polyline. */
    fun sharpCornerIndices(points: List<GridPoint>): List<Int> {
        if (points.size < 3) return emptyList()
        val result = mutableListOf<Int>()
        for (i in 1 until points.lastIndex) {
            val ax = points[i - 1].x - points[i].x
            val ay = points[i - 1].y - points[i].y
            val bx = points[i + 1].x - points[i].x
            val by = points[i + 1].y - points[i].y
            val la = hypot(ax, ay)
            val lb = hypot(bx, by)
            if (la < 0.01f || lb < 0.01f) continue
            val cos = ((ax * bx + ay * by) / (la * lb)).coerceIn(-1f, 1f)
            val angleDeg = Math.toDegrees(acos(cos.toDouble()))
            if (angleDeg <= SHARP_CORNER_MAX_DEG) result.add(i)
        }
        return result
    }

    private fun smoothSegment(
        points: List<GridPoint>,
        iterations: Int,
        minSpacingGrid: Float
    ): List<GridPoint> {
        if (points.size <= 2) return points
        var current = decimate(points, minSpacingGrid)
        if (current.size <= 2) return current
        repeat(iterations.coerceIn(0, 2)) {
            if (current.size < 3) return@repeat
            val next = ArrayList<GridPoint>(current.size * 2)
            next.add(current.first())
            for (i in 0 until current.lastIndex) {
                val p0 = current[i]
                val p1 = current[i + 1]
                next.add(GridPoint(
                    x = (0.75f * p0.x + 0.25f * p1.x).coerceIn(0f, 50f),
                    y = (0.75f * p0.y + 0.25f * p1.y).coerceIn(0f, 50f)
                ))
                next.add(GridPoint(
                    x = (0.25f * p0.x + 0.75f * p1.x).coerceIn(0f, 50f),
                    y = (0.25f * p0.y + 0.75f * p1.y).coerceIn(0f, 50f)
                ))
            }
            next.add(current.last())
            current = decimate(next, minSpacingGrid)
        }
        return current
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

    /** Cap jumlah titik tanpa membuang ujung dan sudut tajam. */
    private fun capPoints(
        points: List<GridPoint>,
        maxPoints: Int,
        mandatory: List<GridPoint> = emptyList()
    ): List<GridPoint> {
        if (points.size <= maxPoints) return points
        val keep = sortedSetOf(0, points.lastIndex)
        points.forEachIndexed { idx, pt ->
            if (mandatory.any { it.x == pt.x && it.y == pt.y }) keep.add(idx)
        }
        val step = points.lastIndex.toFloat() / (maxPoints - 1)
        for (i in 0 until maxPoints) {
            keep.add((i * step).toInt().coerceIn(0, points.lastIndex))
        }
        return keep.map { points[it] }
    }
}
