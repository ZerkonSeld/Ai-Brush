package com.example.composition

import com.example.domain.GridPoint
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Generator arsir matematis untuk tool MCP `hatch_region`.
 *
 * Agent cukup mengirim poligon area + sudut + jarak (atau kepadatan);
 * aplikasi yang membuat garis-garis sejajar berjarak rata dan memotongnya
 * tepat di batas poligon. Jauh lebih rata daripada agent mengetik
 * koordinat tiap garis satu per satu.
 *
 * Konvensi sudut: derajat dari sumbu +x grid, searah jarum jam di layar
 * (y grid mengarah ke bawah). 0 = mendatar, 90 = tegak ke bawah,
 * 45 = diagonal turun, -45 = diagonal naik.
 */
object HatchRegion {

    /** Batas keras jumlah garis per panggilan hatch_region. */
    const val MAX_LINES = 240

    /** Jarak minimum antar garis (grid) agar tidak jadi blok hitam pekat. */
    const val MIN_SPACING = 0.35f

    /** Jarak maksimum antar garis (grid). */
    const val MAX_SPACING = 5f

    /** Panjang segmen minimum; lebih pendek dibuang (validator min 0.8). */
    const val MIN_SEGMENT_LENGTH = 0.85f

    data class Result(
        /** Segmen garis [awal, akhir] di dalam poligon, terurut sepanjang normal. */
        val segments: List<List<GridPoint>>,
        val spacingUsed: Float,
        val angleDegUsed: Float,
        /** true bila jumlah garis mentah melebihi MAX_LINES dan dipotong. */
        val truncated: Boolean
    )

    /**
     * Kepadatan 0..1 -> jarak antar garis: 0 = renggang (2.5), 1 = rapat (0.4).
     */
    fun spacingFromDensity(density: Float): Float {
        val d = density.coerceIn(0f, 1f)
        return 2.5f + (0.4f - 2.5f) * d
    }

    /**
     * Buat garis arsir sejajar di dalam [polygon] (grid 0..50, minimal 3 titik).
     * [spacing] jarak antar garis dalam satuan grid; garis pertama digeser
     * setengah jarak dari tepi poligon agar tidak menempel di batas.
     */
    fun generate(
        polygon: List<GridPoint>,
        angleDeg: Float,
        spacing: Float,
        maxLines: Int = MAX_LINES
    ): Result {
        val cleanPolygon = polygon.filter { it.x.isFinite() && it.y.isFinite() }
        val spacingUsed = spacing.coerceIn(MIN_SPACING, MAX_SPACING)
        val angleUsed = ((angleDeg % 180f) + 180f) % 180f
        if (cleanPolygon.size < 3) {
            return Result(emptyList(), spacingUsed, angleUsed, truncated = false)
        }

        val rad = Math.toRadians(angleUsed.toDouble())
        // Arah garis u, normal n (tegak lurus). Offset garis = proyeksi ke n.
        val ux = cos(rad).toFloat()
        val uy = sin(rad).toFloat()
        val nx = -uy
        val ny = ux

        val offsets = cleanPolygon.map { it.x * nx + it.y * ny }
        val minOffset = offsets.min()
        val maxOffset = offsets.max()

        val segments = mutableListOf<List<GridPoint>>()
        var truncated = false
        var c = minOffset + spacingUsed * 0.5f
        // Jaga-jaga loop tak berujung pada poligon degenerat.
        var guard = 0
        while (c < maxOffset && guard < 10_000) {
            guard++
            for (segment in clipLineToPolygon(cleanPolygon, ux, uy, nx, ny, c)) {
                if (segments.size >= maxLines) {
                    truncated = true
                    break
                }
                segments.add(segment)
            }
            if (truncated) break
            c += spacingUsed
        }
        return Result(segments, spacingUsed, angleUsed, truncated)
    }

    /**
     * Potong satu garis tak berujung (titik n*c, arah u) dengan poligon:
     * kumpulkan parameter t perpotongan dengan semua sisi, urutkan, lalu
     * pasangkan even-odd menjadi segmen di dalam poligon.
     */
    private fun clipLineToPolygon(
        polygon: List<GridPoint>,
        ux: Float, uy: Float,
        nx: Float, ny: Float,
        c: Float
    ): List<List<GridPoint>> {
        val ts = mutableListOf<Float>()
        val count = polygon.size
        for (i in 0 until count) {
            val a = polygon[i]
            val b = polygon[(i + 1) % count]
            val da = a.x * nx + a.y * ny - c
            val db = b.x * nx + b.y * ny - c
            // Sisi memotong garis bila tanda jarak berlawanan (salah satu di garis
            // dihitung sekali lewat aturan da<0<=db / db<0<=da yang konsisten).
            if ((da < 0f && db >= 0f) || (db < 0f && da >= 0f)) {
                val denom = da - db
                if (abs(denom) < 1e-6f) continue
                val s = da / denom
                val px = a.x + (b.x - a.x) * s
                val py = a.y + (b.y - a.y) * s
                ts.add(px * ux + py * uy)
            }
        }
        if (ts.size < 2) return emptyList()
        ts.sort()

        val baseX = nx * c
        val baseY = ny * c
        val result = mutableListOf<List<GridPoint>>()
        var i = 0
        while (i + 1 < ts.size) {
            val t0 = ts[i]
            val t1 = ts[i + 1]
            i += 2
            if (t1 - t0 < MIN_SEGMENT_LENGTH) continue
            result.add(
                listOf(
                    GridPoint(
                        (baseX + ux * t0).coerceIn(0f, 50f),
                        (baseY + uy * t0).coerceIn(0f, 50f)
                    ),
                    GridPoint(
                        (baseX + ux * t1).coerceIn(0f, 50f),
                        (baseY + uy * t1).coerceIn(0f, 50f)
                    )
                )
            )
        }
        return result
    }

    /**
     * Cross-hatching: dua keluarga garis bersilangan (sudut utama +
     * [crossAngleOffsetDeg], default tegak lurus 90). Batas garis dibagi
     * rata ke dua keluarga; truncated dilaporkan jujur.
     */
    fun generateCross(
        polygon: List<GridPoint>,
        angleDeg: Float,
        spacing: Float,
        crossAngleOffsetDeg: Float = 90f,
        maxLines: Int = MAX_LINES
    ): Result {
        val half = (maxLines / 2).coerceAtLeast(1)
        val first = generate(polygon, angleDeg, spacing, half)
        val second = generate(polygon, angleDeg + crossAngleOffsetDeg, spacing, maxLines - first.segments.size)
        return Result(
            segments = first.segments + second.segments,
            spacingUsed = first.spacingUsed,
            angleDegUsed = first.angleDegUsed,
            truncated = first.truncated || second.truncated
        )
    }

    /**
     * Hatch melengkung mengikuti kontur/flow: tiap garis lurus dibengkokkan
     * sinus searah normal dengan amplitudo [amplitude] grid, disampel tiap
     * ~1.5 grid. Titik yang keluar poligon memutus garis (tidak digambar
     * di luar area). Cocok untuk rambut/jubah agar tidak kaku lurus.
     */
    fun generateCurved(
        polygon: List<GridPoint>,
        angleDeg: Float,
        spacing: Float,
        amplitude: Float = 0.8f,
        maxLines: Int = MAX_LINES
    ): Result {
        val base = generate(polygon, angleDeg, spacing, maxLines)
        val amp = amplitude.coerceIn(0f, 3f)
        if (amp == 0f) return base
        val rad = Math.toRadians(base.angleDegUsed.toDouble())
        val ux = cos(rad).toFloat(); val uy = sin(rad).toFloat()
        val nx = -uy; val ny = ux
        val curved = mutableListOf<List<GridPoint>>()
        for (segment in base.segments) {
            val a = segment.first(); val b = segment.last()
            val length = kotlin.math.hypot(b.x - a.x, b.y - a.y)
            val steps = (length / 1.5f).toInt().coerceIn(2, 40)
            var run = mutableListOf<GridPoint>()
            fun flush() {
                if (run.size >= 2) curved += run
                run = mutableListOf()
            }
            for (i in 0..steps) {
                val t = i.toFloat() / steps
                // Sinus nol di ujung, maksimum di tengah: ujung tetap di batas.
                val bend = amp * sin(Math.PI.toFloat() * t)
                val pt = GridPoint(
                    (a.x + (b.x - a.x) * t + nx * bend).coerceIn(0f, 50f),
                    (a.y + (b.y - a.y) * t + ny * bend).coerceIn(0f, 50f)
                )
                if (pointInPolygon(pt, polygon) || i == 0 || i == steps) {
                    run += pt
                } else {
                    flush()
                }
            }
            flush()
            if (curved.size >= maxLines) break
        }
        return Result(
            segments = curved.take(maxLines),
            spacingUsed = base.spacingUsed,
            angleDegUsed = base.angleDegUsed,
            truncated = base.truncated || curved.size > maxLines
        )
    }

    /** Uji titik di dalam poligon (ray casting), untuk verifikasi/tes. */
    fun pointInPolygon(point: GridPoint, polygon: List<GridPoint>): Boolean {
        var inside = false
        var j = polygon.size - 1
        for (i in polygon.indices) {
            val a = polygon[i]
            val b = polygon[j]
            if ((a.y > point.y) != (b.y > point.y)) {
                val xCross = a.x + (point.y - a.y) / (b.y - a.y) * (b.x - a.x)
                if (point.x < xCross) inside = !inside
            }
            j = i
        }
        return inside
    }
}
