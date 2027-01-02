package com.example.composition

import com.example.domain.GridPoint
import com.example.domain.GridRegionBounds
import com.example.domain.RawStrokeCommand
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Trace arsiran bertingkat dari panduan template gambar acuan.
 *
 * Bukan jiplakan garis gambar asli: aplikasi membaca value map 25x25 +
 * flow arsir per sel dari [TemplateGuide], menggabungkan sel-sel bersebelahan
 * yang kegelapan dan arahnya mirip menjadi pita (band) persegi, lalu
 * mengarsir tiap pita dengan [HatchRegion] — gelap rapat, terang renggang,
 * area keepWhite (value < [MIN_VALUE]) kosong sama sekali. Arah garis
 * mengikuti flow rata-rata pita, jadi arsiran mengikuti bentuk rambut/
 * jenggot/jubah, bukan sudut tetap untuk seluruh gambar.
 *
 * Semua stroke yang dihasilkan tetap melewati pipeline yang sama dengan
 * draw_strokes (StrokeValidator + SafetyGuard + region aktif + gate error
 * template) di McpBridgeEngine.
 */
object TemplateTrace {

    /** Sel di bawah nilai ini dianggap keepWhite: tidak diarsir sama sekali. */
    const val MIN_VALUE = 0.12f

    /** Batas keras stroke per panggilan trace_template. */
    const val MAX_STROKES = 1200

    data class BandStat(
        val label: String,
        val minValue: Float,
        val maxValue: Float,
        val spacing: Float,
        val strokeCount: Int
    )

    data class Result(
        val commands: List<RawStrokeCommand>,
        val bands: List<BandStat>,
        /** true bila spacing diperlebar otomatis agar muat di batas stroke. */
        val spacingScaled: Boolean,
        val spacingScale: Float,
        /** Jumlah sel keepWhite yang sengaja dikosongkan. */
        val keepWhiteCells: Int,
        /** Jumlah sel di luar region gambar aktif yang dilewati. */
        val outsideRegionCells: Int
    )

    /** Jarak arsir per tingkat kegelapan: makin gelap makin rapat. */
    fun spacingForValue(value: Float): Float = when {
        value >= 0.75f -> 0.5f
        value >= 0.55f -> 0.75f
        value >= 0.40f -> 1.05f
        value >= 0.25f -> 1.5f
        else -> 2.1f
    }

    fun bandLabel(value: Float): String = when {
        value >= 0.75f -> "gelap-pekat"
        value >= 0.55f -> "gelap"
        value >= 0.40f -> "sedang"
        value >= 0.25f -> "terang"
        else -> "sangat-terang"
    }

    private data class Band(
        val minX: Float, val minY: Float, val maxX: Float, val maxY: Float,
        val meanValue: Float, val flowDeg: Float
    )

    /**
     * Bangun perintah arsir bertingkat dari [guide].
     * [maxStrokes] dibatasi [MAX_STROKES]; bila hasil mentah melebihi batas,
     * spacing semua tingkat diperlebar bertahap (bukan memotong area gelap
     * secara diam-diam) dan dilaporkan lewat [Result.spacingScaled].
     * [bounds] = region gambar aktif; sel di luarnya dilewati.
     */
    fun generate(
        guide: TemplateGuide,
        maxStrokes: Int = 600,
        minValue: Float = MIN_VALUE,
        bounds: GridRegionBounds? = null,
        widthGrid: Float = 0.3f,
        levels: Int = 5,
        includeContour: Boolean = false,
        silhouetteFirst: Boolean = false
    ): Result {
        val cap = maxStrokes.coerceIn(10, MAX_STROKES)
        val threshold = minValue.coerceIn(0.03f, 0.9f)
        val cells = TemplateGuide.CELLS
        var keepWhite = 0
        var outside = 0

        // Gabung sel horizontal bersebelahan yang value+flow-nya mirip.
        val bands = mutableListOf<Band>()
        for (r in 0 until cells) {
            var c = 0
            while (c < cells) {
                val v = guide.cellValue[r * cells + c]
                val cx = c * 2f + 1f
                val cy = r * 2f + 1f
                if (bounds != null && !bounds.contains(cx, cy)) {
                    outside++
                    c++
                    continue
                }
                if (v < threshold) {
                    keepWhite++
                    c++
                    continue
                }
                val flow = guide.cellFlowDeg[r * cells + c]
                var end = c
                var sum = v
                var sx = cos(Math.toRadians((flow * 2f).toDouble())).toFloat() * v
                var sy = sin(Math.toRadians((flow * 2f).toDouble())).toFloat() * v
                while (end + 1 < cells) {
                    val nv = guide.cellValue[r * cells + end + 1]
                    val ncx = (end + 1) * 2f + 1f
                    if (nv < threshold) break
                    if (bounds != null && !bounds.contains(ncx, cy)) break
                    if (abs(nv - v) > 0.18f) break
                    val nflow = guide.cellFlowDeg[r * cells + end + 1]
                    if (angleDiffDeg(nflow, flow) > 30f) break
                    end++
                    sum += nv
                    sx += cos(Math.toRadians((nflow * 2f).toDouble())).toFloat() * nv
                    sy += sin(Math.toRadians((nflow * 2f).toDouble())).toFloat() * nv
                }
                val count = end - c + 1
                val meanFlow = if (sx == 0f && sy == 0f) 90f
                else (Math.toDegrees(atan2(sy.toDouble(), sx.toDouble())) * 0.5).toFloat()
                bands += Band(
                    minX = c * 2f, minY = r * 2f,
                    maxX = (end + 1) * 2f, maxY = (r + 1) * 2f,
                    meanValue = sum / count,
                    flowDeg = meanFlow
                )
                c = end + 1
            }
        }

        var scale = 1f
        var commands = buildCommands(bands, scale, widthGrid, levels)
        while (commands.size > cap && scale < 4f) {
            scale *= 1.3f
            commands = buildCommands(bands, scale, widthGrid, levels)
        }
        val truncated = commands.size > cap
        if (truncated) {
            // Kelebihan terakhir: pertahankan yang paling gelap (bentuk utama),
            // dan laporkan lewat spacingScaled agar tidak diam-diam.
            commands = commands.sortedByDescending { it.targetValue ?: 0f }.take(cap)
        }

        if (includeContour) {
            // Kontur/siluet dulu: bentuk terbaca walau waktu habis di tengah arsir.
            val contour = contourCommands(guide, bounds, widthGrid)
            commands = contour + commands
            if (commands.size > cap) {
                commands = contour + commands.drop(contour.size)
                    .sortedByDescending { it.targetValue ?: 0f }
                    .take((cap - contour.size).coerceAtLeast(0))
            }
        } else if (silhouetteFirst) {
            commands = commands.sortedByDescending { it.targetValue ?: 0f }
        }

        val stats = commands.groupBy { bandLabel(it.targetValue ?: 0f) }
            .map { (label, list) ->
                val values = list.map { it.targetValue ?: 0f }
                BandStat(
                    label = label,
                    minValue = values.min(),
                    maxValue = values.max(),
                    spacing = spacingForValue(values.average().toFloat()) * scale,
                    strokeCount = list.size
                )
            }
            .sortedByDescending { it.maxValue }

        return Result(
            commands = commands,
            bands = stats,
            spacingScaled = scale > 1f || truncated,
            spacingScale = scale,
            keepWhiteCells = keepWhite,
            outsideRegionCells = outside
        )
    }

    /** Spacing per tingkat terkuantisasi 4..6 tingkat (mode Garis realistis). */
    fun spacingForLevel(value: Float, levels: Int): Float {
        val lv = levels.coerceIn(4, 6)
        val step = (value.coerceIn(0f, 1f) * lv).toInt().coerceIn(0, lv - 1)
        // Tingkat tertinggi paling rapat.
        val t = step.toFloat() / (lv - 1).coerceAtLeast(1)
        return 2.1f + (0.5f - 2.1f) * t
    }

    /**
     * Kontur siluet dari value map: segmen batas sel gelap/terang
     * (marching-squares sederhana per tepi sel). Digambar pertama agar
     * bentuk utama terbaca sebelum arsiran gradien.
     */
    fun contourCommands(
        guide: TemplateGuide,
        bounds: GridRegionBounds? = null,
        widthGrid: Float = 0.35f,
        threshold: Float = 0.35f
    ): List<RawStrokeCommand> {
        val cells = TemplateGuide.CELLS
        fun dark(c: Int, r: Int): Boolean =
            c in 0 until cells && r in 0 until cells &&
                guide.cellValue[r * cells + c] >= threshold
        val out = mutableListOf<RawStrokeCommand>()
        fun seg(x1: Float, y1: Float, x2: Float, y2: Float) {
            if (bounds != null && !bounds.contains((x1 + x2) / 2f, (y1 + y2) / 2f)) return
            out += RawStrokeCommand(
                points = listOf(GridPoint(x1, y1), GridPoint(x2, y2)),
                phase = "CONTOUR", region = "trace-kontur",
                targetValue = 0.9f, directionDeg = 0f,
                reason = "kontur siluet template (digambar pertama)",
                internalOnly = false,
                widthGrid = widthGrid.coerceIn(0.1f, 2f), pressure = 0.85f,
                smoothing = false
            )
        }
        for (r in 0 until cells) for (c in 0 until cells) {
            if (!dark(c, r)) continue
            val x0 = c * 2f; val y0 = r * 2f; val x1 = x0 + 2f; val y1 = y0 + 2f
            if (!dark(c, r - 1)) seg(x0, y0, x1, y0)
            if (!dark(c, r + 1)) seg(x0, y1, x1, y1)
            if (!dark(c - 1, r)) seg(x0, y0, x0, y1)
            if (!dark(c + 1, r)) seg(x1, y0, x1, y1)
        }
        return out
    }

    /** Estimasi detik eksekusi: gesture per stroke + jeda antar stroke. */
    fun estimateSeconds(commands: List<RawStrokeCommand>, secondsPerStroke: Float = 0.32f): Float =
        commands.size * secondsPerStroke

    /**
     * Potong daftar terurut (siluet -> fitur -> detail) agar muat deadline:
     * yang dibuang selalu ekor detail, bukan bentuk utama.
     */
    fun trimToDeadline(
        commands: List<RawStrokeCommand>,
        deadlineSeconds: Float,
        secondsPerStroke: Float = 0.32f
    ): List<RawStrokeCommand> {
        if (deadlineSeconds <= 0f) return commands
        val maxCount = (deadlineSeconds / secondsPerStroke).toInt().coerceAtLeast(1)
        return commands.take(maxCount)
    }

    private fun buildCommands(bands: List<Band>, scale: Float, widthGrid: Float, levels: Int = 5): List<RawStrokeCommand> {
        val out = mutableListOf<RawStrokeCommand>()
        for (band in bands) {
            val spacing = spacingForLevel(band.meanValue, levels) * scale
            val polygon = listOf(
                GridPoint(band.minX, band.minY),
                GridPoint(band.maxX, band.minY),
                GridPoint(band.maxX, band.maxY),
                GridPoint(band.minX, band.maxY)
            )
            val hatch = HatchRegion.generate(polygon, band.flowDeg, spacing)
            val label = bandLabel(band.meanValue)
            for (segment in hatch.segments) {
                out += RawStrokeCommand(
                    points = segment,
                    phase = "SHADING",
                    region = "trace-$label",
                    targetValue = band.meanValue.coerceIn(0f, 1f),
                    directionDeg = hatch.angleDegUsed,
                    reason = "trace template value ${"%.2f".format(band.meanValue)} flow ${hatch.angleDegUsed.toInt()} spacing ${"%.2f".format(spacing)}",
                    internalOnly = false,
                    widthGrid = widthGrid.coerceIn(0.1f, 2f),
                    pressure = 0.8f
                )
            }
        }
        return out
    }

    /** Selisih sudut arsir (mod 180: garis 10° dan 190° arahnya sama). */
    fun angleDiffDeg(a: Float, b: Float): Float {
        var d = abs((a - b) % 180f)
        if (d > 90f) d = 180f - d
        return d
    }
}
